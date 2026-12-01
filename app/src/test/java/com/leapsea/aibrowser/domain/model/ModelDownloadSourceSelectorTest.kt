package com.leapsea.aibrowser.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.URI

class ModelDownloadSourceSelectorTest {
    private val model = DownloadableModel(
        id = "test-model",
        version = "1",
        runtime = "llama.cpp",
        contextLengthTokens = 1,
        size = 1,
        sha256 = "a".repeat(64),
        license = "apache-2.0",
        defaultUrl = URI("https://huggingface.co/Qwen/model.gguf"),
        cnFallbackUrl = URI("https://www.modelscope.cn/models/Qwen/model.gguf"),
    )

    @Test
    fun `routes CN to ModelScope fallback`() {
        assertEquals(model.cnFallbackUrl, ModelDownloadSourceSelector.select(model, " CN "))
    }

    @Test
    fun `routes empty invalid and failed lookup values to default`() {
        listOf<String?>(null, "", "US", "unknown", "C N").forEach { countryCode ->
            assertEquals(model.defaultUrl, ModelDownloadSourceSelector.select(model, countryCode))
        }
    }

    @Test
    fun `routes CN to default without a fallback`() {
        assertEquals(model.defaultUrl, ModelDownloadSourceSelector.select(model.copy(cnFallbackUrl = null), "CN"))
    }
}
