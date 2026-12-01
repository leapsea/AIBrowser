package com.leapsea.aibrowser.data.download.tasks

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract

/**
 * 创建前检查和 Worker 提交共用同一目录枚举规则，避免提示与实际落盘判断不一致。
 * 查询失败不能被当作“文件不存在”，否则会绕过用户对覆盖行为的确认。
 */
internal object DownloadTreeDocumentLookup {
    fun findChild(resolver: ContentResolver, tree: Uri, rootId: String, name: String): Uri? =
        listChildren(resolver, tree, rootId)[name]

    /**
     * 一次枚举目录得到“显示名 → 文档 URI”。SAF 每次查询都跨进程且可能很慢，
     * 提交阶段需要同时判断同名文件、临时文件与可用的新名称，必须复用同一份快照。
     */
    fun listChildren(resolver: ContentResolver, tree: Uri, rootId: String): Map<String, Uri> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId)
        val cursor = requireNotNull(resolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null,
        )) { "无法检查下载目录" }
        return cursor.use {
            val result = LinkedHashMap<String, Uri>()
            while (it.moveToNext()) {
                val name = it.getString(1) ?: continue
                // 同名文件以第一个为准，与旧实现的逐个查找语义一致。
                result.putIfAbsent(name, DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)))
            }
            result
        }
    }

    /** 在已枚举的名称集合中寻找 `name-1.ext`、`name-2.ext` … 中第一个未占用的名称。 */
    fun uniqueName(existingNames: Set<String>, original: String): String {
        val stem = original.substringBeforeLast('.', original)
        val suffix = original.substringAfterLast('.', "").let { if (it.isBlank()) "" else ".$it" }
        var index = 1
        while ("$stem-$index$suffix" in existingNames) index += 1
        return "$stem-$index$suffix"
    }
}
