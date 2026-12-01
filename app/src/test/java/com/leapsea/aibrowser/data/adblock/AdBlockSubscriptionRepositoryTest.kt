package com.leapsea.aibrowser.data.adblock

import com.leapsea.aibrowser.domain.adblock.AdBlockSubscription
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 文件仓储：元数据与正文分离、原子替换、去重、删除与旧版迁移。 */
class AdBlockSubscriptionRepositoryTest {
    private val root = Files.createTempDirectory("adblock-repo-test").toFile()

    @After
    fun clean() {
        // 只删除本测试创建的临时目录。
        root.deleteRecursively()
    }

    private fun subscription(id: String = "easylist-1", url: String = "https://easylist.to/easylist/easylist.txt") =
        AdBlockSubscription(id = id, name = "EasyList", url = url, enabled = true)

    @Test
    fun `metadata and rules survive recreation and disabling keeps rules`() {
        val repository = FileAdBlockSubscriptionRepository(root)
        assertTrue(repository.add(subscription()))
        val revision = repository.revision()
        repository.storeRules(subscription().copy(networkRuleCount = 1, lastSuccessfulUpdateEpochMs = 5L), "||ads.example^")
        assertNotEquals(revision, repository.revision())
        assertTrue(repository.setEnabled("easylist-1", false))

        val reopened = FileAdBlockSubscriptionRepository(root)
        val stored = reopened.all().single()
        assertFalse(stored.enabled)
        assertEquals(1, stored.networkRuleCount)
        assertEquals("||ads.example^", reopened.readRules("easylist-1"))
    }

    @Test
    fun `duplicates are rejected by canonical url and delete removes rules`() {
        val repository = FileAdBlockSubscriptionRepository(root)
        assertTrue(repository.add(subscription()))
        assertFalse(repository.add(subscription(id = "other", url = "https://EASYLIST.to:443/easylist/easylist.txt#x")))
        repository.storeRules(subscription(), "||a.example^")
        assertTrue(repository.delete("easylist-1"))
        assertTrue(repository.all().isEmpty())
        assertNull(repository.readRules("easylist-1"))
    }

    @Test
    fun `invalid ids never escape the lists directory`() {
        val repository = FileAdBlockSubscriptionRepository(root)
        assertNull(repository.readRules("../../etc/passwd"))
    }

    @Test
    fun `legacy preferences are migrated once then deleted`() {
        var deleted = 0
        val legacy = listOf(
            LegacyAdBlockSubscription("easylist", "EasyList", "https://easylist.to/easylist/easylist.txt", true, 7L, listOf("||a.example^", "||b.example^")),
        )
        val repository = FileAdBlockSubscriptionRepository(root, legacySource = { legacy }, onLegacyMigrated = { deleted++ })
        val migrated = repository.all().single()
        assertEquals(1, deleted)
        assertEquals(7L, migrated.lastSuccessfulUpdateEpochMs)
        assertEquals("||a.example^\n||b.example^", repository.readRules(migrated.id))
        // 已有新格式后不再读取旧数据。
        FileAdBlockSubscriptionRepository(root, legacySource = { error("must not read") }).all()
    }
}
