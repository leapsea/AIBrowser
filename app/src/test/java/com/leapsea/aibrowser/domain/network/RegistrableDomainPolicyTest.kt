package com.leapsea.aibrowser.domain.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 可注册域近似只用于同站判断，测试覆盖常见单段、多段公共后缀与 IP。 */
class RegistrableDomainPolicyTest {
    @Test
    fun `uses last two labels unless a known multi part suffix matches`() {
        assertEquals("example.com", RegistrableDomainPolicy.siteOf("a.b.Example.COM."))
        assertEquals("example.com.cn", RegistrableDomainPolicy.siteOf("img.example.com.cn"))
        assertEquals("bbc.co.uk", RegistrableDomainPolicy.siteOf("www.bbc.co.uk"))
        // 共享托管域的每个子域属于不同站点。
        assertEquals("alice.github.io", RegistrableDomainPolicy.siteOf("alice.github.io"))
        assertEquals("localhost", RegistrableDomainPolicy.siteOf("localhost"))
        assertEquals("192.168.1.2", RegistrableDomainPolicy.siteOf("192.168.1.2"))
    }

    @Test
    fun `same site requires both hosts`() {
        assertTrue(RegistrableDomainPolicy.isSameSite("cdn.example.com", "www.example.com"))
        assertFalse(RegistrableDomainPolicy.isSameSite("alice.github.io", "bob.github.io"))
        assertFalse(RegistrableDomainPolicy.isSameSite(null, "example.com"))
    }
}
