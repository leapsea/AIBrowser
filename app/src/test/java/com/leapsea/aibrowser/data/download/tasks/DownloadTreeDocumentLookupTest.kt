package com.leapsea.aibrowser.data.download.tasks

import org.junit.Assert.assertEquals
import org.junit.Test

/** 新名称在一次枚举得到的集合中选择，不再为每个候选名重新查询 SAF。 */
class DownloadTreeDocumentLookupTest {
    @Test
    fun `unique name skips occupied numbered candidates`() {
        val names = setOf("report.pdf", "report-1.pdf", "report-2.pdf")
        assertEquals("report-3.pdf", DownloadTreeDocumentLookup.uniqueName(names, "report.pdf"))
        assertEquals("archive-1", DownloadTreeDocumentLookup.uniqueName(setOf("archive"), "archive"))
    }
}
