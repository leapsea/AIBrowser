package com.leapsea.aibrowser.data.bookmarks.chrome

import com.leapsea.aibrowser.domain.bookmarks.BookmarkUrlPolicy
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Chrome 使用 Netscape Bookmark HTML 作为交换格式。本文件仅把不可信文本转换为中立 DTO，
 * 不解释其中的脚本、图标或浏览器私有属性，避免导入过程变成 HTML 执行或资源加载入口。
 */
object ChromeBookmarkHtmlCodec {
    // 该上限先于解码生效，避免恶意输入在 UTF-16 String 分配前就占满应用堆。
    const val MAX_INPUT_BYTES = 20 * 1024 * 1024
    // 节点数约束的是源文档工作量，不是最终可写入数据库的有效收藏数量。
    const val MAX_NODES = 50_000
    // 目录深度限制同时约束栈规模和导出时的递归缩进增长。
    const val MAX_FOLDER_DEPTH = 32
    // 使用 code point 而非 Char，避免 emoji 等代理对被错误算成两个用户字符。
    const val MAX_TITLE_CODE_POINTS = 512
    // URL 上限在协议判断前检查，避免超长垃圾值进入 substring/小写化等后续分配。
    const val MAX_URL_LENGTH = 8_192
    // token 限制覆盖标签和可见标题收集，阻断单个未闭合元素造成的线性缓存膨胀。
    const val MAX_TAG_OR_ATTRIBUTE_VALUE_LENGTH = 64 * 1024
    // 未知标签同样需要预算，避免大量极短标签在文件大小范围内放大 tokenizer 的 CPU/GC 工作量。
    const val MAX_TAG_TOKENS = 200_000

    /** 输入整体超限、结构深度超限等不能安全部分导入的情况会返回 Failure，document 固定为空。 */
    fun parseUtf8(bytes: ByteArray): ChromeBookmarkParseResult {
        // 尺寸检查必须先于 BOM/解码，避免超限文件借由前三字节偏移绕过输入预算。
        if (bytes.size > MAX_INPUT_BYTES) return ChromeBookmarkParseResult.Failure(ChromeBookmarkParseError.InputTooLarge)
        val offset = if (bytes.startsWithUtf8Bom()) 3 else 0
        return try {
            /**
             * ByteBuffer 仅调整读窗口而不复制剩余文件。REPORT 拒绝替换字符，
             * 防止畸形字节被静默修复后改变标签、URL 或标题的安全判断。
             */
            val text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
                .toString()
            parseDecodedText(text)
        } catch (_: CharacterCodingException) {
            ChromeBookmarkParseResult.Failure(ChromeBookmarkParseError.MalformedEncoding)
        }
    }

    /** String 入口同样按 UTF-8 字节数判断，调用者不能藉由不同入口绕过文件大小上限。 */
    fun parseText(html: String): ChromeBookmarkParseResult {
        // 字符串入口主要供本地调用和单测使用，仍以导出/文件一致的 UTF-8 字节语义限流。
        if (html.toByteArray(StandardCharsets.UTF_8).size > MAX_INPUT_BYTES) {
            return ChromeBookmarkParseResult.Failure(ChromeBookmarkParseError.InputTooLarge)
        }
        return parseDecodedText(html)
    }

    /**
     * 仅由已完成边界验证的两个公开入口调用。把解析和 UTF-8 长度检查拆开，
     * 可避免 ByteArray 导入在解码后再次把整份文本编码为字节数组。
     */
    private fun parseDecodedText(html: String): ChromeBookmarkParseResult = try {
        Parser(html).parse()
    } catch (error: ParseAbort) {
        ChromeBookmarkParseResult.Failure(error.reason)
    }

    /** 导出文本由调用层以 UTF-8 写入 SAF；这里不持有流，避免错误时关闭调用者资源。 */
    fun export(document: ChromeBookmarkDocument): String = buildString {
        // 固定头部让 Chrome 以书签交换文件而非普通 HTML 页面识别输出内容。
        append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n")
        append("<!-- This is an automatically generated file.\n     It will be read and overwritten.\n     DO NOT EDIT! -->\n")
        append("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n")
        append("<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n")
        document.items.forEach { appendItem(it, "    ") }
        append("</DL><p>\n")
    }

