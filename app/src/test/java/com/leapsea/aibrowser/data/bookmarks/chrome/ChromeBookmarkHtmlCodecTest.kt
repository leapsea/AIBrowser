package com.leapsea.aibrowser.data.bookmarks.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class ChromeBookmarkHtmlCodecTest {
    // Chrome 的标准 H3/DL/A 嵌套是互操作性基线，子项顺序必须保持而不是按标题重新排序。
    @Test
    fun `parses nested Chrome document in source order`() {
        val result = parse(
            """
            <TITLE>ignored</TITLE><DL><p>
            <DT><H3 ADD_DATE='12'>工作 &amp; 学习</H3><DL><p>
            <DT><A HREF=https://example.com/a ADD_DATE=13>第一项</A>
            <DT><H3>子目录</H3><DL><p><DT><A HREF="https://example.com/b">第二项</A></DL><p>
            </DL><p></DL><p>
            """.trimIndent(),
        )

        val root = result.document.items.single() as ChromeBookmarkItem.Folder
        // ADD_DATE 的秒到毫秒转换是用例层持久化排序所依赖的时间语义。
        assertEquals("工作 & 学习", root.title)
        assertEquals(12_000L, root.addedAtEpochMs)
        assertEquals(listOf("第一项", "子目录"), root.children.map { titleOf(it) })
        val nested = root.children[1] as ChromeBookmarkItem.Folder
        // 子目录不能被提升到根层，否则导入多层目录会破坏用户整理结构。
        assertEquals("https://example.com/b", (nested.children.single() as ChromeBookmarkItem.Bookmark).url)
    }

    @Test
    fun `import roots unwrap only the marked browser bookmark bar`() {
        val result = parse(
            """
            <DL><p>
            <DT><H3 PERSONAL_TOOLBAR_FOLDER='TRUE'>书签栏</H3><DL><p>
            <DT><A HREF='https://toolbar.test'>工具栏收藏</A>
            <DT><H3>书签栏</H3><DL><p><DT><A HREF='https://nested.test'>嵌套收藏</A></DL><p>
            </DL><p>
            <DT><H3>其他书签</H3><DL><p><DT><A HREF='https://other.test'>其他收藏</A></DL><p>
            </DL><p>
            """.trimIndent(),
        )

        val toolbar = result.document.items.first() as ChromeBookmarkItem.Folder
        assertTrue(toolbar.isPersonalToolbarFolder)
        val importRoots = result.document.importRootItems()
        // 标记的浏览器虚拟根被展开，其他根目录仍按原始顺序保留。
        assertEquals(listOf("工具栏收藏", "书签栏", "其他书签"), importRoots.map(::titleOf))
        assertTrue(importRoots[1] is ChromeBookmarkItem.Folder)

        // 结构标记必须可往返，否则中转文件后又会恢复多余层级。
        val exported = ChromeBookmarkHtmlCodec.export(result.document)
        assertTrue(exported.contains("PERSONAL_TOOLBAR_FOLDER=\"true\""))
        assertEquals(result.document, parse(exported).document)
    }

    // 解析器不依赖 HTML 严格大小写，且实体和非 BMP 字符必须在 UTF-8 导入时保持可见文本。
    @Test
    fun `accepts case insensitive tags entities and emoji`() {
        val bookmark = parse("<dl><dt><a href='HTTPS://example.com/?q=1&amp;x=2'>中文 😀 &lt;ok&gt;</a></dl>")
            .document.items.single() as ChromeBookmarkItem.Bookmark

        // 标题与 URL 中的实体采用不同展示位置，但都必须解码为同一文本语义。
        assertEquals("中文 😀 <ok>", bookmark.title)
        assertEquals("HTTPS://example.com/?q=1&x=2", bookmark.url)
    }

    // 单条不安全协议和文档内重复 URL 只跳过自己，避免一个旧书签阻断其余有效收藏。
    @Test
    fun `skips unsafe protocols and keeps first duplicate`() {
        val result = parse(
            "<DL><DT><A HREF='javascript:alert(1)'>bad</A><DT><A HREF='https://a.test'>first</A>" +
                "<DT><A HREF='https://a.test'>second</A><DT><A HREF='file:///secret'>file</A></DL>",
        )

        assertEquals(listOf("first"), result.document.items.map { titleOf(it) })
        // URL 过滤与重复去重分开计数，设置页才能解释导入结果。
        assertEquals(2, result.stats.skippedInvalidUrls)
        assertEquals(1, result.stats.skippedDuplicateUrls)
    }

    // script/style 中看似书签的文本绝不进入解释流程，导入过程也没有执行代码的机会。
    @Test
    fun `ignores raw script and style content`() {
        val result = parse("<DL><SCRIPT><A HREF='https://bad.test'>bad</A></SCRIPT><STYLE><A HREF='https://bad2.test'>bad</A></STYLE><A HREF='https://ok.test'>ok</A></DL>")

        // 唯一有效 A 放在原始文本元素之后，验证跳过状态已在结束标签处正确恢复。
        assertEquals(listOf("ok"), result.document.items.map { titleOf(it) })
    }

    // 导出必须携带 Chrome 可识别的骨架并严格转义；重新导入应保留树、文本、URL 和顺序。
    @Test
    fun `exports Chrome compatible escaped HTML and round trips`() {
        val document = ChromeBookmarkDocument(
            listOf(
                // Chrome 的 ADD_DATE 只有秒精度；夹具使用整秒值以验证可逆的交换部分。
                ChromeBookmarkItem.Folder("A & <B>", listOf(ChromeBookmarkItem.Bookmark("x \" y", "https://e.test/?a=1&b=2", 2_000)), 1_000),
            ),
        )

        val html = ChromeBookmarkHtmlCodec.export(document)
        assertTrue(html.contains("<!DOCTYPE NETSCAPE-Bookmark-file-1>"))
        assertTrue(html.contains("A &amp; &lt;B&gt;"))
        assertTrue(html.contains("https://e.test/?a=1&amp;b=2"))
        // DTO 的 data-class 相等同时断言层级、时间和兄弟顺序未在 round-trip 中变化。
        assertEquals(document, parse(html).document)
    }

    // 文件、节点、目录深度和单个 token 一旦超界都必须整批失败，不产生可被误认为完整的部分结果。
    @Test
    fun `rejects bounded parsing limits atomically`() {
        assertFailure("<A HREF='https://a.test'>${"x".repeat(ChromeBookmarkHtmlCodec.MAX_TAG_OR_ATTRIBUTE_VALUE_LENGTH + 1)}</A>", ChromeBookmarkParseError.TokenTooLarge)
        assertFailure("<A HREF='https://a.test'>${"x".repeat(ChromeBookmarkHtmlCodec.MAX_TITLE_CODE_POINTS + 1)}</A>", ChromeBookmarkParseError.TitleTooLong)
        assertFailure("<A HREF='https://a.test/${"x".repeat(ChromeBookmarkHtmlCodec.MAX_URL_LENGTH)}'>x</A>", ChromeBookmarkParseError.UrlTooLong)

        val tooManyNodes = buildString {
            // 只突破一个节点，确保失败原因是节点上限而不是文件尺寸。
            append("<DL>")
            repeat(ChromeBookmarkHtmlCodec.MAX_NODES + 1) { append("<A HREF='https://$it.test'>x</A>") }
            append("</DL>")
        }
        assertFailure(tooManyNodes, ChromeBookmarkParseError.NodeLimitExceeded)

        val tooDeep = buildString {
            // 每层都提供 DL，排除“缺失闭合标签”的容错路径对深度判定的干扰。
            repeat(ChromeBookmarkHtmlCodec.MAX_FOLDER_DEPTH + 1) { append("<H3>x</H3><DL>") }
            repeat(ChromeBookmarkHtmlCodec.MAX_FOLDER_DEPTH + 1) { append("</DL>") }
        }
        assertFailure(tooDeep, ChromeBookmarkParseError.DepthTooLarge)
        // ByteArray 入口直接覆盖文件大小检查，避免依赖字符串内存表达的偶然差异。
        assertFailure(ByteArray(ChromeBookmarkHtmlCodec.MAX_INPUT_BYTES + 1), ChromeBookmarkParseError.InputTooLarge)
    }

    // BOM 是 Chrome 在部分平台导出时常见的 UTF-8 前缀，不能让首个标签名称被污染。
    @Test
    fun `accepts UTF8 BOM`() {
        val bytes = "\uFEFF<DL><A HREF='https://bom.test'>bom</A></DL>".toByteArray(StandardCharsets.UTF_8)
        // ByteArray 包含真实 BOM 字节，覆盖磁盘文件而非字符串 API 的入口。
        val result = ChromeBookmarkHtmlCodec.parseUtf8(bytes) as ChromeBookmarkParseResult.Success
        assertEquals("bom", titleOf(result.document.items.single()))
    }

    // 严格解码不能把损坏字节替换成 U+FFFD 后继续导入，否则同一文件在不同实现中可能得到不同树。
    @Test
    fun `rejects malformed UTF8 without interpreting a prefix`() {
        val malformed = byteArrayOf('<'.code.toByte(), 0xC3.toByte(), 0x28, '>'.code.toByte())

        assertFailure(malformed, ChromeBookmarkParseError.MalformedEncoding)
    }

    // 接近文件上限时仍只应因业务内容产生同样树，ByteArray 入口不能因内部大小检查改变解析语义。
    @Test
    fun `parses valid near limit UTF8 input`() {
        val suffix = "<DL><A HREF='https://near-limit.test'>near limit</A></DL>".toByteArray(StandardCharsets.UTF_8)
        val bytes = ByteArray(ChromeBookmarkHtmlCodec.MAX_INPUT_BYTES) { ' '.code.toByte() }
        // 原地写入尾部避免测试额外构造第二份接近 20 MiB 的字符串或数组。
        suffix.copyInto(bytes, destinationOffset = bytes.size - suffix.size)

        val result = ChromeBookmarkHtmlCodec.parseUtf8(bytes) as ChromeBookmarkParseResult.Success
        assertEquals("near limit", titleOf(result.document.items.single()))
    }

    // 截断结构不能以“已识别前缀”为成功结果，否则调用层会把用户误以为完整的树写入数据库。
    @Test
    fun `rejects unterminated comments tags and quoted attributes`() {
        assertFailure("<DL><!-- incomplete", ChromeBookmarkParseError.MalformedDocument)
        assertFailure("<DL><A HREF='https://truncated.test'", ChromeBookmarkParseError.MalformedDocument)
        assertFailure("<DL><A HREF='https://quoted.test>title</A></DL>", ChromeBookmarkParseError.MalformedDocument)
    }

    // 重复和非法 URL 仍是 tokenizer 已接受的 A 节点，不能因最终跳过而逃离全局资源预算。
    @Test
    fun `rejects duplicate and invalid bookmark floods at node limit`() {
        assertBookmarkFloodFails("https://duplicate-flood.test")
        assertBookmarkFloodFails("javascript:ignored()")
    }

    // 未知短标签不形成节点，但仍会被 tokenizer 扫描，必须受独立预算约束。
    @Test
    fun `rejects unknown tag flood at token limit`() {
        val html = buildString {
            repeat(ChromeBookmarkHtmlCodec.MAX_TAG_TOKENS + 1) { append("<x>") }
        }

        assertFailure(html, ChromeBookmarkParseError.TokenLimitExceeded)
    }

    // Netscape 时间是秒而内部时间是毫秒，边界值允许精确转换，下一秒则不能回绕。
    @Test
    fun `converts ADD_DATE without overflowing milliseconds`() {
        val maxSeconds = Long.MAX_VALUE / 1_000L
        val result = parse(
            "<DL><A HREF='https://time.test' ADD_DATE='$maxSeconds'>max</A>" +
                "<A HREF='https://overflow-time.test' ADD_DATE='${maxSeconds + 1}'>overflow</A></DL>",
        )

        val bookmarks = result.document.items.map { it as ChromeBookmarkItem.Bookmark }
        assertEquals(Long.MAX_VALUE / 1_000L * 1_000L, bookmarks[0].addedAtEpochMs)
        assertEquals(0L, bookmarks[1].addedAtEpochMs)
    }

    // Codec 与 Repository 必须共享 URL 存储规则，避免首页和导入入口对同一文本给出不同可导航语义。
    @Test
    fun `skips URLs rejected by shared storage policy`() {
        val result = parse(
            "<DL>" +
                "<A HREF='https://'>no host</A>" +
                "<A HREF='https://%ZZ.example'>malformed</A>" +
                "<A HREF='https://control.example/line\u0001break'>control</A>" +
                "<A HREF='https://user:secret@example.test'>userinfo</A>" +
                "<A HREF='https://valid.example'>valid</A>" +
                "</DL>",
        )

        assertEquals(listOf("valid"), result.document.items.map { titleOf(it) })
        assertEquals(4, result.stats.skippedInvalidUrls)
    }

    private fun parse(html: String): ChromeBookmarkParseResult.Success =
        // 成功夹具若意外转为 Failure，应直接失败而非在后续断言中产生难定位的空值。
        ChromeBookmarkHtmlCodec.parseText(html) as ChromeBookmarkParseResult.Success

    private fun assertFailure(html: String, expected: ChromeBookmarkParseError) {
        // Failure 不携带部分树；这里通过错误枚举验证调用层可据此保持数据库不变。
        assertEquals(expected, (ChromeBookmarkHtmlCodec.parseText(html) as ChromeBookmarkParseResult.Failure).error)
    }

    private fun assertFailure(bytes: ByteArray, expected: ChromeBookmarkParseError) {
        assertEquals(expected, (ChromeBookmarkHtmlCodec.parseUtf8(bytes) as ChromeBookmarkParseResult.Failure).error)
    }

    private fun assertBookmarkFloodFails(href: String) {
        val html = buildString {
            append("<DL>")
            // 只比配额多一个来源节点，确保故障由节点预算触发，而非文件大小、URL 长度或树深度。
            repeat(ChromeBookmarkHtmlCodec.MAX_NODES + 1) { append("<A HREF='$href'>entry</A>") }
            append("</DL>")
        }
        assertFailure(html, ChromeBookmarkParseError.NodeLimitExceeded)
    }

    private fun titleOf(item: ChromeBookmarkItem): String = when (item) {
        // 两种节点标题都用同一投影，测试只比较可见顺序而不屏蔽节点类型断言。
        is ChromeBookmarkItem.Bookmark -> item.title
        is ChromeBookmarkItem.Folder -> item.title
    }
}
