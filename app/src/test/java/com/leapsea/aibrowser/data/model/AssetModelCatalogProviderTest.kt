package com.leapsea.aibrowser.data.model

import com.leapsea.aibrowser.core.AppError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream

class AssetModelCatalogProviderTest {
    @Test
    fun `parses verified qwen catalog`() {
        val catalog = AssetModelCatalogProvider.parse(validCatalog())

        assertEquals(1, catalog.schemaVersion)
        assertEquals("https://api.country.is/", catalog.countryLookupUrl.toString())
        assertEquals(1, catalog.models.size)
        with(catalog.models.single()) {
            assertEquals("qwen2.5-0.5b-instruct-q4-k-m", id)
            assertEquals("llama.cpp", runtime)
            assertEquals(32768, contextLengthTokens)
            assertEquals(491400032L, size)
            assertEquals("74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db", sha256)
        }
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects malicious non HTTPS model URL`() {
        AssetModelCatalogProvider.parse(validCatalog().replace(
            "https://huggingface.co/",
            "http://huggingface.co/",
        ))
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects malicious lookalike source host`() {
        AssetModelCatalogProvider.parse(validCatalog().replace(
            "https://huggingface.co/",
            "https://huggingface.co.evil.example/",
        ))
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects mutable Hugging Face branch`() {
        AssetModelCatalogProvider.parse(validCatalog().replace(
            "resolve/9217f5db79a29953eb74d5343926648285ec7e67/",
            "resolve/main/",
        ))
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects duplicate model id`() {
        AssetModelCatalogProvider.parse(validCatalog(models = """
            $MODEL,
            $MODEL
        """))
    }

    @Test
    fun `country parser accepts only a bounded uppercase country field`() {
        val client = CountryLookupClient(java.net.URI("https://api.country.is/"))

        assertEquals("CN", client.readAndParseCountry(ByteArrayInputStream("{\"country\":\"CN\"}".toByteArray())))
        assertNull(client.readAndParseCountry(ByteArrayInputStream("{\"country\":\"cn\"}".toByteArray())))
        assertNull(client.readAndParseCountry(ByteArrayInputStream(ByteArray(1025))))
    }

    private fun validCatalog(models: String = MODEL): String = """
        {
          "schemaVersion": 1,
          "countryLookupUrl": "https://api.country.is/",
          "models": [$models]
        }
    """.trimIndent()

    private companion object {
        const val MODEL = """{
          "id":"qwen2.5-0.5b-instruct-q4-k-m",
          "version":"9217f5db79a29953eb74d5343926648285ec7e67",
          "runtime":"llama.cpp",
          "contextLengthTokens":32768,
          "size":491400032,
          "sha256":"74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db",
          "license":"apache-2.0",
          "defaultUrl":"https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/9217f5db79a29953eb74d5343926648285ec7e67/qwen2.5-0.5b-instruct-q4_k_m.gguf?download=true",
          "cnFallbackUrl":"https://www.modelscope.cn/models/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/master/qwen2.5-0.5b-instruct-q4_k_m.gguf"
        }"""
    }
}
