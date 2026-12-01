package com.leapsea.aibrowser.data.adblock

import com.leapsea.aibrowser.domain.adblock.AbpFilterParser
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscription
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionError
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionPolicy
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionPresets
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionRepository
import java.io.ByteArrayOutputStream
import okhttp3.OkHttpClient
import okhttp3.Request

/** 下载失败的受控原因；更新器据此写入订阅的 lastError。 */
class AdBlockDownloadException(val reason: AdBlockSubscriptionError) : Exception(reason.name)

fun interface AdBlockSubscriptionDownloader {
    /** 返回过滤列表正文；超过上限、非 HTTPS 或 HTTP 失败时抛出 [AdBlockDownloadException]。 */
    fun download(url: String): String
}

/**
 * OkHttp 实现：流式读取并在超过 [maxBytes] 时立即中止，防止异常大的响应耗尽内存。
 * 订阅源常通过 CDN 重定向，允许 OkHttp 跟随，但最终仍必须是 HTTPS。
 * 部分 CDN 会拒绝 OkHttp 默认的 `okhttp/x.y` User-Agent，因此显式声明本应用的更新器身份。
 */
class OkHttpAdBlockSubscriptionDownloader(
    private val client: OkHttpClient,
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
    private val userAgent: String? = null,
) : AdBlockSubscriptionDownloader {
    override fun download(url: String): String {
        require(url.startsWith("https://")) { "Subscription URL must use HTTPS" }
        val request = Request.Builder().url(url).header("Accept", "text/plain, */*")
            .apply { userAgent?.let { header("User-Agent", it) } }
            .build()
        val response = runCatching { client.newCall(request).execute() }
            .getOrElse { throw AdBlockDownloadException(AdBlockSubscriptionError.NETWORK) }
        return response.use { current ->
            if (!current.isSuccessful) throw AdBlockDownloadException(AdBlockSubscriptionError.HTTP)
            if (!current.request.url.isHttps) throw AdBlockDownloadException(AdBlockSubscriptionError.NETWORK)
            val declared = current.body.contentLength()
            if (declared > maxBytes) throw AdBlockDownloadException(AdBlockSubscriptionError.TOO_LARGE)
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(READ_BUFFER_BYTES)
            runCatching {
                current.body.byteStream().use { input ->
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        if (output.size() > maxBytes) throw AdBlockDownloadException(AdBlockSubscriptionError.TOO_LARGE)
                    }
                }
            }.onFailure { error ->
                throw (error as? AdBlockDownloadException) ?: AdBlockDownloadException(AdBlockSubscriptionError.NETWORK)
            }
            output.toString(Charsets.UTF_8.name())
        }
    }

    private companion object {
        const val DEFAULT_MAX_BYTES = 12 * 1024 * 1024
        const val READ_BUFFER_BYTES = 64 * 1024
    }
}

/**
 * 订阅更新：下载 → 用正式解析器校验 → 原子写入正文与元数据。
 *
 * 失败只记录 lastAttempt/lastError，保留上一份可用规则；成功会刷新规则计数、标题与 Expires。
 * 网络 I/O 阻塞调用线程，只能在后台执行。
 */
class AdBlockSubscriptionUpdater(
    private val repository: AdBlockSubscriptionRepository,
    private val downloader: AdBlockSubscriptionDownloader,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun update(id: String): Result<AdBlockSubscription> {
        // 以仓储中的最新元数据为准，避免覆盖用户刚改的启停状态。
        val current = repository.all().firstOrNull { it.id == id }
            ?: return Result.failure(IllegalArgumentException("Unknown subscription: $id"))
        // 成功与失败使用同一时间戳，便于界面对照“尝试时间”和“成功时间”。
        val now = clock()
        return runCatching {
            val content = downloadWithMirrors(current.url)
            // 错误页、登录墙等 HTML 响应不是过滤列表，即使能被解析出“规则”也拒绝。
            if (content.trimStart().startsWith("<")) throw AdBlockDownloadException(AdBlockSubscriptionError.NOT_A_FILTER_LIST)
            val parsed = AbpFilterParser.parse(content)
            if (parsed.networkRules.isEmpty() && parsed.cosmeticRules.isEmpty()) {
                throw AdBlockDownloadException(AdBlockSubscriptionError.NOT_A_FILTER_LIST)
            }
            val updated = current.copy(
                // 用户未改过名称（仍为主机名）时，采用列表声明的标题。
                name = if (current.name == AdBlockSubscriptionPolicy.displayName(null, current.url)) {
                    parsed.metadata.title?.take(AdBlockSubscriptionPolicy.MAX_NAME_LENGTH) ?: current.name
                } else {
                    current.name
                },
                lastSuccessfulUpdateEpochMs = now,
                lastAttemptEpochMs = now,
                lastError = null,
                networkRuleCount = parsed.networkRules.size,
                cosmeticRuleCount = parsed.cosmeticRules.size,
                expiresHours = parsed.metadata.expiresHours,
            )
            runCatching { repository.storeRules(updated, content) }
                .getOrElse { throw AdBlockDownloadException(AdBlockSubscriptionError.STORAGE) }
            updated
        }.onFailure { error ->
            val reason = (error as? AdBlockDownloadException)?.reason ?: AdBlockSubscriptionError.NETWORK
            runCatching { repository.update(current.copy(lastAttemptEpochMs = now, lastError = reason)) }
        }
    }

    /** 主地址网络或 HTTP 失败时依次尝试预设镜像；全部失败时抛出主地址的失败原因。 */
    private fun downloadWithMirrors(url: String): String {
        var firstFailure: AdBlockDownloadException? = null
        for (candidate in listOf(url) + AdBlockSubscriptionPresets.mirrorsFor(url)) {
            try {
                return downloader.download(candidate)
            } catch (error: AdBlockDownloadException) {
                if (firstFailure == null) firstFailure = error
                // 体积超限等与地址无关的失败，换镜像也不会成功。
                if (error.reason != AdBlockSubscriptionError.NETWORK && error.reason != AdBlockSubscriptionError.HTTP) throw error
            }
        }
        throw requireNotNull(firstFailure)
    }

    /** 逐个更新，单个失败不影响其他订阅。 */
    fun updateAll(): Map<String, Result<AdBlockSubscription>> = repository.all()
        .associate { subscription -> subscription.id to update(subscription.id) }

    /** 只更新已启用且到期的订阅；返回是否有任何订阅成功更新。 */
    fun updateStale(): Boolean {
        val now = clock()
        return repository.all()
            .filter { it.enabled && AdBlockSubscriptionPolicy.isStale(it, now) }
            .map { update(it.id).isSuccess }
            .any { it }
    }
}
