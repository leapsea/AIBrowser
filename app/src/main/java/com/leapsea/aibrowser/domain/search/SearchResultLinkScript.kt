package com.leapsea.aibrowser.domain.search

/**
 * 搜索结果页直达脚本：把结果链接的跳转统计地址替换为目标网站地址，
 * 使点击、长按复制和新标签打开都拿到真实网址。
 *
 * 脚本对所有页面注入但只在已知搜索引擎域名下生效，且可重复执行；
 * 广告位保留原始计费跳转，无法确定真实地址的结果也保持不变。
 */
object SearchResultLinkScript {
    val SOURCE: String = """
(function () {
  if (window.__aibSearchDirectLinks) return;
  var host = location.hostname.toLowerCase();
  function on(domain) { return host === domain || host.slice(-domain.length - 1) === '.' + domain; }
  var engine = /^(www\.)?google\.(com|[a-z]{2}|com\.[a-z]{2}|co\.[a-z]{2})$/.test(host) ? 'google'
    : on('bing.com') ? 'bing'
    : on('baidu.com') ? 'baidu'
    : on('sogou.com') ? 'sogou'
    : on('so.com') ? 'so'
    : on('duckduckgo.com') ? 'ddg'
    : null;
  if (!engine) return;
  window.__aibSearchDirectLinks = true;

  // Bing 在 WebView 中会拦截结果点击并弹出“在 Bing App 中继续”推广面板；
  // 推广模块以 sacsConfig 是否存在为启动条件，document-start 时占位使其不再初始化。
  if (engine === 'bing') {
    try {
      Object.defineProperty(window, 'sacsConfig', { configurable: false, get: function () { return undefined; }, set: function () {} });
    } catch (e) {}
  }

  var AD_SELECTOR = '#tads,#bottomads,[data-text-ad],.b_ad,.b_adTop,.b_adBottom,' +
    '.ec_wise_ad,.ec-tuiguang,[data-tuiguang],[cmatchid],.ad_result,.biz_sponsor,.sponsored,[data-is-ad="1"]';

  function http(value) {
    if (typeof value !== 'string') return null;
    value = value.trim();
    return /^https?:\/\/[^\/\s]+/i.test(value) ? value : null;
  }
  function param(url, names) {
    try {
      var params = new URL(url, location.href).searchParams;
      for (var i = 0; i < names.length; i++) {
        var found = http(params.get(names[i]));
        if (found) return found;
      }
    } catch (e) {}
    return null;
  }
  function base64Url(value) {
    try {
      value = value.replace(/-/g, '+').replace(/_/g, '/');
      while (value.length % 4) value += '=';
      var bytes = atob(value), escaped = '';
      for (var i = 0; i < bytes.length; i++) escaped += '%' + ('0' + bytes.charCodeAt(i).toString(16)).slice(-2);
      return decodeURIComponent(escaped);
    } catch (e) { return null; }
  }
  function attr(node, names) {
    for (var i = 0; node && i < names.length; i++) {
      var found = http(node.getAttribute(names[i]));
      if (found) return found;
    }
    return null;
  }
  // 结果容器上的真实地址只属于标题链接，子链接（站内导航、相关搜索）不能借用。
  function isPrimary(holder, anchor) {
    var title = anchor.closest('h3,h2,.t,.c-title,.vr-title,[class*="title"]');
    if (title && holder.contains(title)) return true;
    return holder.querySelector('a[href]') === anchor;
  }
  function closestAttr(anchor, names) {
    var direct = attr(anchor, names);
    if (direct) return direct;
    for (var i = 0; i < names.length; i++) {
      var holder = anchor.closest('[' + names[i] + ']');
      var found = holder && http(holder.getAttribute(names[i]));
      if (found && isPrimary(holder, anchor)) return found;
    }
    return null;
  }
  function baiduLogUrl(anchor) {
    var holder = anchor.closest('[data-log]');
    if (!holder || !isPrimary(holder, anchor)) return null;
    try {
      var log = JSON.parse(holder.getAttribute('data-log'));
      return http(log && (log.mu || log.lgurl || log.url));
    } catch (e) { return null; }
  }
  // 结果本身已是外站地址时同样走直达，避免搜索引擎的点击拦截（统计、推广面板）介入。
  function isEngineHost(hostname) {
    hostname = hostname.toLowerCase();
    if (engine === 'google') return /(^|\.)google\.[a-z.]+$/.test(hostname) || /(^|\.)googleusercontent\.com$/.test(hostname);
    var root = { bing: 'bing.com', baidu: 'baidu.com', sogou: 'sogou.com', so: 'so.com', ddg: 'duckduckgo.com' }[engine];
    return hostname === root || hostname.slice(-root.length - 1) === '.' + root;
  }
  function externalTarget(href) {
    var url;
    try { url = new URL(href, location.href); } catch (e) { return null; }
    if (!/^https?:$/.test(url.protocol) || isEngineHost(url.hostname)) return null;
    return url.href;
  }
  function isRedirect(href) {
    var url;
    try { url = new URL(href, location.href); } catch (e) { return false; }
    var path = url.pathname;
    switch (engine) {
      case 'google': return url.hostname === location.hostname && path === '/url';
      case 'bing': return path === '/ck/a';
      case 'ddg': return path === '/l/';
      case 'baidu': return /baidu\.com$/.test(url.hostname) &&
        (path === '/link' || /\/tc$/.test(path));
      case 'sogou': return /sogou\.com$/.test(url.hostname) && (path === '/link' || path.indexOf('/sogou_link') >= 0 || path === '/web/link');
      case 'so': return /so\.com$/.test(url.hostname) && path === '/link';
    }
    return false;
  }
  function resolve(anchor, href) {
    switch (engine) {
      case 'google': return param(href, ['q', 'url']);
      case 'ddg': return param(href, ['uddg']);
      case 'bing':
        try {
          var u = new URL(href, location.href).searchParams.get('u');
          if (u && u.indexOf('a1') === 0) return http(base64Url(u.slice(2)));
        } catch (e) {}
        return null;
      case 'baidu':
        return param(href, ['src', 'url']) || closestAttr(anchor, ['data-landurl', 'rl-link-href', 'mu', 'data-url']) || baiduLogUrl(anchor);
      case 'sogou':
        return param(href, ['url']) || closestAttr(anchor, ['data-url', 'href-url', 'data-target']);
      case 'so':
        return param(href, ['url', 'u']) || closestAttr(anchor, ['data-mdurl', 'data-url', 'e-landurl']);
    }
    return null;
  }

  function rewrite(anchor) {
    if (anchor.hasAttribute('data-aib-direct')) return anchor.getAttribute('data-aib-direct') || null;
    var href = anchor.getAttribute('href');
    if (!href || anchor.closest(AD_SELECTOR)) return null;
    var real = isRedirect(href) ? resolve(anchor, href) : externalTarget(href);
    if (!real) return null;
    anchor.setAttribute('data-aib-direct', real);
    anchor.setAttribute('href', real);
    anchor.removeAttribute('ping');
    anchor.removeAttribute('onmousedown');
    anchor.removeAttribute('data-jsarwt');
    return real;
  }
  function scan(root) {
    if (!root || !root.querySelectorAll) return;
    if (root.tagName === 'A') rewrite(root);
    var anchors = root.querySelectorAll('a[href]');
    for (var i = 0; i < anchors.length; i++) rewrite(anchors[i]);
  }

  // 页面脚本可能在点击时把 href 改回跳转地址，捕获阶段抢先导航到已解析的真实地址。
  function onActivate(event) {
    if (event.defaultPrevented || event.button > 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    var anchor = event.target && event.target.closest && event.target.closest('a[href]');
    if (!anchor) return;
    var real = anchor.getAttribute('data-aib-direct') || rewrite(anchor);
    if (!real) return;
    event.preventDefault();
    event.stopImmediatePropagation();
    saveScroll();
    // WebView 未开启多窗口，target=_blank 本就在当前 Tab 打开。
    location.assign(real);
  }
  document.addEventListener('click', onActivate, true);

  var pending = false;
  function schedule() {
    if (pending) return;
    pending = true;
    setTimeout(function () { pending = false; scan(document); }, 120);
  }
  new MutationObserver(function (records) {
    for (var i = 0; i < records.length; i++) {
      var record = records[i];
      if (record.type === 'attributes') {
        var target = record.target;
        if (target.getAttribute('data-aib-direct') && target.getAttribute('href') !== target.getAttribute('data-aib-direct')) {
          target.setAttribute('href', target.getAttribute('data-aib-direct'));
        }
      } else if (record.addedNodes.length) {
        schedule();
      }
    }
  }).observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ['href'] });

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', function () { scan(document); });
  scan(document);

  // 返回结果页时页面会重新加载，搜索引擎脚本（如 Bing 收起顶部搜索框）会把滚动位置改回顶部；
  // 离开前按历史条目记录位置，返回后在内容加载期间持续恢复，用户一旦主动滚动即停止。
  var SCROLL_KEY = 'aib-serp-scroll:' + location.href;
  function saveScroll() {
    try { sessionStorage.setItem(SCROLL_KEY, String(Math.round(window.scrollY))); } catch (e) {}
  }
  window.addEventListener('pagehide', saveScroll, true);
  var navEntry = performance.getEntriesByType && performance.getEntriesByType('navigation')[0];
  var saved = null;
  try { saved = parseInt(sessionStorage.getItem(SCROLL_KEY), 10); } catch (e) {}
  if (navEntry && navEntry.type === 'back_forward' && saved > 0) {
    var userMoved = false;
    var stopRestore = function () { userMoved = true; };
    ['touchstart', 'wheel', 'keydown'].forEach(function (type) {
      window.addEventListener(type, stopRestore, { capture: true, passive: true, once: true });
    });
    var deadline = 0;
    var restore = function () {
      if (userMoved) return;
      if (Math.abs(window.scrollY - saved) > 4) window.scrollTo(0, saved);
      if (Date.now() < deadline) requestAnimationFrame(restore);
    };
    var startRestore = function (duration) {
      deadline = Math.max(deadline, Date.now() + duration);
      requestAnimationFrame(restore);
    };
    document.addEventListener('DOMContentLoaded', function () { startRestore(800); });
    window.addEventListener('load', function () { startRestore(1500); });
  }
})();
""".trimIndent()
}
