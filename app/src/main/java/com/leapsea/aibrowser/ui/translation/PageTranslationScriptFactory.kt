package com.leapsea.aibrowser.ui.translation

import com.leapsea.aibrowser.domain.translation.ExtractedPageText
import com.leapsea.aibrowser.domain.translation.PageLanguageProbe
import com.leapsea.aibrowser.domain.translation.PageTextSegment
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * 固定脚本工厂：页面只能接触纯文本和内部状态，不暴露 Java 对象或可执行参数。
 *
 * Kotlin 只把 JSON 序列化后的译文作为数据注入，所有选择器和容量上限均为编译期常量。
 * 页面状态挂在当前 document 的 window 上，导航后天然隔离；restore 会断开旧 Observer。
 * 节点身份由 WeakMap 持有，断开连接的条目会从 Map 清理，避免无限滚动页面持续引用旧 DOM。
 */
object PageTranslationScriptFactory {
    // V2 与旧的一次性脚本隔离，升级中的页面不会误读不兼容的数据结构。
    private const val STATE_KEY = "__aibrowserPageTranslationV2"
    // 三个批次上限共同约束单次 JNI 推理时长和 WebView JSON 传输体积。
    private const val MAX_SEGMENTS = 96
    private const val MAX_TOTAL_CHARS = 16_000
    private const val MAX_SEGMENT_CHARS = 2_000
    // 长时间运行的动态页面仍需硬上限，防止常驻 Tab 无限积累已连接节点引用。
    private const val MAX_TRACKED_ENTRIES = 2_048
    private const val MAX_LANGUAGE_SAMPLE_CHARS = 4_000

    /** 提取网页声明语言和有界可见文本样本；只在用户开启翻译后执行。 */
    fun languageProbe(): String = """
        (() => {
          const declared = (document.documentElement && document.documentElement.lang) || '';
          const root = document.body;
          if (!root) return JSON.stringify({declared, sample: ''});
          const blocked = 'script,style,noscript,textarea,code,pre,svg,canvas,[contenteditable="true"],[aria-hidden="true"]';
          const parts = [];
          let totalChars = 0;
          const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
          while (walker.nextNode() && totalChars < $MAX_LANGUAGE_SAMPLE_CHARS) {
            const node = walker.currentNode;
            const parent = node.parentElement;
            const core = (node.nodeValue || '').trim();
            if (!parent || !core || parent.closest(blocked)) continue;
            const style = getComputedStyle(parent);
            if (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0') continue;
            if (parent.getClientRects().length === 0) continue;
            const remaining = $MAX_LANGUAGE_SAMPLE_CHARS - totalChars;
            const value = core.slice(0, remaining);
            parts.push(value);
            totalChars += value.length + 1;
          }
          return JSON.stringify({declared, sample: parts.join('\n')});
        })()
    """.trimIndent()

    /** 扫描初始或变更节点，并安装只负责标脏的 MutationObserver。 */
    fun extractPending(): String = """
        (() => {
          const root = document.body;
          if (!root) return JSON.stringify({items: [], truncated: false});
          const key = ${JSONObject.quote(STATE_KEY)};
          let state = window[key];
          // URL 改变代表 SPA 路由边界；旧观察器不能继续向新页面状态写 dirty。
          if (!state || state.url !== location.href) {
            if (state && state.observer) state.observer.disconnect();
            // Map 支持按 id 回填，WeakMap 支持按 Text 节点去重，二者职责不能合并。
            state = {
              url: location.href,
              entries: new Map(),
              byNode: new WeakMap(),
              nextId: 0,
              dirty: true,
              applying: false
            };
            // Observer 不执行翻译，只合并为一个 dirty 位，避免 DOM 高频更新放大 JNI 调用。
            state.observer = new MutationObserver(() => {
              if (!state.applying) state.dirty = true;
            });
            state.observer.observe(root, {subtree: true, childList: true, characterData: true});
            window[key] = state;
          }

          // 已离开 document 的节点不再具备恢复资格，扫描前先释放强引用。
          for (const [id, entry] of state.entries) {
            if (!entry.node || !entry.node.isConnected) state.entries.delete(id);
          }
          const items = [];
          let totalChars = 0;
          let truncated = false;
          // 表单、代码、不可见和可编辑内容不属于自动网页正文翻译范围。
          const blocked = 'script,style,noscript,textarea,code,pre,svg,canvas,[contenteditable="true"],[aria-hidden="true"]';
          const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
          while (walker.nextNode()) {
            const node = walker.currentNode;
            const parent = node.parentElement;
            const value = node.nodeValue || '';
            // ASCII 字母或任意非 ASCII 字符都可能属于可翻译语言，不能再只筛英文。
            if (!parent || parent.closest(blocked) ||
                (!/[A-Za-z]/.test(value) && !/[^\x00-\x7F]/.test(value))) continue;
            const core = value.trim();
            if (!core || core.length > $MAX_SEGMENT_CHARS) continue;
            const style = getComputedStyle(parent);
            if (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0') continue;
            if (parent.getClientRects().length === 0) continue;

            let entry = state.byNode.get(node);
            if (entry && !state.entries.has(entry.id)) entry = null;
            // 首次出现的节点记录原文，关闭开关时只恢复这份页面内存快照。
            if (!entry) {
              if (state.entries.size >= $MAX_TRACKED_ENTRIES) {
                truncated = true;
                continue;
              }
              entry = {id: state.nextId++, node, original: value, translated: null, pending: true};
              state.entries.set(entry.id, entry);
              state.byNode.set(node, entry);
            // 值仍等于本应用写入的译文时跳过，防止把译文中的英文品牌名再次翻译。
            } else if (entry.translated !== null && value === entry.translated) {
              continue;
            // 前端框架主动改写旧节点时，以最新值作为新的原文并重新排队。
            } else if (value !== entry.original) {
              entry.original = value;
              entry.translated = null;
              entry.pending = true;
            }
            if (!entry.pending) continue;
            // 超限条目保留 pending，下一次监控轮询会继续处理后续批次。
            if (items.length >= $MAX_SEGMENTS || totalChars + core.length > $MAX_TOTAL_CHARS) {
              truncated = true;
              break;
            }
            items.push({id: entry.id, text: entry.original});
            totalChars += core.length;
          }
          // 只有仍有待处理批次时保持 dirty；普通页面等待下一次真实 Mutation。
          state.dirty = truncated;
          return JSON.stringify({items, truncated});
        })()
    """.trimIndent()