    private fun StringBuilder.appendItem(item: ChromeBookmarkItem, indent: String) {
        // 导出仅遍历 DTO 树，不读取本地图标或任何 URI，从而保持离线且无额外权限。
        when (item) {
            is ChromeBookmarkItem.Folder -> {
                // 每层使用固定四空格仅为可读性；解析器不依赖这些空白，避免格式成为协议约束。
                append(indent).append("<DT><H3 ADD_DATE=\"")
                    .append(item.addedAtEpochMs / 1_000L).append('"')
                if (item.isPersonalToolbarFolder) append(" PERSONAL_TOOLBAR_FOLDER=\"true\"")
                append('>')
                    .append(escapeHtml(item.title)).append("</H3>\n")
                append(indent).append("<DL><p>\n")
                item.children.forEach { appendItem(it, "$indent    ") }
                append(indent).append("</DL><p>\n")
            }
            is ChromeBookmarkItem.Bookmark -> append(indent).append("<DT><A HREF=\"")
                // URL 置于属性时也复用转义，防止引号或尖括号逃逸并改变后续导入结构。
                .append(escapeHtmlAttribute(item.url)).append("\" ADD_DATE=\"")
                .append(item.addedAtEpochMs / 1_000L).append("\">")
                .append(escapeHtml(item.title)).append("</A>\n")
        }
    }

    private fun escapeHtml(value: String): String = value.replace("&", "&amp;")
        // 必须先转义 &，否则后续插入的实体会被再次处理或形成可解释的标记边界。
        .replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        .replace("'", "&#39;")

    private fun escapeHtmlAttribute(value: String): String = escapeHtml(value)

    // BOM 只影响首个解码位置，不计入 HTML token，因此不能改变后续节点或深度统计。
    private fun ByteArray.startsWithUtf8Bom(): Boolean = size >= 3 &&
        // 仅移除精确 UTF-8 BOM；其他前缀交由严格 decoder 拒绝，避免猜测编码。
        this[0] == 0xEF.toByte() && this[1] == 0xBB.toByte() && this[2] == 0xBF.toByte()

    private class Parser(private val source: String) {
        /**
         * 根目录不映射为实际节点，因而现有无目录收藏可以自然落到这里。
         * 栈顶始终是当前将接收 A/H3 的目录，这个不变量让省略 DT/P 的 HTML 仍可解析。
         */
        private val rootItems = mutableListOf<ChromeBookmarkItem>()
        private val folders = ArrayDeque<FolderBuilder>().apply { addLast(FolderBuilder("", rootItems, 0)) }

        /**
         * Chrome 文件可能在不同文件夹中重复同一链接。这里只按完整 URL 保留第一次，
         * 既稳定来源顺序，也把“和既有数据库条目去重”的职责留给上层仓储。
         */
        private val seenUrls = mutableSetOf<String>()
        private var nodes = 0
        private var processedTags = 0
        private var skippedInvalidUrls = 0
        private var skippedDuplicateUrls = 0
        private var capture: Capture? = null

        /**
         * H3 先于其 DL 出现；延迟挂接能兼容 H3 与 DL 间可选的 P/空白，
         * 并允许缺失 DL 的目录在遇到下一项或 EOF 时安全降为一个空目录。
         */
        private var pendingFolder: FolderBuilder? = null

        /**
         * script/style 是原始文本元素，内部的“<A>”不是书签标记。
         * 明确跳过至匹配结束标签，避免把载荷误识别成可导入节点。
         */
        private var ignoredRawTag: String? = null

