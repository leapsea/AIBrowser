package com.leapsea.aibrowser.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticLogSanitizerTest {
    @Test
    fun `redacts URL query and fragment`() {
        val sanitized = DiagnosticLogSanitizer.sanitize(
            "Failed https://example.com/path?token=top-secret#access_token=also-secret.",
        )

        assertEquals("Failed https://example.com/path<redacted>.", sanitized)
        assertFalse(sanitized.contains("top-secret"))
        assertFalse(sanitized.contains("also-secret"))
    }

    @Test
    fun `redacts cookie and authorization headers`() {
        val sanitized = DiagnosticLogSanitizer.sanitize(
            "Cookie: session=abc123; theme=dark\nSet-Cookie: sid=def456\nAuthorization: Bearer jwt-secret\nrequest finished",
        )

        assertFalse(sanitized.contains("abc123"))
        assertFalse(sanitized.contains("def456"))
        assertFalse(sanitized.contains("jwt-secret"))
        assertFalse(sanitized.contains("Bearer jwt-secret"))
        assertTrue(sanitized.contains("request finished"))
    }

    @Test
    fun `redacts sensitive key values in structured and query text`() {
        val sanitized = DiagnosticLogSanitizer.sanitize(
            "password=hunter2 token: abc secret=xyz sessionId: 'session-value'",
        )

        assertFalse(sanitized.contains("hunter2"))
        assertFalse(sanitized.contains("abc"))
        assertFalse(sanitized.contains("xyz"))
        assertFalse(sanitized.contains("session-value"))
    }

    @Test
    fun `redacts mixed case sensitive values and keeps safe text`() {
        val sanitized = DiagnosticLogSanitizer.sanitize(
            "PASSWORD=alpha Api-Key: beta SESSION=gamma result=success",
        )

        assertFalse(sanitized.contains("alpha"))
        assertFalse(sanitized.contains("beta"))
        assertFalse(sanitized.contains("gamma"))
        assertTrue(sanitized.contains("result=success"))
    }
}
