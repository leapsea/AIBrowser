package com.leapsea.aibrowser.data.download

/** 纯 Kotlin、可在 JVM 测试的有界 HTTP 字节区间并行下载保护规则。 */
internal object DownloadParallelTransferPolicy {
    private val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)")

    fun connections(configured: Int): Int = configured.coerceIn(MIN_CONNECTIONS, MAX_CONNECTIONS)

    /** 分段暂存文件的预分配大小绝不能超过应用内下载上限。 */
    fun isSafeKnownLength(length: Long): Boolean = length in 1L..MAX_PARALLEL_FILE_BYTES

    fun split(totalLength: Long, connections: Int): List<ByteRange> {
        require(totalLength > 0L)
        val count = minOf(connections(configured = connections), totalLength.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        val partSize = (totalLength + count - 1L) / count
        return buildList {
            var start = 0L
            while (start < totalLength) {
                val end = minOf(totalLength - 1L, start + partSize - 1L)
                add(ByteRange(start, end))
                start = end + 1L
            }
        }
    }

    fun matchesContentRange(value: String?, expected: ByteRange, totalLength: Long): Boolean {
        val groups = CONTENT_RANGE.matchEntire(value ?: return false)?.groupValues ?: return false
        return groups[1].toLongOrNull() == expected.start &&
            groups[2].toLongOrNull() == expected.end &&
            groups[3].toLongOrNull() == totalLength
    }

    fun isIdentityEncoding(value: String?): Boolean = value.isNullOrBlank() || value.equals("identity", true)

    /**
     * 返回规范化可选空白后的强 HTTP 实体标签；无法绑定字节区间时返回 null。弱标签大小写不敏感地拒绝，防止不规范的 `w/` 变体混入；标签主体必须保持为带引号、不含控制字符的不透明值。
     */
    fun canonicalStrongEtag(value: String?): String? {
        // 只规范化 HTTP 可选空白，绝不处理任意控制字符。
        val normalized = value?.trim { it == ' ' || it == '\t' }?.takeIf(String::isNotEmpty) ?: return null
        if (normalized.startsWith("W/", ignoreCase = true)) return null
        if (normalized.length < 2 || normalized.first() != '"' || normalized.last() != '"') return null
        val opaque = normalized.substring(1, normalized.length - 1)
        if (opaque.any { it == '"' || it.code in 0..31 || it.code == 127 }) return null
        return normalized
    }

    private const val MIN_CONNECTIONS = 1
    private const val MAX_CONNECTIONS = 4
    private const val MAX_PARALLEL_FILE_BYTES = 512L * 1024L * 1024L
}

internal data class ByteRange(val start: Long, val end: Long) {
    init { require(start >= 0L && end >= start) }
    val length: Long get() = end - start + 1L
}
