package com.leapsea.aibrowser.domain.useragent

data class UserAgentSettings(
    val mobileOverride: String? = null,
    val desktopOverride: String? = null,
)

interface UserAgentSettingsRepository {
    fun load(): UserAgentSettings
    fun save(settings: UserAgentSettings)
}

/** 纯策略：校验用户输入，并解析某个 Tab 实际生效的 UA。 */
object UserAgentPolicy {
    private const val MAX_LENGTH = 512

    fun settings(mobileInput: String, desktopInput: String): UserAgentSettings =
        UserAgentSettings(
            mobileOverride = normalizeOverride(mobileInput, "移动端 UA"),
            desktopOverride = normalizeOverride(desktopInput, "PC UA"),
        )

    fun resolve(
        systemDefault: String,
        settings: UserAgentSettings,
        desktopMode: Boolean,
    ): String {
        val mobile = settings.mobileOverride?.let { normalizeOverride(it, "移动端 UA") }
            ?: requireValidSystemDefault(systemDefault)
        val desktop = settings.desktopOverride?.let { normalizeOverride(it, "PC UA") }
        return if (desktopMode) desktop ?: deriveDesktop(mobile) else mobile
    }

    fun deriveDesktop(source: String): String {
        val valid = requireValidSystemDefault(source)
        if (!valid.startsWith("Mozilla/", ignoreCase = true)) return valid
        return valid
            .replaceFirst(Regex("\\([^)]*\\)"), "(X11; Linux x86_64)")
            .replace(Regex("\\s+Version/\\d+(?:\\.\\d+)*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+Mobile(?:/[A-Za-z0-9._-]+)?", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s{2,}"), " ")
            .trim()
    }

    private fun normalizeOverride(raw: String, label: String): String? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        require(value.length <= MAX_LENGTH) { "$label 不能超过 $MAX_LENGTH 个字符" }
        require(value.all { it.code in 0x20..0x7E }) {
            "$label 只能包含可见 ASCII 字符"
        }
        return value
    }

    private fun requireValidSystemDefault(value: String): String {
        require(value.isNotBlank()) { "系统 WebView UA 为空" }
        return value.trim()
    }
}
