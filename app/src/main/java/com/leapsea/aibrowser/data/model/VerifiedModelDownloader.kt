package com.leapsea.aibrowser.data.model

import com.leapsea.aibrowser.domain.model.DownloadableModel
import com.leapsea.aibrowser.domain.model.ModelCatalog
import com.leapsea.aibrowser.domain.model.ModelDownloadCancellation
import com.leapsea.aibrowser.domain.model.ModelDownloadError
import com.leapsea.aibrowser.domain.model.ModelDownloadRepository
import com.leapsea.aibrowser.domain.model.ModelDownloadRequest
import com.leapsea.aibrowser.domain.model.ModelDownloadResult
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest

/**
 * 把目录中选定的模型下载到 `<Context.filesDir>/models`。
 *
 * 构造参数是应用私有的 files 目录（而非用户选择的存储位置），让存储策略显式可见，并使 JVM 测试不依赖 Android 框架 API。它刻意没有接入 AppGraph：未来的界面必须让下载成为显式操作。
 */
internal class VerifiedModelDownloader(
    private val appFilesDirectory: File,
    private val httpClient: ModelHttpClient = HttpUrlConnectionModelHttpClient(),
    private val availableSpace: (File) -> Long = File::getUsableSpace,
    private val fileMover: ModelFileMover = NioModelFileMover,
    private val config: ModelDownloadConfig = ModelDownloadConfig(),
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) : ModelDownloadRepository {
    override fun download(
        request: ModelDownloadRequest,
        cancellation: ModelDownloadCancellation,
    ): ModelDownloadResult {
        val model = resolveRequest(request) ?: return ModelDownloadResult.Failed(
            ModelDownloadError.InvalidRequest("模型 ID、目录或下载地址不匹配"),
        )
        if (cancellation.isCancelled()) return ModelDownloadResult.Failed(ModelDownloadError.Cancelled)

        val directory = File(appFilesDirectory, MODELS_DIRECTORY)
        val fileName = safeFileName(model) ?: return ModelDownloadResult.Failed(
            ModelDownloadError.InvalidRequest("模型文件名不安全"),
        )
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
            return ModelDownloadResult.Failed(ModelDownloadError.Storage("无法创建模型目录"))
        }
        if (!directory.isDirectory) return ModelDownloadResult.Failed(ModelDownloadError.Storage("模型目录不可用"))
        val target = File(directory, fileName)
        when (val existing = verifyExisting(target, model, fileName, cancellation)) {
            is ExistingState.Verified -> return existing.result
            ExistingState.Cancelled -> return ModelDownloadResult.Failed(ModelDownloadError.Cancelled)
            ExistingState.NotVerified -> Unit
        }
        cleanupStaleParts(directory, fileName)
        if (target.exists()) {
            return ModelDownloadResult.Failed(ModelDownloadError.ExistingFileConflict(fileName))
        }

        val freeBytes = availableSpace(directory)
        if (freeBytes < model.size) {
            return ModelDownloadResult.Failed(ModelDownloadError.InsufficientStorage(model.size, freeBytes))
        }

        var lastFailure: ModelDownloadError? = null
        repeat(config.maxAttempts) { attempt ->
            if (cancellation.isCancelled()) return ModelDownloadResult.Failed(ModelDownloadError.Cancelled)
            when (val outcome = downloadAttempt(directory, target, fileName, model, request, cancellation)) {
                is AttemptOutcome.Success -> return ModelDownloadResult.Downloaded(
                    modelId = model.id,
                    version = model.version,
                    fileName = fileName,
                    bytes = outcome.bytes,
                    sha256 = model.sha256,
                )
                is AttemptOutcome.Failure -> {
                    lastFailure = outcome.error
                    if (!outcome.retryable || attempt + 1 >= config.maxAttempts) {
                        return ModelDownloadResult.Failed(outcome.error)
                    }
                    if (!awaitRetry(cancellation)) return ModelDownloadResult.Failed(ModelDownloadError.Cancelled)
                }
                is AttemptOutcome.AlreadyVerified -> return outcome.result
            }
        }
        return ModelDownloadResult.Failed(lastFailure ?: ModelDownloadError.Network("下载未完成"))
    }

    private fun resolveRequest(request: ModelDownloadRequest): DownloadableModel? {
        val catalog: ModelCatalog = request.catalog
        if (!ModelCatalogIntegrityPolicy.isVerifiedCatalog(catalog)) return null
        val model = catalog.models.singleOrNull { it.id == request.modelId } ?: return null
        if (request.sourceUrl != model.defaultUrl && request.sourceUrl != model.cnFallbackUrl) return null
        return try {
            ModelDownloadRedirectPolicy.validateInitial(request.sourceUrl)
            model
        } catch (_: RedirectPolicyException) {
            null
        }
    }

    private fun verifyExisting(
        target: File,
        model: DownloadableModel,
        fileName: String,
        cancellation: ModelDownloadCancellation,
    ): ExistingState {
        if (!target.isFile || target.length() != model.size) return ExistingState.NotVerified
        when (val hash = sha256(target.inputStream(), cancellation)) {
            HashOutcome.Cancelled -> return ExistingState.Cancelled
            is HashOutcome.Failed -> return ExistingState.NotVerified
            is HashOutcome.Completed -> if (!hash.value.equals(model.sha256, ignoreCase = true)) {
                return ExistingState.NotVerified
            }
        }
        return ExistingState.Verified(
            ModelDownloadResult.AlreadyVerified(model.id, model.version, fileName, model.size, model.sha256),
        )
    }

    private fun downloadAttempt(
        directory: File,
        target: File,
        fileName: String,
        model: DownloadableModel,
        request: ModelDownloadRequest,
        cancellation: ModelDownloadCancellation,
    ): AttemptOutcome {
        val temp = runCatching {
            File.createTempFile(".$fileName-", PART_SUFFIX, directory)
        }.getOrElse { return AttemptOutcome.Failure(ModelDownloadError.Storage("无法创建临时模型文件"), false) }
        try {
            var currentUrl = request.sourceUrl
            var redirects = 0
            while (true) {
                if (cancellation.isCancelled()) return AttemptOutcome.Failure(ModelDownloadError.Cancelled, false)
                val response = try {
                    httpClient.open(currentUrl, config.connectTimeoutMs, config.readTimeoutMs)
                } catch (error: IOException) {
                    return AttemptOutcome.Failure(ModelDownloadError.Network(stableErrorCode(error)), true)
                }
                val outcome: AttemptOutcome? = response.use { connection ->
                    if (connection.statusCode in REDIRECT_CODES) {
                        val location = connection.header(LOCATION_HEADER)
                            ?: return@use AttemptOutcome.Failure(
                                ModelDownloadError.RedirectRejected("重定向缺少地址"),
                                false,
                            )
                        if (redirects >= config.maxRedirects) {
                            return@use AttemptOutcome.Failure(
                                ModelDownloadError.RedirectRejected("重定向次数超过限制"),
                                false,
                            )
                        }
                        currentUrl = try {
                            ModelDownloadRedirectPolicy.resolve(request.sourceUrl, currentUrl, location)
                        } catch (error: RedirectPolicyException) {
                            return@use AttemptOutcome.Failure(
                                ModelDownloadError.RedirectRejected(stableErrorCode(error)),
                                false,
                            )
                        }
                        redirects++
                        null
                    } else if (connection.statusCode !in HTTP_SUCCESS_RANGE) {
                        AttemptOutcome.Failure(
                            ModelDownloadError.HttpStatus(connection.statusCode),
                            connection.statusCode in RETRYABLE_HTTP_CODES,
                        )
                    } else if (connection.contentLength >= 0L && connection.contentLength != model.size) {
                        AttemptOutcome.Failure(
                            ModelDownloadError.ContentLengthMismatch(model.size, connection.contentLength),
                            false,
                        )
                    } else when (val written = connection.body().use {
                        writeAndVerify(temp, it, model, cancellation)
                    }) {
                        is WriteOutcome.Completed -> {
                            if (target.exists()) {
                                return when (val existing = verifyExisting(target, model, fileName, cancellation)) {
                                    is ExistingState.Verified -> AttemptOutcome.AlreadyVerified(existing.result)
                                    ExistingState.Cancelled -> AttemptOutcome.Failure(ModelDownloadError.Cancelled, false)
                                    ExistingState.NotVerified -> AttemptOutcome.Failure(
                                        ModelDownloadError.ExistingFileConflict(fileName),
                                        false,
                                    )
                                }
                            }
                            try {
                                fileMover.moveAtomically(temp, target)
                                AttemptOutcome.Success(written.bytes)
                            } catch (_: FileAlreadyExistsException) {
                                when (val existing = verifyExisting(target, model, fileName, cancellation)) {
                                    is ExistingState.Verified -> AttemptOutcome.AlreadyVerified(existing.result)
                                    ExistingState.Cancelled -> AttemptOutcome.Failure(ModelDownloadError.Cancelled, false)
                                    ExistingState.NotVerified -> AttemptOutcome.Failure(
                                        ModelDownloadError.ExistingFileConflict(fileName),
                                        false,
                                    )
                                }
                            } catch (error: AtomicMoveNotSupportedException) {
                                AttemptOutcome.Failure(ModelDownloadError.Storage("文件系统不支持原子安装"), false)
                            } catch (error: IOException) {
                                AttemptOutcome.Failure(ModelDownloadError.Storage(stableErrorCode(error)), false)
                            }
                        }
                        is WriteOutcome.Failed -> AttemptOutcome.Failure(written.error, written.retryable)
                    }
                }
                if (outcome != null) return outcome
                // 该响应是允许的重定向；它的 close() 已在进入下一跳之前完成。
            }
        } catch (error: IOException) {
            return AttemptOutcome.Failure(ModelDownloadError.Network(stableErrorCode(error)), error is SocketTimeoutException)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun writeAndVerify(
        temp: File,
        input: InputStream,
        model: DownloadableModel,
        cancellation: ModelDownloadCancellation,
    ): WriteOutcome {
        val digest = MessageDigest.getInstance(SHA_256)
        var total = 0L
        return try {
            FileOutputStream(temp).use { output ->
                val buffer = ByteArray(config.bufferSize)
                while (true) {
                    if (cancellation.isCancelled()) return WriteOutcome.Failed(ModelDownloadError.Cancelled, false)
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    total += count
                    if (total > model.size) return WriteOutcome.Failed(
                        ModelDownloadError.SizeMismatch(model.size, total),
                        false,
                    )
                    output.write(buffer, 0, count)
                    digest.update(buffer, 0, count)
                }
                output.fd.sync()
            }
            if (total != model.size) return WriteOutcome.Failed(ModelDownloadError.SizeMismatch(model.size, total), false)
            val actualHash = digest.digest().toHex()
            if (!actualHash.equals(model.sha256, ignoreCase = true)) {
                return WriteOutcome.Failed(ModelDownloadError.ChecksumMismatch(model.sha256, actualHash), false)
            }
            WriteOutcome.Completed(total)
        } catch (error: IOException) {
            WriteOutcome.Failed(ModelDownloadError.Network(stableErrorCode(error)), true)
        }
    }

    private fun sha256(input: InputStream, cancellation: ModelDownloadCancellation): HashOutcome = try {
        input.use {
        val digest = MessageDigest.getInstance(SHA_256)
        val buffer = ByteArray(config.bufferSize)
        while (true) {
            if (cancellation.isCancelled()) return HashOutcome.Cancelled
            val count = it.read(buffer)
            if (count < 0) break
            if (count > 0) digest.update(buffer, 0, count)
        }
        HashOutcome.Completed(digest.digest().toHex())
        }
    } catch (_: IOException) {
        HashOutcome.Failed
    }

    private fun cleanupStaleParts(directory: File, fileName: String) {
        val prefix = ".$fileName-"
        directory.listFiles()
            ?.asSequence()
            ?.filter { file -> file.isFile && file.name.startsWith(prefix) && file.name.endsWith(PART_SUFFIX) }
            ?.filter { file -> System.currentTimeMillis() - file.lastModified() >= STALE_PART_AGE_MS }
            ?.take(MAX_STALE_PARTS_PER_REQUEST)
            ?.forEach { it.delete() }
    }

    private fun awaitRetry(cancellation: ModelDownloadCancellation): Boolean {
        var remaining = config.retryBackoffMs
        while (remaining > 0L) {
            if (cancellation.isCancelled()) return false
            val slice = minOf(remaining, RETRY_CANCELLATION_POLL_MS)
            try {
                sleeper(slice)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
            remaining -= slice
        }
        return !cancellation.isCancelled()
    }

    private fun safeFileName(model: DownloadableModel): String? {
        if (!SAFE_ID.matches(model.id) || !SAFE_VERSION.matches(model.version)) return null
        return "${model.id}-${model.version}.gguf"
    }

    /** 返回的错误中绝不包含 URL、文件系统路径或带签名的查询串。 */
    private fun stableErrorCode(error: Throwable): String = error.javaClass.simpleName

    private sealed interface AttemptOutcome {
        data class Success(val bytes: Long) : AttemptOutcome
        data class AlreadyVerified(val result: ModelDownloadResult.AlreadyVerified) : AttemptOutcome
        data class Failure(val error: ModelDownloadError, val retryable: Boolean) : AttemptOutcome
    }

    private sealed interface WriteOutcome {
        data class Completed(val bytes: Long) : WriteOutcome
        data class Failed(val error: ModelDownloadError, val retryable: Boolean) : WriteOutcome
    }

    private sealed interface ExistingState {
        data class Verified(val result: ModelDownloadResult.AlreadyVerified) : ExistingState
        data object NotVerified : ExistingState
        data object Cancelled : ExistingState
    }

    private sealed interface HashOutcome {
        data class Completed(val value: String) : HashOutcome
        data object Cancelled : HashOutcome
        data object Failed : HashOutcome
    }

    companion object {
        private const val MODELS_DIRECTORY = "models"
        private const val PART_SUFFIX = ".part"
        private const val SHA_256 = "SHA-256"
        private const val LOCATION_HEADER = "Location"
        private const val STALE_PART_AGE_MS = 24L * 60L * 60L * 1_000L
        private const val MAX_STALE_PARTS_PER_REQUEST = 16
        private const val RETRY_CANCELLATION_POLL_MS = 50L
        private val SAFE_ID = Regex("[a-z0-9][a-z0-9.-]{0,127}")
        private val SAFE_VERSION = Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}")
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val HTTP_SUCCESS_RANGE = 200..299
        private val RETRYABLE_HTTP_CODES = setOf(408, 429, 500, 502, 503, 504)
    }
}

internal data class ModelDownloadConfig(
    val connectTimeoutMs: Int = 15_000,
    val readTimeoutMs: Int = 30_000,
    val maxRedirects: Int = 5,
    val maxAttempts: Int = 3,
    val retryBackoffMs: Long = 250,
    val bufferSize: Int = 32 * 1024,
) {
    init {
        require(connectTimeoutMs > 0 && readTimeoutMs > 0)
        require(maxRedirects in 0..10 && maxAttempts in 1..3 && retryBackoffMs in 0..5_000)
        require(bufferSize in 1_024..128 * 1024)
    }
}

internal fun interface ModelFileMover {
    @Throws(IOException::class)
    fun moveAtomically(source: File, target: File)
}

internal object NioModelFileMover : ModelFileMover {
    override fun moveAtomically(source: File, target: File) {
        Files.move(source.toPath(), target.toPath(), ATOMIC_MOVE)
    }
}

private fun ByteArray.toHex(): String = joinToString(separator = "") { byte -> "%02x".format(byte) }