        fun parse(): ChromeBookmarkParseResult {
            // cursor 只向前移动，每个字符最多参与一次查找，避免回溯式 HTML 解析的指数级路径。
            var cursor = 0
            while (cursor < source.length) {
                val tagStart = source.indexOf('<', cursor)
                if (tagStart < 0) {
                    acceptText(source.substring(cursor))
                    break
                }
                acceptText(source.substring(cursor, tagStart))
                if (source.startsWith("<!--", tagStart)) {
                    // 注释不是业务内容；但未终止注释表明截断，不能让此前缀被当作完整导入。
                    val end = source.indexOf("-->", tagStart + 4)
                    if (end < 0) abort(ChromeBookmarkParseError.MalformedDocument)
                    countTagToken(end + 3 - tagStart)
                    cursor = end + 3
                    continue
                }
                val tagEnd = findTagEnd(tagStart + 1)
                if (tagEnd < 0) abort(ChromeBookmarkParseError.MalformedDocument)
                val raw = source.substring(tagStart + 1, tagEnd)
                countTagToken(raw.length)
                handleTag(parseTag(raw))
                cursor = tagEnd + 1
            }
            // Chrome 可省略 DT/P，但不会省略实际书签标签、原始文本结束标签或目录闭合。
            if (capture != null || ignoredRawTag != null || folders.size > 1) abort(ChromeBookmarkParseError.MalformedDocument)
            flushPendingFolder()
            return ChromeBookmarkParseResult.Success(
                ChromeBookmarkDocument(rootItems.toList()),
                ChromeImportStats(nodes, skippedInvalidUrls, skippedDuplicateUrls),
            )
        }

        private fun findTagEnd(start: Int): Int {
            // 属性中的 > 不能提前终止标签；仅在未引用状态识别真正的结束尖括号。
            var quote: Char? = null
            var index = start
            while (index < source.length) {
                val char = source[index]
                if (quote != null) {
                    // 反斜杠不是 HTML 属性引号转义规则，只有同类引号才能结束该属性值。
                    if (char == quote) quote = null
                } else when (char) {
                    '\'', '\"' -> quote = char
                    '>' -> return index
                }
                index++
            }
            return -1
        }

        private fun handleTag(tag: Tag) {
            val ignored = ignoredRawTag
            if (ignored != null) {
                // 原始文本状态只认可同名结束标签；内部的任意 HTML 片段都不再进入状态机。
                if (tag.closing && tag.name == ignored) ignoredRawTag = null
                return
            }
            if (!tag.closing && (tag.name == "script" || tag.name == "style")) {
                capture = null
                ignoredRawTag = tag.name
                return
            }
            if (!tag.closing && tag.name == "h3") {
                flushPendingFolder()
                // 配额按来源节点计，不依赖标题是否合法；否则攻击者可用大量无效目录耗尽解析资源。
                addNode()
                capture = Capture.FolderTitle(
                    text = StringBuilder(),
                    addedAtEpochMs = tag.attribute("add_date").toEpochMillis(),
                    isPersonalToolbarFolder = tag.attribute("personal_toolbar_folder").equals("true", ignoreCase = true),
                )
            } else if (!tag.closing && tag.name == "a") {
                flushPendingFolder()
                // URL 过滤和去重发生在此后，仍必须让每个输入 A 消耗一个节点预算。
                addNode()
                capture = Capture.BookmarkTitle(StringBuilder(), tag.attribute("href"), tag.attribute("add_date").toEpochMillis())
            } else if (tag.closing && tag.name == "h3") {
                finishFolderCapture()
            } else if (tag.closing && tag.name == "a") {
                finishBookmarkCapture()
            } else if (!tag.closing && tag.name == "dl") {
                val folder = pendingFolder
                if (folder != null) {
                    if (folder.depth > MAX_FOLDER_DEPTH) abort(ChromeBookmarkParseError.DepthTooLarge)
                    folder.parentItems += ChromeBookmarkItem.Folder(
                        folder.title,
                        folder.items,
                        folder.addedAtEpochMs,
                        folder.isPersonalToolbarFolder,
                    )
                    folders.addLast(folder)
                    pendingFolder = null
                }
            } else if (tag.closing && tag.name == "dl" && folders.size > 1) {
                // 根目录是虚拟锚点，额外的根级 </DL> 不能把栈弹空或影响后续根收藏。
                folders.removeLast()
            } else if (tag.closing && tag.name == "dl") {
                flushPendingFolder()
            }
        }

        private fun acceptText(text: String) {
            // 只收集当前 H3/A 的可见文本；TITLE、H1、P 和任意页面正文均不是业务数据。
            val active = capture ?: return
            active.text.append(decodeEntities(text))
            // 在每段追加后检查，避免大量分段文本绕过单个元素的内存上限。
            if (active.text.length > MAX_TAG_OR_ATTRIBUTE_VALUE_LENGTH) abort(ChromeBookmarkParseError.TokenTooLarge)
        }

