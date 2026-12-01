package com.leapsea.aibrowser.domain.scan

import com.leapsea.aibrowser.domain.navigation.AddressBarActionPolicy

/**
 * 扫码文本必须显式包含 HTTP(S) 协议，普通文字不自动补全为网址。
 * 最终复用地址栏的主机、端口与用户信息校验，避免两套导航语义。
 */
object ScanResultUrlPolicy {
    fun openableUrl(raw: String): String? {
        val value = raw.trim()
        if (!value.startsWith("http://", ignoreCase = true) &&
            !value.startsWith("https://", ignoreCase = true)
        ) return null
        return AddressBarActionPolicy.directUrl(value)
    }
}
