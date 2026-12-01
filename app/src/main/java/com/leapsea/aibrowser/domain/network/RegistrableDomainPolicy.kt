package com.leapsea.aibrowser.domain.network

import java.util.Locale

/**
 * 近似计算主机的“可注册域”（eTLD+1），用于同站判断与广告规则的第三方判定。
 *
 * 项目不打包完整 Public Suffix List（约 200 KB 且需要定期更新），这里只内置常见的多段公共后缀；
 * 未命中的主机按最后两段计算。误差方向是把少数共享托管域视为同站，只影响抓包 Cookie 范围与
 * `$third-party` 规则的精度，不会扩大到跨站发送 Cookie 之外的能力。
 * IP 字面量与单段主机（如 localhost）整体视为自身站点。
 */
object RegistrableDomainPolicy {
    // 只收录国内外常见的二级公共后缀；新增条目必须是注册局公开售卖的后缀。
    private val multiPartSuffixes = setOf(
        "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn", "ac.cn",
        "com.hk", "net.hk", "org.hk", "edu.hk", "gov.hk",
        "com.tw", "net.tw", "org.tw", "edu.tw", "gov.tw",
        "co.uk", "org.uk", "ac.uk", "gov.uk", "me.uk",
        "co.jp", "ne.jp", "or.jp", "ac.jp", "go.jp",
        "co.kr", "or.kr", "ac.kr", "go.kr",
        "com.au", "net.au", "org.au", "edu.au", "gov.au",
        "com.br", "com.mx", "com.ar", "com.tr", "com.sg", "com.my",
        "co.in", "co.id", "co.th", "co.nz", "co.za",
        "github.io", "gitlab.io", "pages.dev", "vercel.app", "netlify.app",
        "herokuapp.com", "appspot.com", "blogspot.com", "cloudfront.net",
    )

    /** 返回小写的可注册域；无法解析的输入原样小写返回，调用方据此比较即可。 */
    fun siteOf(rawHost: String): String {
        val host = rawHost.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (host.isEmpty() || isIpLiteral(host)) return host
        val labels = host.split('.')
        if (labels.size <= 2) return host
        val lastTwo = labels.takeLast(2).joinToString(".")
        // 命中多段后缀时向左再取一段作为注册域，例如 a.b.example.com.cn → example.com.cn。
        return if (lastTwo in multiPartSuffixes) labels.takeLast(3).joinToString(".") else lastTwo
    }

    /** 两个主机的可注册域相同即视为同站；任一为空时按跨站处理，偏向不发送 Cookie。 */
    fun isSameSite(firstHost: String?, secondHost: String?): Boolean {
        if (firstHost.isNullOrBlank() || secondHost.isNullOrBlank()) return false
        return siteOf(firstHost) == siteOf(secondHost)
    }

    private fun isIpLiteral(host: String): Boolean =
        host.startsWith("[") || host.contains(':') || host.all { it.isDigit() || it == '.' }
}