        private fun finishFolderCapture() {
            val folder = capture as? Capture.FolderTitle ?: return
            capture = null
            val title = normalizeTitle(folder.text.toString())
            // 父目录在 H3 完成时冻结，避免紧随其后的嵌套 DL 改变该目录应挂载的位置。
            val builder = FolderBuilder(
                title,
                mutableListOf(),
                folders.last().depth + 1,
                folder.addedAtEpochMs,
                folders.last().items,
                folder.isPersonalToolbarFolder,
            )
            if (builder.depth > MAX_FOLDER_DEPTH) abort(ChromeBookmarkParseError.DepthTooLarge)
            pendingFolder = builder
        }

        private fun finishBookmarkCapture() {
            val bookmark = capture as? Capture.BookmarkTitle ?: return
            capture = null
            val rawUrl = bookmark.href?.trim().orEmpty()
            if (rawUrl.length > MAX_URL_LENGTH) abort(ChromeBookmarkParseError.UrlTooLong)
            // 与 Repository 使用同一规范化结果，避免导入通过但落库被拒绝或首页得到不同 URL 语义。
            val url = BookmarkUrlPolicy.normalize(rawUrl)
            if (url == null) {
                // 非法条目只计警告；资源边界已在 A 起始标签处强制，因此不影响防滥用保证。
                skippedInvalidUrls++
                return
            }
            if (!seenUrls.add(url)) {
                // 保留源文件第一次出现的位置，避免排序不稳定和同文档重复写入。
                skippedDuplicateUrls++
                return
            }
            folders.last().items += ChromeBookmarkItem.Bookmark(normalizeTitle(bookmark.text.toString()), url, bookmark.addedAtEpochMs)
        }

        /**
         * 节点预算代表 tokenizer 已接受的 H3/A 个数，而不是最终写入的收藏数。
         * 这一提前计数使重复链接、非法 scheme 和随后被舍弃的节点也不能规避 CPU/内存上限。
         */
        private fun addNode() {
            nodes++
            if (nodes > MAX_NODES) abort(ChromeBookmarkParseError.NodeLimitExceeded)
        }

        /**
         * H3/A 节点限制不能覆盖 META、P 或攻击者自造的未知标签，
         * 所有完成读取的标签均在进入状态机前消耗独立 token 预算。
         */
        private fun countTagToken(length: Int) {
            if (length > MAX_TAG_OR_ATTRIBUTE_VALUE_LENGTH) abort(ChromeBookmarkParseError.TokenTooLarge)
            processedTags++
            if (processedTags > MAX_TAG_TOKENS) abort(ChromeBookmarkParseError.TokenLimitExceeded)
        }

        // 有些导出器会省略空目录的 DL；下一项到来前固定把它作为叶子目录写回原父目录。
        private fun flushPendingFolder() {
            val folder = pendingFolder ?: return
            // 该路径只处理未跟随 DL 的空目录，不会把已压栈的目录重复追加到父级。
            folder.parentItems += ChromeBookmarkItem.Folder(
                folder.title,
                folder.items,
                folder.addedAtEpochMs,
                folder.isPersonalToolbarFolder,
            )
            pendingFolder = null
        }

        private fun normalizeTitle(value: String): String {
            // 交换文件常用缩进和换行排版；收敛为一个空格可避免把排版噪声展示给用户。
            val normalized = value.replace(Regex("\\s+"), " ").trim()
            if (normalized.codePointCount(0, normalized.length) > MAX_TITLE_CODE_POINTS) abort(ChromeBookmarkParseError.TitleTooLong)
            // 空标题保持为空交给业务层的显示策略处理，codec 不擅自伪造文件中的用户数据。
            return normalized
        }

