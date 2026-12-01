package com.leapsea.aibrowser.data.adblock

import org.json.JSONObject

/**
 * 订阅元素隐藏的注入脚本：只写入一个固定 ID 的 `<style>`，内容为应用生成的 CSS。
 *
 * CSS 通过 JSON 字符串传入并赋给 textContent，页面无法借选择器注入脚本；
 * 选择器已在解析阶段拒绝 `{`、`}` 与注释，不能跳出隐藏规则块。
 * 重复执行会替换同一元素的内容，空 CSS 则移除元素，因此关闭订阅后刷新即可恢复页面。
 */
object SubscriptionCosmeticScriptFactory {
    private const val STYLE_ID = "aibrowser-abp-cosmetic"

    fun install(css: String): String {
        val id = JSONObject.quote(STYLE_ID)
        val content = JSONObject.quote(css)
        return """
            (() => {
              const id = $id;
              const css = $content;
              const apply = () => {
                let style = document.getElementById(id);
                if (!css) { style?.remove(); return; }
                const root = document.head || document.documentElement;
                if (!root) return;
                if (!style) {
                  style = document.createElement('style');
                  style.id = id;
                  style.setAttribute('data-aibrowser-cosmetic', 'subscription');
                  root.appendChild(style);
                }
                if (style.textContent !== css) style.textContent = css;
              };
              apply();
              if (!document.documentElement) document.addEventListener('DOMContentLoaded', apply, { once: true });
            })();
        """.trimIndent()
    }
}
