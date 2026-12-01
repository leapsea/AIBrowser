package com.leapsea.aibrowser.data.translation

import android.content.Context
import com.leapsea.aibrowser.domain.translation.TranslationModelStorageInspector
import com.leapsea.aibrowser.domain.translation.TranslationModelStoragePolicy
import com.leapsea.aibrowser.domain.translation.TranslationModelStorageSizes
import java.io.File

/**
 * 统计 ML Kit 翻译模型在应用私有目录中的占用。
 *
 * 模型由 :translation 进程下载，但目录位于同一应用数据目录下，任意进程都可只读统计，
 * 因此无需新增跨进程接口，也不会因此加载 ML Kit SDK。目录不存在或读取失败时返回空结果。
 */
class FileTranslationModelStorageInspector(context: Context) : TranslationModelStorageInspector {
    // ML Kit 以 "com.google.mlkit.%s.models" 命名各功能的模型根目录，位于 no_backup 下。
    private val root = File(context.noBackupFilesDir, MODEL_ROOT)

    override fun sizes(downloadedLanguageTags: Set<String>): TranslationModelStorageSizes {
        val directories = root.listFiles()?.filter(File::isDirectory) ?: return TranslationModelStorageSizes()
        val bytes = directories.associate { it.name to sizeOf(it) }
        return TranslationModelStoragePolicy.attribute(bytes, downloadedLanguageTags)
    }

    // 只累加普通文件长度；单个目录读取失败按 0 计，不影响其他目录。
    private fun sizeOf(directory: File): Long = runCatching {
        directory.walkTopDown().filter { it.isFile }.sumOf(File::length)
    }.getOrDefault(0L)

    private companion object {
        const val MODEL_ROOT = "com.google.mlkit.translate.models"
    }
}