        private fun parseTag(raw: String): Tag {
            // 只取构建层级所需的松散 HTML 语法，不尝试构造 DOM 或修复任意网页。
            var index = 0
            while (index < raw.length && raw[index].isWhitespace()) index++
            val closing = index < raw.length && raw[index] == '/'
            if (closing) index++
            while (index < raw.length && raw[index].isWhitespace()) index++
            val nameStart = index
            while (index < raw.length && (raw[index].isLetterOrDigit() || raw[index] == '-' || raw[index] == ':')) index++
            val name = raw.substring(nameStart, index).lowercase(Locale.ROOT)
            val attributes = mutableMapOf<String, String>()
            // 属性 map 仅保存当前标签；处理结束即释放，避免把整份 HTML 的属性保留在内存中。
            while (index < raw.length) {
                while (index < raw.length && (raw[index].isWhitespace() || raw[index] == '/')) index++
                if (index >= raw.length) break
                val keyStart = index
                while (index < raw.length && !raw[index].isWhitespace() && raw[index] != '=' && raw[index] != '/') index++
                val key = raw.substring(keyStart, index).lowercase(Locale.ROOT)
                while (index < raw.length && raw[index].isWhitespace()) index++
                var value = ""
                if (index < raw.length && raw[index] == '=') {
                    index++
                    while (index < raw.length && raw[index].isWhitespace()) index++
                    val quote = raw.getOrNull(index)
                    if (quote == '\'' || quote == '\"') {
                        index++
                        val valueStart = index
                        while (index < raw.length && raw[index] != quote) index++
                        value = raw.substring(valueStart, index)
                        if (index < raw.length) index++
                    } else {
                        val valueStart = index
                        // URL 的 // 与路径 / 在无引号 HREF 中合法；只以空白结束值。
                        while (index < raw.length && !raw[index].isWhitespace()) index++
                        value = raw.substring(valueStart, index)
                    }
                    if (value.length > MAX_TAG_OR_ATTRIBUTE_VALUE_LENGTH) abort(ChromeBookmarkParseError.TokenTooLarge)
                    // 属性值在实体解码前受限，避免短编码序列在后续展开为过长对象。
                }
                if (key.isNotEmpty()) attributes[key] = decodeEntities(value)
                // 同名属性以后者为准，和多数 HTML 解析器的宽容读取保持一致且不扩展节点数量。
            }
            return Tag(name, closing, attributes)
        }

        /**
         * Netscape 属性以 Unix 秒表示。负数、缺失和溢出/非数字都回落为 0，
         * 因为时间元数据不能阻断正文收藏导入，也不应静默变成一个未来时间。
         */
        private fun String?.toEpochMillis(): Long {
            val seconds = this?.toLongOrNull()?.coerceAtLeast(0) ?: return 0L
            // Chrome 使用秒而领域模型使用毫秒；乘法前检查避免超大属性回绕成错误的过去时间。
            return if (seconds <= Long.MAX_VALUE / 1_000L) seconds * 1_000L else 0L
        }

        private fun abort(reason: ChromeBookmarkParseError): Nothing = throw ParseAbort(reason)
    }

    /**
     * 临时构建器只在解析期存在，避免 DTO 暴露可变 children。
     * parentItems 记录 H3 出现时的父级，防止随后关闭/打开 DL 后目录挂到错误层级。
     */
    private data class FolderBuilder(
        val title: String,
        val items: MutableList<ChromeBookmarkItem>,
        val depth: Int,
        val addedAtEpochMs: Long = 0L,
        val parentItems: MutableList<ChromeBookmarkItem> = items,
        val isPersonalToolbarFolder: Boolean = false,
    )

    /** H3 与 A 共享文本收集机制，而完成时各自遵守目录或 URL 的不同规则。 */
    private sealed class Capture(open val text: StringBuilder) {
        data class FolderTitle(
            override val text: StringBuilder,
            val addedAtEpochMs: Long,
            val isPersonalToolbarFolder: Boolean,
        ) : Capture(text)
        data class BookmarkTitle(override val text: StringBuilder, val href: String?, val addedAtEpochMs: Long) : Capture(text)
    }

    /** 标签 DTO 刻意不保存原始 HTML，以限制大型不可信字符串在解析状态中的保留时间。 */
    private data class Tag(val name: String, val closing: Boolean, val attributes: Map<String, String>) {
        fun attribute(name: String): String? = attributes[name]
    }

    private class ParseAbort(val reason: ChromeBookmarkParseError) : RuntimeException()

