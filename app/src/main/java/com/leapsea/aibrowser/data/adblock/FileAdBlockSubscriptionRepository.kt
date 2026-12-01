package com.leapsea.aibrowser.data.adblock

import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscription
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionError
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionPolicy
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionRepository
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** 旧版把规则存进 SharedPreferences 的订阅，迁移时由调用方读取后交给仓储一次性落盘。 */
data class LegacyAdBlockSubscription(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean,
    val lastSuccessfulUpdateEpochMs: Long?,
    val rules: List<String>,
)

/**
 * 以文件保存订阅：`subscriptions.json` 存元数据，`lists/<id>.txt` 存原始过滤列表。
 *
 * 所有写入先写临时文件再 rename，进程中断不会留下半份 JSON 或规则；
 * 元数据解析失败时抛出而不是返回空列表，避免下一次写入把损坏但可恢复的数据覆盖成空。
 * 订阅只在 :web 进程读写（设置页与浏览器同进程），进程内由 [lock] 串行化。
 */
class FileAdBlockSubscriptionRepository(
    filesDir: File,
    private val legacySource: () -> List<LegacyAdBlockSubscription>? = { null },
    private val onLegacyMigrated: () -> Unit = {},
) : AdBlockSubscriptionRepository {
    private val root = File(filesDir, ROOT_DIRECTORY)
    private val listsDirectory = File(root, LISTS_DIRECTORY)
    private val metadataFile = File(root, METADATA_FILE)
    private val lock = Any()
    // 缓存与修订号成对发布，读取方在锁内访问以保证一致。
    @Volatile private var cached: List<AdBlockSubscription>? = null
    @Volatile private var cachedRevision: Long = 0L

    override fun all(): List<AdBlockSubscription> = synchronized(lock) { loadLocked() }

    // ID 与规范化 URL 双重去重，防止同一源因大小写或端口写法不同而重复。
    override fun add(subscription: AdBlockSubscription): Boolean = synchronized(lock) {
        val existing = loadLocked()
        if (existing.any { it.id == subscription.id } || AdBlockSubscriptionPolicy.isDuplicateUrl(existing, subscription.url)) {
            return@synchronized false
        }
        persistLocked(existing + subscription.copy(url = AdBlockSubscriptionPolicy.normalizeUrl(subscription.url)))
        true
    }

    // 只替换同 ID 的元数据，不触碰规则正文。
    override fun update(subscription: AdBlockSubscription): Boolean = synchronized(lock) {
        val existing = loadLocked()
        if (existing.none { it.id == subscription.id }) return@synchronized false
        persistLocked(existing.map { if (it.id == subscription.id) subscription else it })
        true
    }

    // 状态未变时不写盘，避免修订号无意义变化触发重编译。
    override fun setEnabled(id: String, enabled: Boolean): Boolean = synchronized(lock) {
        val existing = loadLocked()
        val target = existing.firstOrNull { it.id == id } ?: return@synchronized false
        if (target.enabled != enabled) persistLocked(existing.map { if (it.id == id) it.copy(enabled = enabled) else it })
        true
    }

    // 不存在的 ID 返回 false，调用方据此判断是否需要刷新。
    override fun delete(id: String): Boolean = synchronized(lock) {
        val existing = loadLocked()
        val remaining = existing.filterNot { it.id == id }
        if (remaining.size == existing.size) return@synchronized false
        persistLocked(remaining)
        // 元数据提交后再删正文；删除失败只留下无引用文件，不影响一致性。
        rulesFile(id)?.delete()
        true
    }

    // 读取在锁外进行：正文文件只会被整体 rename 替换，不会读到半份内容。
    override fun readRules(id: String): String? = rulesFile(id)?.takeIf(File::isFile)?.let { file ->
        runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }

    // 先落正文再提交元数据；若订阅已在下载期间被删除，则拒绝提交并留下可回收的孤立文件。
    override fun storeRules(subscription: AdBlockSubscription, content: String) = synchronized(lock) {
        val file = requireNotNull(rulesFile(subscription.id)) { "订阅 ID 无效" }
        writeAtomically(file, content)
        val existing = loadLocked()
        check(existing.any { it.id == subscription.id }) { "订阅已被删除" }
        persistLocked(existing.map { if (it.id == subscription.id) subscription else it })
    }

    // 修订号取元数据 JSON 的哈希：规则更新必然伴随 lastSuccess 变化，因此能反映正文变化。
    override fun revision(): Long = synchronized(lock) {
        loadLocked()
        cachedRevision
    }

    private fun loadLocked(): List<AdBlockSubscription> {
        // 内存缓存只在本仓储实例写入时更新；同进程只有 AppGraph 一个实例。
        cached?.let { return it }
        // 尚无新格式文件时尝试迁移旧数据；迁移为空也会写出空的新格式文件。
        if (!metadataFile.isFile) {
            val migrated = migrateLegacyLocked()
            cached = migrated
            cachedRevision = encode(migrated).hashCode().toLong()
            return migrated
        }
        // 解析失败直接抛出，交由调用方记录，不把损坏文件当作空列表覆盖。
        val text = metadataFile.readText(Charsets.UTF_8)
        val decoded = decode(text)
        cached = decoded
        cachedRevision = text.hashCode().toLong()
        return decoded
    }

    // 写盘成功后才更新内存缓存，失败时缓存仍与磁盘一致。
    private fun persistLocked(subscriptions: List<AdBlockSubscription>) {
        val text = encode(subscriptions)
        writeAtomically(metadataFile, text)
        cached = subscriptions
        cachedRevision = text.hashCode().toLong()
    }

    /** 旧版 SharedPreferences 订阅只迁移一次：先落盘新格式，成功后再通知调用方删除旧数据。 */
    private fun migrateLegacyLocked(): List<AdBlockSubscription> {
        val legacy = runCatching { legacySource() }.getOrNull().orEmpty()
        if (legacy.isEmpty()) return emptyList()
        // 旧数据 URL 不合法的条目丢弃，ID 按新规则从 URL 重新派生。
        val migrated = legacy.mapNotNull { old ->
            val url = runCatching { AdBlockSubscriptionPolicy.normalizeUrl(old.url) }.getOrNull() ?: return@mapNotNull null
            val id = AdBlockSubscriptionPolicy.idFor(url)
            val file = rulesFile(id) ?: return@mapNotNull null
            if (old.rules.isNotEmpty()) writeAtomically(file, old.rules.joinToString("\n"))
            AdBlockSubscription(
                id = id,
                name = AdBlockSubscriptionPolicy.displayName(old.name, url),
                url = url,
                enabled = old.enabled,
                lastSuccessfulUpdateEpochMs = old.lastSuccessfulUpdateEpochMs.takeIf { old.rules.isNotEmpty() },
            )
        }.distinctBy { it.id }
        // 新格式写入成功后才删除旧 SharedPreferences，保证迁移中断可重试。
        persistLocked(migrated)
        runCatching(onLegacyMigrated).onFailure { AppLogger.error("Unable to delete legacy ad-block subscriptions", it) }
        return migrated
    }

    /** ID 只允许安全文件名字符，防止路径穿越。 */
    private fun rulesFile(id: String): File? = id.takeIf { it.matches(SAFE_ID) }?.let { File(listsDirectory, "$it.txt") }

    private fun writeAtomically(target: File, content: String) {
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, "${target.name}.tmp")
        // 临时文件与目标同目录，rename 在同一文件系统内是原子的。
        temporary.writeText(content, Charsets.UTF_8)
        if (!temporary.renameTo(target)) {
            temporary.delete()
            error("无法保存广告订阅")
        }
    }

    // 格式带版本号，后续字段变化可据此迁移。
    private fun encode(subscriptions: List<AdBlockSubscription>): String = JSONObject()
        .put(KEY_VERSION, FORMAT_VERSION)
        .put(KEY_SUBSCRIPTIONS, JSONArray().apply {
            subscriptions.forEach { item ->
                put(
                    JSONObject()
                        .put("id", item.id)
                        .put("name", item.name)
                        .put("url", item.url)
                        .put("enabled", item.enabled)
                        .put("lastSuccess", item.lastSuccessfulUpdateEpochMs ?: JSONObject.NULL)
                        .put("lastAttempt", item.lastAttemptEpochMs ?: JSONObject.NULL)
                        .put("lastError", item.lastError?.name ?: JSONObject.NULL)
                        .put("networkRules", item.networkRuleCount)
                        .put("cosmeticRules", item.cosmeticRuleCount)
                        .put("expiresHours", item.expiresHours ?: JSONObject.NULL),
                )
            }
        })
        .toString()

    // 缺失的可选字段按默认值处理，兼容早期写入的元数据。
    private fun decode(text: String): List<AdBlockSubscription> {
        val array = JSONObject(text).getJSONArray(KEY_SUBSCRIPTIONS)
        return (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            AdBlockSubscription(
                id = item.getString("id"),
                name = item.getString("name"),
                url = item.getString("url"),
                enabled = item.getBoolean("enabled"),
                lastSuccessfulUpdateEpochMs = item.optLongOrNull("lastSuccess"),
                lastAttemptEpochMs = item.optLongOrNull("lastAttempt"),
                // 未知错误名（来自更新版本）忽略为无错误，不导致整份解析失败。
                lastError = item.optStringOrNull("lastError")
                    ?.let { name -> AdBlockSubscriptionError.entries.firstOrNull { it.name == name } },
                networkRuleCount = item.optInt("networkRules", 0),
                cosmeticRuleCount = item.optInt("cosmeticRules", 0),
                expiresHours = item.optLongOrNull("expiresHours")?.toInt(),
            )
        }
    }

    // JSON null 与缺失键统一映射为 Kotlin null。
    private fun JSONObject.optLongOrNull(key: String): Long? = if (!has(key) || isNull(key)) null else getLong(key)

    private fun JSONObject.optStringOrNull(key: String): String? = if (!has(key) || isNull(key)) null else getString(key)

    private companion object {
        const val ROOT_DIRECTORY = "adblock"
        const val LISTS_DIRECTORY = "lists"
        const val METADATA_FILE = "subscriptions.json"
        const val KEY_VERSION = "version"
        const val KEY_SUBSCRIPTIONS = "subscriptions"
        const val FORMAT_VERSION = 1
        // 与 AdBlockSubscriptionPolicy.idFor 生成的字符集一致。
        val SAFE_ID = Regex("[a-z0-9-]{1,64}")
    }
}
