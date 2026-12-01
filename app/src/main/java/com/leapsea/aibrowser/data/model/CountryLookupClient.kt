package com.leapsea.aibrowser.data.model

import com.leapsea.aibrowser.domain.model.ModelCatalog
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import org.json.JSONObject

/**
 * 为未来用户主动发起的下载流程提供有界的国家查询；刻意不接入应用启动，也从不保存公网 IP 或响应正文。
 */
class CountryLookupClient(
    private val lookupUrl: URI,
    private val connectTimeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_TIMEOUT_MS,
) {
    fun fetchCountryCode(): String? {
        if (lookupUrl != COUNTRY_LOOKUP_URI) return null
        val connection = runCatching { lookupUrl.toURL().openConnection() as HttpURLConnection }.getOrNull()
            ?: return null
        return try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "application/json")
            connection.connect()
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            if (connection.contentLengthLong > MAX_RESPONSE_BYTES) return null
            connection.inputStream.use(::readAndParseCountry)
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    internal fun readAndParseCountry(input: InputStream): String? {
        val buffer = ByteArray(MAX_RESPONSE_BYTES + 1)
        var offset = 0
        while (offset < buffer.size) {
            val count = input.read(buffer, offset, buffer.size - offset)
            if (count == -1) break
            if (count == 0) return null
            offset += count
        }
        if (offset > MAX_RESPONSE_BYTES) return null
        val response = buffer.decodeToString(0, offset)
        val country = runCatching { JSONObject(response).opt("country") as? String }.getOrNull() ?: return null
        return country.takeIf { COUNTRY_CODE_PATTERN.matches(it) }
    }

    companion object {
        private val COUNTRY_LOOKUP_URI: URI = URI("https://api.country.is/")
        private const val DEFAULT_TIMEOUT_MS = 1_500
        private const val MAX_RESPONSE_BYTES = 1_024
        private val COUNTRY_CODE_PATTERN = Regex("[A-Z]{2}")

        fun fromCatalog(catalog: ModelCatalog): CountryLookupClient = CountryLookupClient(catalog.countryLookupUrl)
    }
}