    /** 只应用仍保持提取时原文的节点；框架已更新的节点留给下一轮重新提取。 */
    fun apply(translations: List<PageTextSegment>): String {
        val values = JSONArray().apply {
            translations.forEach { segment ->
                put(JSONObject().put("id", segment.id).put("text", segment.text))
            }
        }
        return """
            (() => {
              const state = window[${JSONObject.quote(STATE_KEY)}];
              if (!state || state.url !== location.href) return JSON.stringify({applied: 0, stale: 0});
              const values = $values;
              let applied = 0;
              let stale = 0;
              // applying 门让 Observer 忽略本应用自己的 characterData 变更。
              state.applying = true;
              for (const value of values) {
                const entry = state.entries.get(value.id);
                if (!entry || !entry.node || !entry.node.isConnected ||
                    entry.node.nodeValue !== entry.original || typeof value.text !== 'string') {
                  // 原文不匹配表示网站抢先更新，下一轮必须重新提取而不是覆盖。
                  stale++;
                  state.dirty = true;
                  continue;
                }
                entry.node.nodeValue = value.text;
                entry.translated = value.text;
                entry.pending = false;
                applied++;
              }
              // Observer 的微任务通知完成后再解除门，下一次网站变更仍会正常标脏。
              Promise.resolve().then(() => { state.applying = false; });
              return JSON.stringify({applied, stale});
            })()
        """.trimIndent()
    }

    /** 未创建状态代表首次处理；已创建状态只在 MutationObserver 标脏时返回 true。 */
    fun hasPendingMutation(): String = """
        (() => {
          const state = window[${JSONObject.quote(STATE_KEY)}];
          // 尚无状态时返回 true，使首次激活能够安装 Observer 并抽取正文。
          return !state || state.url !== location.href || state.dirty === true;
        })()
    """.trimIndent()

    fun restore(): String = """
        (() => {
          const key = ${JSONObject.quote(STATE_KEY)};
          const state = window[key];
          if (!state) return true;
          // 先断开观察器，恢复原文产生的 characterData 事件不应启动新一轮翻译。
          if (state.observer) state.observer.disconnect();
          state.applying = true;
          for (const entry of state.entries.values()) {
            // 网站已改写的节点不回滚，只恢复值仍等于本应用译文的节点。
            if (entry.node && entry.node.isConnected && entry.translated !== null &&
                entry.node.nodeValue === entry.translated) {
              entry.node.nodeValue = entry.original;
            }
          }
          delete window[key];
          return true;
        })()
    """.trimIndent()
}

data class PageTranslationApplyResult(
    /** 成功写入与因页面竞争而跳过的节点分别计数，便于 Coordinator 决定是否展示归因。 */
    val appliedCount: Int,
    val staleCount: Int,
)

object PageTranslationDomResultCodec {
    // WebView 会把脚本返回的 JSON 字符串再编码一层，所有对象结果统一从这里解包。
    fun decodeExtraction(raw: String?): ExtractedPageText? {
        val root = decodeObject(raw) ?: return null
        return runCatching {
            val items = root.getJSONArray("items")
            val segments = buildList(items.length()) {
                for (index in 0 until items.length()) {
                    val item = items.getJSONObject(index)
                    add(PageTextSegment(item.getInt("id"), item.getString("text")))
                }
            }
            ExtractedPageText(segments, root.optBoolean("truncated", false))
        }.getOrNull()
    }

    fun decodeLanguageProbe(raw: String?): PageLanguageProbe? {
        val root = decodeObject(raw) ?: return null
        return runCatching {
            PageLanguageProbe(
                declaredLanguageTag = root.optString("declared").trim().ifBlank { null },
                visibleTextSample = root.getString("sample").take(4_000),
            )
        }.getOrNull()
    }

    fun decodeApplyResult(raw: String?): PageTranslationApplyResult? {
        val root = decodeObject(raw) ?: return null
        return runCatching {
            PageTranslationApplyResult(
                appliedCount = root.getInt("applied"),
                staleCount = root.getInt("stale"),
            )
        }.getOrNull()
    }

    fun decodeBoolean(raw: String?): Boolean = raw == "true"

    // 任意格式异常都折叠为 null，由 Coordinator 转换成有界失败状态而不是崩溃。
    private fun decodeObject(raw: String?): JSONObject? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching {
            when (val outer = JSONTokener(raw).nextValue()) {
                is String -> JSONObject(outer)
                is JSONObject -> outer
                else -> null
            }
        }.getOrNull()
    }
}
