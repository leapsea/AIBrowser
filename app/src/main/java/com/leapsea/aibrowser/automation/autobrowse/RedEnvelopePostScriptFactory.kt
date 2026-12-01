package com.leapsea.aibrowser.automation.autobrowse

import org.json.JSONArray
import org.json.JSONObject

/** 当前页面内同源回复请求的最小结果；响应正文、Cookie 和 CSRF 不跨 WebView 边界。 */
internal sealed interface RedEnvelopePostPollResult {
    /** 页面 Promise 尚未结束，Android 仅安排下一次低频轮询。 */
    data object Pending : RedEnvelopePostPollResult

    /** 完成态只保留诊断所需元数据，不携带服务端正文。 */
    data class Completed(
        val success: Boolean,
        val httpStatus: Int,
        val code: String,
    ) : RedEnvelopePostPollResult
}

/**
 * 生成在当前 WebView 页面上下文中执行的 Discourse 回复脚本。
 *
 * 请求固定为同源 `/posts`，沿用页面 Cookie，并从页面 meta 或 `/session/csrf` 获取 CSRF。
 * Android 只轮询脱敏结果，不接收 token、服务端错误正文或创建出的帖子内容。
 */
internal object RedEnvelopePostScriptFactory {
    /**
     * 创建一次页面内请求。
     *
     * 所有动态文本先经 JSONObject.quote 编码，不能突破 JavaScript 字符串边界。
     * topicId 把请求锁定到检查红包时的主题；同帖楼层变化允许，SPA 切到其他主题则拒绝发送。
     */
    fun start(
        requestToken: String,
        endpoint: String,
        topicId: String,
        comment: String,
        timeoutMs: Long,
    ): String {
        // token 只用于关联邮箱，不包含 tabId、Cookie 或用户身份。
        val tokenJson = JSONObject.quote(requestToken)
        val endpointJson = JSONObject.quote(endpoint)
        val topicIdJson = JSONObject.quote(topicId)
        val commentJson = JSONObject.quote(comment)
        return """
            (function() {
              const storeName = '__aibrowserRedEnvelopePostRequests';
              const store = window[storeName] || (window[storeName] = Object.create(null));
              const token = $tokenJson;
              if (store[token]) return false;
              const entry = { pending: true, controller: null };
              store[token] = entry;
              (async function() {
                const controller = new AbortController();
                entry.controller = controller;
                const timeout = window.setTimeout(() => controller.abort(), $timeoutMs);
                const stillCurrent = () => {
                  const parts = location.pathname.split('/').filter(Boolean);
                  if (parts[0] !== 't') return false;
                  const idIndex = parts[1] === 'topic' ? 2 : 1;
                  if (parts[idIndex] !== $topicIdJson) return false;
                  return parts.length === idIndex + 1 ||
                    (parts.length === idIndex + 2 && /^\d+$/.test(parts[idIndex + 1]));
                };
                const publish = (value) => {
                  if (store[token] === entry) Object.assign(entry, value, { pending: false, controller: null });
                };
                const readCsrf = async (forceRefresh) => {
                  if (!forceRefresh) {
                    const meta = document.querySelector('meta[name="csrf-token"]');
                    const value = meta && (meta.getAttribute('content') || '').trim();
                    if (value) return value;
                  }
                  const response = await fetch('/session/csrf', {
                    method: 'GET',
                    credentials: 'same-origin',
                    headers: { 'Accept': 'application/json', 'X-Requested-With': 'XMLHttpRequest' },
                    signal: controller.signal
                  });
                  if (!response.ok) throw { code: 'CSRF_HTTP', status: response.status };
                  const payload = await response.json();
                  if (!payload || typeof payload.csrf !== 'string' || !payload.csrf) {
                    throw { code: 'CSRF_INVALID', status: response.status };
                  }
                  return payload.csrf;
                };
                const post = async (csrf) => {
                  if (!stillCurrent()) throw { code: 'PAGE_CHANGED', status: 0 };
                  const target = new URL($endpointJson, location.origin);
                  if (target.origin !== location.origin || target.pathname !== '/posts') {
                    throw { code: 'ENDPOINT_REJECTED', status: 0 };
                  }
                  const body = new URLSearchParams();
                  body.set('topic_id', $topicIdJson);
                  body.set('raw', $commentJson);
                  return fetch(target.href, {
                    method: 'POST',
                    credentials: 'same-origin',
                    headers: {
                      'Accept': 'application/json',
                      'Content-Type': 'application/x-www-form-urlencoded; charset=UTF-8',
                      'X-CSRF-Token': csrf,
                      'X-Requested-With': 'XMLHttpRequest'
                    },
                    body: body.toString(),
                    signal: controller.signal
                  });
                };
                try {
                  let response = await post(await readCsrf(false));
                  // 会话轮换可能使页面中的旧 token 返回 403；刷新后只重试一次。
                  if (response.status === 403 && stillCurrent()) {
                    response = await post(await readCsrf(true));
                  }
                  let payload = null;
                  try { payload = await response.json(); } catch (_) { /* 只校验成功标识。 */ }
                  const postId = payload && Number(payload.id);
                  const validPost = response.ok && Number.isInteger(postId) && postId > 0;
                  publish({
                    success: !!validPost,
                    httpStatus: response.status,
                    code: validPost ? 'OK' : ('HTTP_' + response.status)
                  });
                } catch (error) {
                  publish({
                    success: false,
                    httpStatus: Number(error && error.status) || 0,
                    code: error && error.name === 'AbortError' ? 'TIMEOUT' :
                      String((error && error.code) || 'NETWORK')
                  });
                } finally {
                  window.clearTimeout(timeout);
                }
              })();
              return true;
            })();
        """.trimIndent()
    }

    /** 读取并消费一次完成结果；pending 状态不会删除邮箱项。 */
    fun poll(requestToken: String): String {
        val tokenJson = JSONObject.quote(requestToken)
        return """
            (function() {
              const store = window.__aibrowserRedEnvelopePostRequests;
              const entry = store && store[$tokenJson];
              if (!entry) return null;
              if (entry.pending) return JSON.stringify({ pending: true });
              const result = JSON.stringify({
                pending: false,
                success: !!entry.success,
                httpStatus: Number(entry.httpStatus) || 0,
                code: String(entry.code || 'UNKNOWN')
              });
              delete store[$tokenJson];
              return result;
            })();
        """.trimIndent()
    }

    /** 取消只命中当前 token 的 AbortController，不触碰页面自身网络请求。 */
    fun cancel(requestToken: String): String {
        val tokenJson = JSONObject.quote(requestToken)
        return """
            (function() {
              const store = window.__aibrowserRedEnvelopePostRequests;
              const entry = store && store[$tokenJson];
              if (!entry) return false;
              if (entry.controller) entry.controller.abort();
              delete store[$tokenJson];
              return true;
            })();
        """.trimIndent()
    }

    /** WebView 对返回字符串再包一层 JSON，引擎只接受预定义字段。 */
    fun decode(raw: String?): RedEnvelopePostPollResult? = runCatching {
        val decoded = if (raw == null || raw == "null") "" else JSONArray("[$raw]").getString(0)
        if (decoded.isBlank()) return@runCatching null
        val value = JSONObject(decoded)
        if (value.optBoolean("pending", false)) {
            RedEnvelopePostPollResult.Pending
        } else {
            RedEnvelopePostPollResult.Completed(
                success = value.optBoolean("success", false),
                httpStatus = value.optInt("httpStatus", 0),
                code = value.optString("code", "UNKNOWN").take(40),
            )
        }
    }.getOrNull()
}
