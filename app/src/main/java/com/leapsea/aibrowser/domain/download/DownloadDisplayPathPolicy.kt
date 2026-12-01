package com.leapsea.aibrowser.domain.download

/**
 * 将 SAF 文档标识转为仅用于展示和复制的完整地址。
 * 
 * 返回值不参与文件 I/O；真实读写始终使用系统授权的 content URI。
 */
object DownloadDisplayPathPolicy {
    fun fromWorkingDirectory(authority: String?, directoryDocumentId: String, fileName: String): String {
        val directory = documentAddress(authority, directoryDocumentId)
        return join(directory, fileName)
    }

    fun fromDocument(authority: String?, documentId: String, fallbackName: String): String {
        return documentAddress(authority, documentId).ifBlank { fallbackName }
    }

    private fun documentAddress(authority: String?, documentId: String): String {
        val volume = documentId.substringBefore(':', missingDelimiterValue = "")
        val relative = documentId.substringAfter(':', missingDelimiterValue = documentId).trim('/')
        if (authority != EXTERNAL_STORAGE_AUTHORITY || volume.isBlank()) return documentId.trim('/')
        val root = when (volume.lowercase()) {
            PRIMARY_VOLUME -> PRIMARY_STORAGE_ROOT
            HOME_VOLUME -> HOME_STORAGE_ROOT
            else -> "$REMOVABLE_STORAGE_ROOT/$volume"
        }
        return join(root, relative)
    }

    private fun join(parent: String, child: String): String = when {
        parent.isBlank() -> child
        child.isBlank() -> parent
        else -> parent.trimEnd('/') + "/" + child.trimStart('/')
    }

    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    private const val PRIMARY_VOLUME = "primary"
    private const val HOME_VOLUME = "home"
    private const val PRIMARY_STORAGE_ROOT = "/storage/emulated/0"
    private const val HOME_STORAGE_ROOT = "/storage/emulated/0/Documents"
    private const val REMOVABLE_STORAGE_ROOT = "/storage"
}
