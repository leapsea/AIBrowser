package com.leapsea.aibrowser.data.adblock

import com.leapsea.aibrowser.domain.adblock.CosmeticFilterStyle
import org.json.JSONObject

/**
 * 由应用生成固定隐藏逻辑；插件只能提供经严格校验的 class selector，不能提供脚本。
 * CSS 是低成本快路，`hidden` 与站点内 MutationObserver 是 CSP 及 SPA 动态节点的兼容路径。
 */
object CosmeticFilterScriptFactory {
    fun install(style: CosmeticFilterStyle): String {
        val id = JSONObject.quote(style.id)
        val css = JSONObject.quote(style.css)
        val selectors = style.selectors.joinToString(",", prefix = "[", postfix = "]") {
            JSONObject.quote(it)
        }
        val marker = JSONObject.quote("data-${style.id}-hidden")
        val previousValue = JSONObject.quote("data-${style.id}-display-value")
        val previousPriority = JSONObject.quote("data-${style.id}-display-priority")
        val previousHidden = JSONObject.quote("data-${style.id}-had-hidden")
        val observerKey = JSONObject.quote("__${style.id.replace('-', '_')}_observer")
        return """
            (() => {
              const id = $id;
              const selectors = $selectors;
              const marker = $marker;
              const previousValue = $previousValue;
              const previousPriority = $previousPriority;
              const previousHidden = $previousHidden;
              const observerKey = $observerKey;
              const apply = () => {
                const root = document.head || document.documentElement;
                if (root && !document.getElementById(id)) {
                  const style = document.createElement('style');
                  style.id = id;
                  style.setAttribute('data-aibrowser-cosmetic', 'true');
                  style.textContent = $css;
                  root.appendChild(style);
                }
                const conceal = element => {
                  if (!element.hasAttribute(marker)) {
                    element.setAttribute(marker, '');
                    element.setAttribute(previousValue, element.style.getPropertyValue('display'));
                    element.setAttribute(previousPriority, element.style.getPropertyPriority('display'));
                    element.setAttribute(previousHidden, element.hasAttribute('hidden') ? '1' : '0');
                  }
                  element.hidden = true;
                  element.style.setProperty('display', 'none', 'important');
                };
                const concealWithin = candidate => {
                  if (!(candidate instanceof Element) && candidate !== document) return;
                  selectors.forEach(selector => {
                    if (candidate instanceof Element && candidate.matches(selector)) conceal(candidate);
                    candidate.querySelectorAll?.(selector).forEach(conceal);
                  });
                };
                concealWithin(document);
                const currentObserver = globalThis[observerKey];
                if (!currentObserver || typeof currentObserver.disconnect !== 'function') {
                  const observer = new MutationObserver(records => {
                    records.forEach(record => record.addedNodes.forEach(concealWithin));
                  });
                  observer.observe(document, { childList: true, subtree: true });
                  globalThis[observerKey] = observer;
                }
              };
              apply();
              if (!document.documentElement) {
                document.addEventListener('DOMContentLoaded', apply, { once: true });
              }
            })();
        """.trimIndent()
    }

    fun remove(style: CosmeticFilterStyle): String {
        val id = JSONObject.quote(style.id)
        val marker = JSONObject.quote("data-${style.id}-hidden")
        val previousValue = JSONObject.quote("data-${style.id}-display-value")
        val previousPriority = JSONObject.quote("data-${style.id}-display-priority")
        val previousHidden = JSONObject.quote("data-${style.id}-had-hidden")
        val observerKey = JSONObject.quote("__${style.id.replace('-', '_')}_observer")
        return """
            (() => {
              const observerKey = $observerKey;
              const observer = globalThis[observerKey];
              if (observer && typeof observer.disconnect === 'function') observer.disconnect();
              delete globalThis[observerKey];
              document.getElementById($id)?.remove();
              document.querySelectorAll('[' + $marker + ']').forEach(element => {
                const value = element.getAttribute($previousValue) || '';
                const priority = element.getAttribute($previousPriority) || '';
                if (value) element.style.setProperty('display', value, priority);
                else element.style.removeProperty('display');
                if (element.getAttribute($previousHidden) !== '1') element.removeAttribute('hidden');
                element.removeAttribute($marker);
                element.removeAttribute($previousValue);
                element.removeAttribute($previousPriority);
                element.removeAttribute($previousHidden);
              });
            })();
        """.trimIndent()
    }
}
