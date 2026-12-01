package com.leapsea.aibrowser.data.backup

import androidx.test.platform.app.InstrumentationRegistry
import com.leapsea.aibrowser.data.automation.BrowserDatabaseHelper
import com.leapsea.aibrowser.data.bookmarks.SQLiteBookmarkRepository
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/** 使用唯一临时库验证本机回滚与可移植备份的路径边界，不读取或覆盖用户数据库。 */
class SQLiteBrowserCoreBackupRepositoryInstrumentationTest {
    @Test fun portableSnapshotStripsIconsButLocalRollbackPreservesThem() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // 每次只操作新的临时库，finally 即使断言失败也负责删除。
        val name = "backup_rollback_${UUID.randomUUID()}.db"
        try {
            BrowserDatabaseHelper(context, name).use { helper ->
                val bookmarks = SQLiteBookmarkRepository(helper)
                // 路径只是数据库引用，不创建文件，也不读取真实图标缓存。
                val item = bookmarks.save("https://example.com/icon", "Original", "icons/original.png")
                val repository = SQLiteBrowserCoreBackupRepository(helper)
                // 同一时点分别取得外部导出模型和内部回滚句柄。
                val portable = repository.snapshot()
                val rollback = repository.captureRollback()
                assertNull(portable.bookmarks.single().iconPath)
                // 正常覆盖导入以空图标起步，不能携带其他安装的私有路径。
                repository.replace(portable)
                assertNull(bookmarks.getNode(item.id)?.iconPath)
                // 只有本机句柄能恢复原引用，证明失败补偿不会永久丢失图标。
                repository.restoreRollback(rollback)
                assertEquals("icons/original.png", bookmarks.getNode(item.id)?.iconPath)
                // 回滚后重新导出仍必须剔除路径，防止两个数据通道相互污染。
                assertNull(repository.snapshot().bookmarks.single().iconPath)
            }
        } finally { context.deleteDatabase(name) }
    }
}
