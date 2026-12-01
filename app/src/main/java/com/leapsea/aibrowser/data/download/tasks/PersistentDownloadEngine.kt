package com.leapsea.aibrowser.data.download.tasks

import com.leapsea.aibrowser.domain.download.tasks.DownloadFailureCode
import com.leapsea.aibrowser.domain.download.tasks.DownloadRequestHeaderPolicy
import com.leapsea.aibrowser.data.network.PublicAddressDns
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.Proxy
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray

internal class PersistentDownloadException(
    val failureCode: String,
    message: String,
    cause: Throwable? = null,
    val retryable: Boolean = false,
) : IOException(message, cause)

internal data class PersistentDownloadResult(val bytes: Long, val mimeType: String?)

// 返回值只描述已验证 part，不包含 final URL，避免 Worker 状态或日志扩散重定向地址。

/**
 * 仅处理已通过 Provider 校验的公开 HTTPS URL。每一次 HEAD/GET/Range 和每一个重定向
 * 都走同一个过滤 Dns；OkHttp 自动重定向关闭，避免策略检查被库内部跳过。
 */
internal class PersistentDownloadEngine(
    private val configuredConnections: Int = DEFAULT_CONNECTIONS,
    baseClient: OkHttpClient? = null,
) {
    private val cancelled = AtomicBoolean(false)
    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()

    /** 取消先关闭进行中的 HTTP 调用，使阻塞读取无需等到网络超时。 */
    fun cancel() {
        cancelled.set(true)
        activeCalls.forEach(Call::cancel)
    }

    // 共享地址过滤器保留下载专用异常类型，Worker 仍可映射为 NETWORK_POLICY。
    // DNS 返回的校验地址直接用于连接；不增加一次事前解析。
    internal val client = (baseClient ?: OkHttpClient()).newBuilder()
        .dns(PublicAddressDns(rejection = ::PolicyAddressException))
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(true)
        // 系统代理可能自行解析目标域名并绕过 PublicAddressDns；安全合同要求强制直连。
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    /**
     * 单次运行始终落到调用方指定的私有 part；只有完整校验成功才返回给 Worker。
     * 任何异常都会清理 part，防止重试把旧字节误认为当前响应的一部分。
     * 进度回调不携带 URL、响应头或目标文件信息。
     * 首次 URL 与所有跳转共享同一规范化策略，不能按调用路径选择宽松模式。
     * 分片失败只回退一次单连接，不在引擎内部形成不受控重试循环。
     */
    fun download(
        rawUrl: String,
        destination: File,
        isCancelled: () -> Boolean,
        requestHeaders: Map<String, String> = emptyMap(),
        onDetailedProgress: (PersistentTransferProgress) -> Unit = {},
        onProgress: (downloaded: Long, total: Long?) -> Unit,
    ): PersistentDownloadResult {
        val canonicalUrl = runCatching { PublicHttpsPolicy.canonicalize(rawUrl) }
            .getOrElse { throw PersistentDownloadException(DownloadFailureCode.NETWORK_POLICY, "下载地址不符合公网 HTTPS 策略") }
        val context = DownloadRequestContext(
            originalUrl = canonicalUrl.toHttpUrl(),
            requestHeaders = DownloadRequestHeaderPolicy.normalize(null, requestHeaders),
        )
        checkCancelled(isCancelled)
        prepareDestination(destination)
        return try {
            val probe = probe(context, isCancelled)
            if (probe != null && configuredConnections.coerceIn(1, MAX_CONNECTIONS) > 1) {
                try {
                    rangedDownload(context, probe, destination, isCancelled, onProgress, onDetailedProgress)
                } catch (error: RangeUnavailableException) {
                    if (isCancelled()) throw DownloadStoppedException()
                    // 不稳定的 Range 结果绝不能复用；清空私有 part 后从零进行安全单连接。
                    destination.delete()
                    onProgress(0L, null)
                    singleDownload(context, canonicalUrl, destination, isCancelled, onProgress, onDetailedProgress)
                }
            } else {
                singleDownload(context, canonicalUrl, destination, isCancelled, onProgress, onDetailedProgress)
            }
        } catch (error: DownloadStoppedException) {
            destination.delete()
            throw error
        } catch (error: PersistentDownloadException) {
            destination.delete()
            if (cancelled.get() || isCancelled()) throw DownloadStoppedException()
            throw error
        } catch (error: Exception) {
            destination.delete()
            if (cancelled.get() || isCancelled()) throw DownloadStoppedException()
            throw PersistentDownloadException(DownloadFailureCode.HTTP, "下载网络请求失败", error)
        } finally {
            activeCalls.clear()
        }
    }

    /**
     * HEAD 只决定是否具备安全分片条件，不把失败当作下载失败。
     * 必须同时具备精确长度、强 ETag、bytes range 与 identity 编码。
     * 不满足任一条件都会回落到边界受控的单连接 GET。
     * HEAD 返回 4xx/5xx 不读取响应体，也不把未可信的长度用于空间预估。
     * 最终 GET 会重新做 DNS 与 HTTP 状态分类，因此探测不是授权缓存。
     */
    private fun probe(context: DownloadRequestContext, isCancelled: () -> Boolean): RangeProbe? {
        checkCancelled(isCancelled)
        val response = executeRedirects(context, context.originalUrl.toString(), "HEAD", emptyMap(), isCancelled)
        return response.use {
            if (it.code !in 200..299) return null
            val length = it.header("Content-Length")?.toLongOrNull() ?: return null
            if (!PersistentTransferPolicy.isSegmentableLength(length)) return null
            val etag = PersistentTransferPolicy.strongEtag(it.header("ETag")) ?: return null
            if (!it.header("Accept-Ranges").equals("bytes", true)) return null
            if (!isIdentity(it.header("Content-Encoding"))) return null
            RangeProbe(it.request.url, length, etag)
        }
    }

    /**
     * 分片仅写随机访问私有文件，绝不直接并发写入 SAF Provider。
     * 所有分片共享已验证的 ETag 与总长度，任一不一致会放弃整个 part。
     * 完成后 fsync 确保 COPY 阶段读取的是已持久化完整内容。
     * 线程池大小等于实际非空区间数，极小文件不会浪费四条连接。
     * Future 异常统一收敛后关闭执行器，避免残留分片继续改写 part。
     */
    private fun rangedDownload(
        context: DownloadRequestContext,
        probe: RangeProbe,
        destination: File,
        isCancelled: () -> Boolean,
        onProgress: (Long, Long?) -> Unit,
        onDetailedProgress: (PersistentTransferProgress) -> Unit,
    ): PersistentDownloadResult {
        ensureSpace(destination, probe.length)
        val ranges = split(probe.length, configuredConnections)
        RandomAccessFile(destination, "rw").use { it.setLength(probe.length) }
        val totalWritten = AtomicLong(0L)
        val segmentWritten = AtomicLongArray(ranges.size)
        val progress = ProgressThrottler(onProgress)
        val executor = Executors.newFixedThreadPool(ranges.size)
        try {
            val futures = ranges.mapIndexed { index, range ->
                executor.submit(Callable {
                    downloadRange(context, probe, destination, range, isCancelled) { count ->
                        val total = totalWritten.addAndGet(count.toLong())
                        segmentWritten.addAndGet(index, count.toLong())
                        if (progress.report(total, probe.length)) {
                            onDetailedProgress(
                                PersistentTransferProgress(
                                    total,
                                    probe.length,
                                    LongArray(ranges.size) { segmentWritten.get(it) },
                                    ranges.size,
                                    "${ranges.size} 线程",
                                ),
                            )
                        }
                    }
                })
            }
            futures.forEach {
                try { it.get() } catch (error: ExecutionException) {
                    val cause = error.cause
                    if (cause is DownloadStoppedException) throw cause
                    throw RangeUnavailableException("分片请求不稳定", cause)
                }
            }
        } finally {
            executor.shutdownNow()
            executor.awaitTermination(2, TimeUnit.SECONDS)
        }
        if (totalWritten.get() != probe.length || destination.length() != probe.length) {
            throw RangeUnavailableException("分片最终长度不匹配")
        }
        RandomAccessFile(destination, "rw").use { it.fd.sync() }
        progress.force(probe.length, probe.length)
        onDetailedProgress(
            PersistentTransferProgress(
                probe.length,
                probe.length,
                LongArray(ranges.size) { segmentWritten.get(it) },
                ranges.size,
                "${ranges.size} 线程",
            ),
        )
        return PersistentDownloadResult(probe.length, null)
    }

    /**
     * 每个 Range 必须返回精确 206、Content-Range、长度与同一强 ETag。
     * 写入偏移由本地拆分策略生成，服务端响应不能改变目标区间。
     * 取消在每次读块前检查，将旧代额外写入限制在单个缓冲块内。
     * RandomAccessFile 由单个分片独占实例，文件指针不会在线程间共享。
     * 每段结束必须得到精确字节数，短读和超读都视为实体不稳定。
     */
    private fun downloadRange(
        context: DownloadRequestContext,
        probe: RangeProbe,
        destination: File,
        range: ByteRange,
        isCancelled: () -> Boolean,
        onBytes: (Int) -> Unit,
    ) {
        checkCancelled(isCancelled)
        val response = executeRedirects(
            context,
            probe.finalUrl.toString(),
            "GET",
            mapOf("Range" to "bytes=${range.start}-${range.end}", "If-Range" to probe.etag),
            isCancelled,
        )
        response.use {
            if (it.code != 206) throw RangeUnavailableException("服务器未返回 206")
            if (!PersistentTransferPolicy.matchesContentRange(it.header("Content-Range"), range.start, range.end, probe.length)) {
                throw RangeUnavailableException("Content-Range 不匹配")
            }
            if (it.header("Content-Length")?.toLongOrNull()?.let { length -> length != range.length } == true) {
                throw RangeUnavailableException("分片长度声明不匹配")
            }
            if (PersistentTransferPolicy.strongEtag(it.header("ETag")) != probe.etag || !isIdentity(it.header("Content-Encoding"))) {
                throw RangeUnavailableException("分片内容版本不稳定")
            }
            val body = it.body ?: throw RangeUnavailableException("分片响应为空")
            RandomAccessFile(destination, "rw").use { output ->
                output.seek(range.start)
                var written = 0L
                body.byteStream().use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        checkCancelled(isCancelled)
                        val count = input.read(buffer)
                        if (count < 0) break
                        written += count
                        if (written > range.length) throw RangeUnavailableException("分片超过边界")
                        output.write(buffer, 0, count)
                        onBytes(count)
                    }
                }
                if (written != range.length) throw RangeUnavailableException("分片内容不完整")
            }
        }
    }

    /**
     * 单连接既是普通路径也是分片不可靠时的安全回退。
     * 未知长度通过逐块累计执行 512 MiB 上限，不能依赖 Content-Length。
     * 声明长度存在时最终字节数必须完全相等，避免截断内容被标为完成。
     * identity 响应避免透明解压让网络长度与落盘长度产生两套边界。
     * MIME 仅作有界提示返回，不参与目标文件选择或安全决策。
     */
    private fun singleDownload(
        context: DownloadRequestContext,
        url: String,
        destination: File,
        isCancelled: () -> Boolean,
        onProgress: (Long, Long?) -> Unit,
        onDetailedProgress: (PersistentTransferProgress) -> Unit,
    ): PersistentDownloadResult {
        checkCancelled(isCancelled)
        val response = executeRedirects(context, url, "GET", emptyMap(), isCancelled)
        response.use {
            if (it.code !in 200..299) throw httpFailure(it.code)
            if (!isIdentity(it.header("Content-Encoding"))) {
                throw PersistentDownloadException(DownloadFailureCode.HTTP, "服务器未返回 identity 编码")
            }
            val declared = it.header("Content-Length")?.toLongOrNull()
            if (declared != null && !PersistentTransferPolicy.isAllowedResponseLength(declared)) throw sizeFailure()
            declared?.let { length -> ensureSpace(destination, length) }
            val body = it.body ?: throw PersistentDownloadException(DownloadFailureCode.HTTP, "下载响应为空")
            val progress = ProgressThrottler(onProgress)
            var written = 0L
            destination.outputStream().buffered().use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        checkCancelled(isCancelled)
                        val count = input.read(buffer)
                        if (count < 0) break
                        written += count
                        if (!PersistentTransferPolicy.isAllowedResponseLength(written)) throw sizeFailure()
                        output.write(buffer, 0, count)
                        if (progress.report(written, declared)) {
                            onDetailedProgress(PersistentTransferProgress(written, declared, longArrayOf(written), 1, "单线程"))
                        }
                    }
                }
                output.flush()
            }
            if (declared != null && declared != written) {
                throw PersistentDownloadException(DownloadFailureCode.CONTENT_CHANGED, "下载响应长度不完整")
            }
            RandomAccessFile(destination, "rw").use { it.fd.sync() }
            progress.force(written, declared ?: written)
            onDetailedProgress(PersistentTransferProgress(written, declared ?: written, longArrayOf(written), 1, "单线程"))
            return PersistentDownloadResult(written, it.header("Content-Type")?.take(MAX_MIME_LENGTH))
        }
    }

    /**
     * 所有跳转均由应用逐跳解析，OkHttp 自动跳转保持关闭。
     * 每个新请求重新触发过滤 DNS，跨主机跳转不能继承已验证结论。
     * 返回的 Response 由调用方关闭，跳转中间响应在此立即关闭。
     * Range/If-Range 可跨合法跳转保留，但 Cookie/Authorization/Referer 从不生成。
     * 重定向错误只返回分类文本，不把 Location 的用户输入写入异常消息。
     */
    private fun executeRedirects(
        context: DownloadRequestContext,
        initialUrl: String,
        method: String,
        headers: Map<String, String>,
        isCancelled: () -> Boolean,
    ): Response {
        var current = PublicHttpsPolicy.canonicalize(initialUrl).toHttpUrl()
        repeat(MAX_REDIRECTS + 1) { redirectIndex ->
            checkCancelled(isCancelled)
            val sameOrigin = current.scheme == context.originalUrl.scheme &&
                current.host == context.originalUrl.host && current.port == context.originalUrl.port
            val taskHeaders = DownloadRequestHeaderPolicy.forRedirect(context.requestHeaders, sameOrigin)
            val request = Request.Builder().url(current).method(method, null)
                .header("Accept-Encoding", "identity")
                .apply {
                    taskHeaders.forEach { (name, value) -> header(name, value) }
                    // Range/If-Range 由引擎在任务头之后写入，调用方无法覆盖分片边界。
                    headers.forEach { (name, value) -> header(name, value) }
                }
                .build()
            val call = client.newCall(request)
            activeCalls += call
            if (cancelled.get()) call.cancel()
            val response = try { call.execute() } catch (error: PolicyAddressException) {
                throw PersistentDownloadException(DownloadFailureCode.NETWORK_POLICY, "下载地址解析被安全策略拒绝", error)
            } catch (error: IOException) {
                if (cancelled.get() || isCancelled()) throw DownloadStoppedException()
                throw PersistentDownloadException(DownloadFailureCode.NETWORK, "下载网络暂时不可用", error, true)
            }
            if (response.code !in REDIRECT_CODES) return response
            val location = response.header("Location")
            response.close()
            if (location == null || redirectIndex >= MAX_REDIRECTS) {
                throw PersistentDownloadException(DownloadFailureCode.HTTP, "下载重定向无效或次数过多")
            }
            current = try { PublicHttpsPolicy.redirect(current, location) } catch (error: IllegalArgumentException) {
                throw PersistentDownloadException(DownloadFailureCode.NETWORK_POLICY, "下载重定向被安全策略拒绝", error)
            }
        }
        throw PersistentDownloadException(DownloadFailureCode.HTTP, "下载重定向次数过多")
    }

    /**
     * 私有 part 的父目录只由应用控制，用户输入不会参与路径拼接。
     * 旧 part 无法删除时直接失败，避免覆盖语义不确定的残留文件。
     * mkdirs 失败最终由文件打开显式报错，不会尝试切换到共享存储目录。
     * 清理仅针对精确 part 路径，任何网络错误都不会调用 SAF delete。
     */
    private fun prepareDestination(file: File) {
        file.parentFile?.mkdirs()
        if (file.exists() && !file.delete()) {
            throw PersistentDownloadException(DownloadFailureCode.INTERNAL, "无法清理私有临时文件")
        }
    }

    /**
     * 已知长度下载在预分配或写入前检查可用空间。
     * 该检查是快速失败提示，实际写入仍处理系统配额变化与 I/O 错误。
     * 未知长度不能可靠预估空间，逐块大小上限与 I/O 异常构成最终保护。
     * usableSpace 不足被归为 SIZE_LIMIT，不进入网络瞬态重试。
     */
    private fun ensureSpace(file: File, bytes: Long) {
        val usable = file.parentFile?.usableSpace ?: 0L
        if (usable < bytes) throw PersistentDownloadException(DownloadFailureCode.SIZE_LIMIT, "私有临时空间不足")
    }

    /**
     * 取消作为受控异常穿过网络与文件循环。
     * 它不携带任务信息，避免异常链被系统日志记录时暴露元数据。
     * Worker 会用 generation 区分系统停止与用户取消，引擎不读取数据库状态。
     * 活跃 HTTP Call 可由取消命令主动关闭；其他平台阻塞由超时兜底。
     */
    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (cancelled.get() || isCancelled()) throw DownloadStoppedException()
    }

    /**
     * 仅 5xx、408 与 429 属于有限重试；其他 4xx 通常需要用户修改 URL。
     * 错误消息只含状态码，不包含请求地址或响应体。
     */
    private fun httpFailure(code: Int) = PersistentDownloadException(
        if (code >= 500) DownloadFailureCode.HTTP_SERVER else DownloadFailureCode.HTTP,
        "下载服务器返回 HTTP $code",
        retryable = code >= 500 || code == 408 || code == 429,
    )

    /** 大小失败是永久条件，Worker 不应通过系统退避重复消耗流量。 */
    private fun sizeFailure() = PersistentDownloadException(DownloadFailureCode.SIZE_LIMIT, "下载文件超过 512 MiB 限制")

    /**
     * 区间均匀覆盖 [0,total)，不重叠也不留洞。
     * 连接数先限制到 1–4，极小文件不会创建空分片。
     */
    private fun split(total: Long, configured: Int): List<ByteRange> {
        val count = minOf(configured.coerceIn(1, MAX_CONNECTIONS), total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        val partSize = (total + count - 1L) / count
        return buildList {
            var start = 0L
            while (start < total) {
                val end = minOf(total - 1L, start + partSize - 1L)
                add(ByteRange(start, end))
                start = end + 1L
            }
        }
    }

    /** identity 是大小与 Range 校验可解释的唯一内容编码。 */
    private fun isIdentity(value: String?): Boolean = value.isNullOrBlank() || value.equals("identity", true)

    private class ProgressThrottler(private val sink: (Long, Long?) -> Unit) {
        private var lastBytes = 0L
        private var lastTime = 0L

        @Synchronized
        /** 字节和时间任一阈值达到即可发布，兼顾低速可见性与 SQLite 写放大。 */
        fun report(bytes: Long, total: Long?): Boolean {
            val now = System.currentTimeMillis()
            if (bytes - lastBytes < PROGRESS_BYTES && now - lastTime < PROGRESS_MS) return false
            lastBytes = bytes
            lastTime = now
            sink(bytes, total)
            return true
        }

        @Synchronized
        /** 完成事件绕过节流，确保界面最终进度与落盘字节一致。 */
        fun force(bytes: Long, total: Long?) {
            lastBytes = bytes
            lastTime = System.currentTimeMillis()
            sink(bytes, total)
        }
    }

    private data class RangeProbe(val finalUrl: HttpUrl, val length: Long, val etag: String)

    private data class DownloadRequestContext(
        val originalUrl: HttpUrl,
        val requestHeaders: Map<String, String>,
    )

    private data class ByteRange(val start: Long, val end: Long) {
        val length: Long get() = end - start + 1L
    }

    private companion object {
        const val DEFAULT_CONNECTIONS = 4
        const val MAX_CONNECTIONS = 8
        const val MAX_REDIRECTS = 5
        const val BUFFER_SIZE = 32 * 1024
        const val PROGRESS_BYTES = 256L * 1024L
        const val PROGRESS_MS = 500L
        const val MAX_MIME_LENGTH = 256
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
    }
}