    /**
     * 仅支持书签导出常见实体和数值实体；未知实体原样保留，避免擅自改变用户标题。
     * 非法 Unicode code point 归为空，防止代理项或越界值进入后续数据库/UI 层。
     */
    private fun decodeEntities(value: String): String = ENTITY.replace(value) { match ->
        val token = match.groupValues[1]
        when {
            token.startsWith("#x", true) -> token.substring(2).toIntOrNull(16)?.toCodePointString().orEmpty()
            token.startsWith("#") -> token.substring(1).toIntOrNull()?.toCodePointString().orEmpty()
            else -> NAMED_ENTITIES[token.lowercase(Locale.ROOT)] ?: match.value
        }
    }

    private fun Int.toCodePointString(): String = if (this in 0..0x10FFFF && !(this in 0xD800..0xDFFF)) {
        // Character.toChars 只在已排除 surrogate 范围后调用，避免生成不可独立显示的 UTF-16 单元。
        String(Character.toChars(this))
    } else ""

    private val ENTITY = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[A-Za-z]+);")
    // 不匹配分号结尾的伪实体，避免普通 URL 查询参数在标题中被过度解码。
    private val NAMED_ENTITIES = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ")
}

/**
 * 编解码器与应用领域模型之间的边界对象。
 * 它没有数据库 ID、图标路径或 Android 类型，因此可在本地 JVM 单测和 SAF 用例之间复用。
 */
data class ChromeBookmarkDocument(val items: List<ChromeBookmarkItem>) {
    /**
     * Netscape HTML 中的个人工具栏是浏览器虚拟根，不是用户在应用内创建的目录。
     * 只展开文档根层的标记节点，嵌套目录的名称和层级均保持不变。
     */
    fun importRootItems(): List<ChromeBookmarkItem> = items.flatMap { item ->
        if (item is ChromeBookmarkItem.Folder && item.isPersonalToolbarFolder) item.children else listOf(item)
    }
}

/**
 * 目录和收藏共用同一个有序集合，以完整保留 Chrome 文件中“目录与链接交错”的可见顺序。
 * 业务层负责把此临时树转换为应用自己的目录/收藏持久化模型。
 */
sealed class ChromeBookmarkItem {
    /** children 不可变，调用者不能在解析成功后篡改导入快照。 */
    data class Folder(
        val title: String,
        val children: List<ChromeBookmarkItem>,
        val addedAtEpochMs: Long,
        val isPersonalToolbarFolder: Boolean = false,
    ) : ChromeBookmarkItem()
    /** URL 已经过协议和长度校验，但是否与本地已有收藏冲突仍由仓储事务决定。 */
    data class Bookmark(val title: String, val url: String, val addedAtEpochMs: Long) : ChromeBookmarkItem()
}

/**
 * 成功结果的可观测摘要。跳过数只表示格式内单项问题，
 * 不与整体 Failure 混淆，调用层可据此给用户准确反馈。
 */
data class ChromeImportStats(val parsedNodes: Int, val skippedInvalidUrls: Int, val skippedDuplicateUrls: Int)

/**
 * 解析失败不提供部分 document，调用层必须把 Failure 当作“本次文件未导入”。
 * 这样节点/深度等资源限制不会造成用户难以察觉的半截目录树。
 */
sealed class ChromeBookmarkParseResult {
    data class Success(val document: ChromeBookmarkDocument, val stats: ChromeImportStats) : ChromeBookmarkParseResult()
    data class Failure(val error: ChromeBookmarkParseError) : ChromeBookmarkParseResult()
}

/** 每个错误都对应不可安全降级的输入边界，方便 UI 给出不暴露文件内容的通用提示。 */
enum class ChromeBookmarkParseError {
    /** 字节不是严格 UTF-8，不能以替换字符继续解释不可信的书签内容。 */
    MalformedEncoding,
    /** 截断注释、标签、引号属性或未闭合的收藏/目录结构，整批不写入。 */
    MalformedDocument,
    InputTooLarge,
    NodeLimitExceeded,
    DepthTooLarge,
    TitleTooLong,
    UrlTooLong,
    TokenTooLarge,
    /** 未知或无效的短标签总数超过上限，避免大小受限文件仍消耗无界解析时间。 */
    TokenLimitExceeded,
}
