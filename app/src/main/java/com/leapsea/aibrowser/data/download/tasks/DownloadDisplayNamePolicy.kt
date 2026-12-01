package com.leapsea.aibrowser.data.download.tasks

/**
 * 下载展示名是明文 UI 元数据，不参与真实文件路径，但仍会影响用户对扩展名的判断。
 * 因此拒绝 C0/DEL 与 Unicode FORMAT（含 bidi override/isolate），防止视觉伪装。
 */
internal object DownloadDisplayNamePolicy {
    const val MAX_CODE_POINTS = 512

    fun requireSafe(raw: String?): String {
        val value = raw?.trim().orEmpty()
        require(value.isNotEmpty()) { "文件名无效" }
        require(value.none { it.code in 0..31 || it.code == 127 }) { "文件名无效" }
        // codePoints 覆盖补充平面格式字符，不按 UTF-16 char 错误拆分代理对。
        require(value.codePoints().noneMatch { Character.getType(it) == Character.FORMAT.toInt() }) { "文件名无效" }
        require(value.codePointCount(0, value.length) <= MAX_CODE_POINTS) { "文件名过长" }
        return value
    }
}
