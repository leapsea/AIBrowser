package com.leapsea.aibrowser.ui.video

import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale

/**
 * 宿主对网页 &lt;video&gt; 的只读探测与有限控制脚本。
 *
 * 全部以 evaluateJavascript 在主文档执行，不注入常驻脚本、不向页面暴露任何宿主对象；
 * 跨域 iframe 内的播放器无法读取，探测结果按“未知”处理。目标视频的选择顺序：
 * 全屏元素（或其内部第一个 video）→ 正在播放的 video → 页面上面积最大的 video。
 */
internal object WebVideoScripts {
    private const val PICK = """
        function pick(){
            var el = document.fullscreenElement || document.webkitFullscreenElement;
            if (el) {
                if (el.tagName === 'VIDEO') return el;
                var inner = el.querySelector && el.querySelector('video');
                if (inner) return inner;
            }
            var all = Array.prototype.slice.call(document.querySelectorAll('video'));
            for (var i = 0; i < all.length; i++) { if (!all[i].paused && !all[i].ended) return all[i]; }
            var best = null, area = 0;
            all.forEach(function(v){ var r = v.getBoundingClientRect(); var a = r.width * r.height; if (a > area) { area = a; best = v; } });
            return best;
        }
    """

    /** 返回 JSON 字符串；页面没有视频时 found=false。 */
    const val PROBE = """(function(){ $PICK
        var v = pick();
        if (!v) return JSON.stringify({found:false});
        return JSON.stringify({
            found: true,
            src: v.currentSrc || v.src || '',
            width: v.videoWidth || 0,
            height: v.videoHeight || 0,
            playing: !v.paused && !v.ended,
            ended: !!v.ended,
            time: v.currentTime || 0,
            duration: isFinite(v.duration) ? v.duration : 0,
            rate: v.playbackRate || 1,
            title: document.title || location.hostname || ''
        });
    })()"""

    const val PLAY = """(function(){ $PICK var v = pick(); if (v) { var p = v.play(); if (p && p.catch) p.catch(function(){}); } })()"""

    const val PAUSE = """(function(){ $PICK var v = pick(); if (v) v.pause(); })()"""

    /**
     * 转交原生播放器时暂停网页视频并锁住：网站脚本或退出全屏后的自动续播都会被立即暂停，
     * 避免网页与原生播放器两路同时出声。原生播放器关闭时由 [RELEASE_HANDOFF] 解锁。
     */
    const val HANDOFF_PAUSE = """(function(){ $PICK
        var v = pick(); if (!v) return;
        v.__aibHandoff = true;
        v.pause();
        if (!v.__aibHandoffGuard) {
            v.__aibHandoffGuard = true;
            v.addEventListener('play', function(){ if (v.__aibHandoff) v.pause(); });
        }
    })()"""

    /** 让网页文档退出全屏；未处于全屏时什么也不做。 */
    const val EXIT_FULLSCREEN = """(function(){
        var exit = document.exitFullscreen || document.webkitExitFullscreen;
        if ((document.fullscreenElement || document.webkitFullscreenElement) && exit) {
            var p = exit.call(document); if (p && p.catch) p.catch(function(){});
        }
    })()"""

    const val RELEASE_HANDOFF = """(function(){
        Array.prototype.forEach.call(document.querySelectorAll('video'), function(v){ v.__aibHandoff = false; });
    })()"""

    /** 内置网页播放器的进度拖动；越界由浏览器自行夹取。 */
    fun seekTo(positionMs: Long): String {
        val seconds = String.format(Locale.ROOT, "%.3f", positionMs / 1000.0)
        return """(function(){ $PICK var v = pick(); if (v) v.currentTime = $seconds; })()"""
    }

    /**
     * 小窗期间隐藏全屏元素内除视频以外的内容（网站自绘控件、弹幕层等）与浏览器自带控件。
     * visibility 可被子元素重新设为 visible，因此视频在被隐藏的容器内仍可见。以固定 id 的样式表实现，可完整撤销。
     */
    const val HIDE_PAGE_CONTROLS = """(function(){
        if (document.getElementById('__aib_pip_style')) return;
        var s = document.createElement('style');
        s.id = '__aib_pip_style';
        s.textContent = ':fullscreen, :fullscreen * { visibility: hidden !important; }' +
            ' :fullscreen video, video:fullscreen { visibility: visible !important; }' +
            ' video::-webkit-media-controls { display: none !important; }';
        (document.head || document.documentElement).appendChild(s);
    })()"""

    const val SHOW_PAGE_CONTROLS = """(function(){
        var s = document.getElementById('__aib_pip_style'); if (s) s.remove();
    })()"""

    /**
     * 设置倍速，并在网站把倍速改回去时恢复用户的选择；切换片源时 playbackRate 会重置为
     * defaultPlaybackRate，因此两者一起设置。只作用于选中的这一个 video。
     */
    fun setSpeed(speed: Float): String {
        val rate = String.format(Locale.ROOT, "%.2f", speed)
        return """(function(){ $PICK
            var v = pick(); if (!v) return false;
            v.__aibRate = $rate;
            v.defaultPlaybackRate = $rate;
            v.playbackRate = $rate;
            if (!v.__aibRateGuard) {
                v.__aibRateGuard = true;
                v.addEventListener('ratechange', function(){
                    if (v.__aibRate && Math.abs(v.playbackRate - v.__aibRate) > 0.001) v.playbackRate = v.__aibRate;
                });
            }
            return true;
        })()"""
    }

    /** evaluateJavascript 把返回的字符串再编码一层 JSON；解析失败视为没有视频。 */
    fun parseProbe(raw: String?): WebVideoProbe? = runCatching {
        val text = JSONTokener(raw ?: return null).nextValue() as? String ?: return null
        val json = JSONObject(text)
        if (!json.optBoolean("found")) return null
        WebVideoProbe(
            src = json.optString("src"),
            width = json.optInt("width"),
            height = json.optInt("height"),
            playing = json.optBoolean("playing"),
            ended = json.optBoolean("ended"),
            positionMs = (json.optDouble("time", 0.0) * 1000).toLong(),
            durationMs = (json.optDouble("duration", 0.0) * 1000).toLong(),
            speed = json.optDouble("rate", 1.0).toFloat(),
            title = json.optString("title"),
        )
    }.getOrNull()
}

/** 一次探测得到的视频快照；尺寸为 0 表示元数据尚未加载。 */
internal data class WebVideoProbe(
    val src: String,
    val width: Int,
    val height: Int,
    val playing: Boolean,
    val ended: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val speed: Float,
    val title: String,
) {
    val isPortrait: Boolean get() = width > 0 && height > width
}
