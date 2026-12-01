package com.leapsea.aibrowser.data.subscription

import android.util.Base64
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.data.automation.RuleJsonCodec
import com.leapsea.aibrowser.domain.automation.AutomationRepository
import com.leapsea.aibrowser.domain.automation.RuleSubscription
import com.leapsea.aibrowser.domain.automation.RuleValidator
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

class RuleSubscriptionClient(
    private val repository: AutomationRepository,
) {
    fun sync(subscription: RuleSubscription): Int {
        if (!subscription.enabled) return 0
        val envelopeBytes = download(subscription.url)
        val envelope = runCatching { JSONObject(envelopeBytes.toString(Charsets.UTF_8)) }
            .getOrElse { throw AppError.Subscription("订阅响应不是有效 JSON", it) }
        if (envelope.optString("algorithm") != "SHA256withRSA") {
            throw AppError.Subscription("订阅只支持 SHA256withRSA")
        }
        val payload = decodeBase64(envelope.optString("payload"), "payload")
        if (payload.size > MAX_PAYLOAD_BYTES) throw AppError.Subscription("规则 payload 超过 1MiB")
        SignatureVerifier.verify(
            payload = payload,
            signatureBase64 = envelope.optString("signature"),
            publicKeyPem = subscription.publicKeyPem,
        )
        val rules = RuleJsonCodec.decodeFeed(payload.toString(Charsets.UTF_8), subscription.url)
        repository.replaceRulesFromSource(subscription.url, rules)
        repository.markSubscriptionSynced(subscription.id, System.currentTimeMillis())
        return rules.size
    }

    private fun download(address: String): ByteArray {
        val original = requireHttps(address)
        var current = original
        repeat(MAX_REDIRECTS + 1) { redirectCount ->
            val connection = URL(current.toString()).openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("User-Agent", "AIBrowser-Rules/1")
                val code = connection.responseCode
                if (code in 300..399) {
                    if (redirectCount == MAX_REDIRECTS) throw AppError.Subscription("订阅重定向次数过多")
                    val location = connection.getHeaderField("Location")
                        ?: throw AppError.Subscription("订阅重定向缺少 Location")
                    val redirected = current.resolve(location)
                    requireHttps(redirected.toString())
                    if (!redirected.host.equals(original.host, ignoreCase = true)) {
                        throw AppError.Subscription("拒绝跨域订阅重定向")
                    }
                    current = redirected
                    return@repeat
                }
                if (code !in 200..299) throw AppError.Subscription("订阅服务器返回 HTTP $code")
                return connection.inputStream.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8 * 1024)
                    var total = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_ENVELOPE_BYTES) throw AppError.Subscription("订阅响应超过大小限制")
                        output.write(buffer, 0, read)
                    }
                    output.toByteArray()
                }
            } finally {
                connection.disconnect()
            }
        }
        throw AppError.Subscription("订阅下载失败")
    }

    private fun requireHttps(address: String): URI {
        val uri = RuleValidator.requireHttpUrl(address)
        if (uri.scheme != "https") throw AppError.InvalidInput("规则订阅必须使用 HTTPS")
        return uri
    }

    private fun decodeBase64(value: String, field: String): ByteArray = try {
        if (value.isBlank()) throw IllegalArgumentException("blank")
        Base64.decode(value, Base64.DEFAULT)
    } catch (error: Exception) {
        throw AppError.Subscription("订阅 $field 不是有效 Base64", error)
    }

    companion object {
        private const val MAX_REDIRECTS = 3
        private const val MAX_PAYLOAD_BYTES = 1024 * 1024
        private const val MAX_ENVELOPE_BYTES = 1536 * 1024
    }
}