internal class DownloadStoppedException : IOException("下载已停止")

private class RangeUnavailableException(message: String, cause: Throwable? = null) : IOException(message, cause)

private class PolicyAddressException(cause: Throwable) : java.net.UnknownHostException("域名地址被安全策略拒绝") {
    init { initCause(cause) }
}

/** 精确大小边界与实体版本判断独立为纯策略，避免网络测试分配 512 MiB 内存。 */
internal object PersistentTransferPolicy {
    const val MAX_FILE_BYTES = 512L * 1024L * 1024L
    private val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)")

    /** 零字节单连接合法；超过精确上限一字节即拒绝。 */
    fun isAllowedResponseLength(length: Long): Boolean = length in 0L..MAX_FILE_BYTES

    /** 分片需要至少一个字节，否则没有可构造的闭区间。 */
    fun isSegmentableLength(length: Long): Boolean = length in 1L..MAX_FILE_BYTES

    /**
     * 弱 ETag 不能证明多个 Range 属于同一实体版本。
     * 控制字符或未加引号的值也不能进入 If-Range。
     */
    fun strongEtag(raw: String?): String? {
        val value = raw?.trim { it == ' ' || it == '\t' } ?: return null
        if (value.startsWith("W/", true) || value.length < 2 || value.first() != '"' || value.last() != '"') return null
        val opaque = value.substring(1, value.lastIndex)
        return value.takeIf { opaque.none { char -> char == '"' || char.code in 0..31 || char.code == 127 } }
    }

    /** Content-Range 的起止和总长必须与本地期望完全相等。 */
    fun matchesContentRange(value: String?, start: Long, end: Long, total: Long): Boolean {
        val match = CONTENT_RANGE.matchEntire(value ?: return false) ?: return false
        return match.groupValues[1].toLongOrNull() == start &&
            match.groupValues[2].toLongOrNull() == end &&
            match.groupValues[3].toLongOrNull() == total
    }
}
