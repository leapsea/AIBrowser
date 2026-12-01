package com.leapsea.aibrowser.domain.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class SearchRedirectUnwrapPolicyTest {
    @Test
    fun `unwraps google url redirect on any country domain`() {
        assertEquals(
            "https://example.com/a?b=1&c=2",
            SearchRedirectUnwrapPolicy.unwrap(
                "https://www.google.com.hk/url?sa=t&q=https%3A%2F%2Fexample.com%2Fa%3Fb%3D1%26c%3D2&ved=x",
            ),
        )
        assertEquals(
            "https://example.org/",
            SearchRedirectUnwrapPolicy.unwrap("https://google.co.jp/url?url=https://example.org/&usg=1"),
        )
    }

    @Test
    fun `unwraps bing click tracking redirect`() {
        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("https://example.com/文章?id=7".toByteArray())
        assertEquals(
            "https://example.com/文章?id=7",
            SearchRedirectUnwrapPolicy.unwrap("https://www.bing.com/ck/a?!&&p=abc&u=a1$encoded&ntb=1"),
        )
        assertEquals(
            "https://example.com/文章?id=7",
            SearchRedirectUnwrapPolicy.unwrap("https://cn.bing.com/ck/a?u=a1$encoded"),
        )
    }

    @Test
    fun `unwraps duckduckgo redirect`() {
        assertEquals(
            "https://example.com/",
            SearchRedirectUnwrapPolicy.unwrap("https://duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2F&rut=1"),
        )
    }

    @Test
    fun `ignores encrypted or unknown redirects`() {
        assertNull(SearchRedirectUnwrapPolicy.unwrap("https://www.baidu.com/link?url=AbCdEf&wd=&eqid=1"))
        assertNull(SearchRedirectUnwrapPolicy.unwrap("https://www.google.com/search?q=https://example.com"))
        assertNull(SearchRedirectUnwrapPolicy.unwrap("https://www.bing.com/ck/a?u=b2abc"))
        assertNull(SearchRedirectUnwrapPolicy.unwrap("https://example.com/url?q=https://evil.test"))
        assertNull(SearchRedirectUnwrapPolicy.unwrap("https://google.evil.test/url?q=https://example.com"))
    }

    @Test
    fun `rejects non http targets`() {
        assertNull(SearchRedirectUnwrapPolicy.unwrap("https://www.google.com/url?q=javascript%3Aalert(1)"))
        assertNull(SearchRedirectUnwrapPolicy.unwrap("https://www.google.com/url?q=intent%3A%2F%2Fx"))
        assertNull(SearchRedirectUnwrapPolicy.unwrap("https://www.google.com/url?q=%2Fsearch%3Fq%3Dx"))
    }
}
