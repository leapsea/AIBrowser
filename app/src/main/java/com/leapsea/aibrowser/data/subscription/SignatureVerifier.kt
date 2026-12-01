package com.leapsea.aibrowser.data.subscription

import android.util.Base64
import com.leapsea.aibrowser.core.AppError
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

object SignatureVerifier {
    private const val ALGORITHM = "SHA256withRSA"

    fun verify(payload: ByteArray, signatureBase64: String, publicKeyPem: String) {
        try {
            val keyBytes = publicKeyPem
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replace(Regex("\\s+"), "")
                .let { Base64.decode(it, Base64.DEFAULT) }
            val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
            val signature = Signature.getInstance(ALGORITHM).apply {
                initVerify(publicKey)
                update(payload)
            }
            val signatureBytes = Base64.decode(signatureBase64, Base64.DEFAULT)
            if (!signature.verify(signatureBytes)) {
                throw AppError.Signature("规则订阅签名验证失败")
            }
        } catch (error: AppError) {
            throw error
        } catch (error: Exception) {
            throw AppError.Signature("订阅公钥或签名格式无效", error)
        }
    }
}

