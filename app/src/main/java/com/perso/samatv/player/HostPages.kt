package com.perso.samatv.player

import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import com.perso.samatv.Services
import com.perso.samatv.download.MediaStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume

/*
 * What the player (PlayerActivity) and the downloads (StreamFinder) both do in the site's pages:
 * drive the season page to an episode's video host, catch the stream that host page asks for,
 * keep ads and stray navigations out. One copy, so that a fix lands in both.
 */

/** A page's answer to a script; [runJs] gives null instead when the page doesn't answer in time. */
class JsAnswer(val value: String?)

/**
 * Runs [js] in the page. A page whose renderer hangs (or never started) would never call back:
 * after [timeoutMs], null.
 */
suspend fun WebView.runJs(js: String, timeoutMs: Long = JS_TIMEOUT_MS): JsAnswer? = withTimeoutOrNull(timeoutMs) {
    suspendCancellableCoroutine { cont ->
        evaluateJavascript(js) { raw -> if (cont.isActive) cont.resume(JsAnswer(decodeJsString(raw))) }
    }
}

/** evaluateJavascript gives JSON ("\"text\"", "null"): the string inside. */
fun decodeJsString(raw: String?): String? =
    raw?.let { runCatching { Json.parseToJsonElement(it).jsonPrimitive.contentOrNull }.getOrNull() }

/**
 * Drives the season page (already loading in the page) through its own episode and player pickers
 * until its player iframe shows the host page of [episode] with [player]; that page's URL, or null
 * after [timeoutMs] or once [wanted] turns false. [onSelected]: the pickers were just set.
 */
suspend fun resolveEmbedUrl(
    evaluate: suspend (String) -> String?,
    episode: Int,
    player: Int,
    timeoutMs: Long = RESOLVE_TIMEOUT_MS,
    wanted: () -> Boolean = { true },
    onSelected: () -> Unit = {},
): String? {
    val deadline = SystemClock.elapsedRealtime() + timeoutMs
    var candidate: String? = null
    while (SystemClock.elapsedRealtime() < deadline && wanted()) {
        delay(POLL_MS)
        val result = evaluate(PlayerScripts.resolve(episode, player)) ?: continue
        when {
            result.startsWith("src:") -> {
                val src = result.removePrefix("src:")
                // Same URL on two consecutive polls: the page is done switching.
                if (src == candidate) return src
                candidate = src
            }
            result == "selected" -> {
                candidate = null
                onSelected()
            }
            else -> candidate = null
        }
    }
    return null
}

/**
 * Catches the video stream a host page asks for: the first HLS playlist it requests (the master
 * one, with all the qualities), else its <video>'s direct URL. Only from the host page itself:
 * the season page still loading behind it has its own player, whose requests must not count.
 *
 * [expect] before loading the host page; it starts catching once that page starts (see
 * [onPageStarted]); [stop] when done. Thread-safe: requests arrive on WebView threads.
 */
class StreamCatcher(private val siteHost: () -> String = { Services.site.host }) {
    @Volatile private var hls: MediaStream? = null
    @Volatile private var videoSrc: MediaStream? = null
    @Volatile private var expected: String? = null
    @Volatile private var catching = false
    @Volatile var pageUrl: String? = null
        private set
    @Volatile var embedUrl: String? = null
        private set

    /** What was caught: the playlist, else the <video>'s URL. */
    val stream: MediaStream? get() = hls ?: videoSrc

    /** About to load the host page [embed]. */
    fun expect(embed: String) {
        hls = null
        videoSrc = null
        embedUrl = embed
        expected = embed
        catching = false
    }

    /** Keeps what was caught, catches no more (native playback, web player, page closed). */
    fun stop() {
        catching = false
        expected = null
    }

    /** From WebViewClient.onPageStarted. */
    fun onPageStarted(url: String) {
        pageUrl = url
        // The host page (or where it redirects) starts: from now on, its requests count.
        if (expected != null && url != "about:blank" && hostOf(url) != siteHost()) {
            expected = null
            hls = null
            videoSrc = null
            catching = true
        }
    }

    /** From WebViewClient.shouldInterceptRequest. */
    fun onRequest(url: String, requestHeaders: Map<String, String>) {
        if (catching && hls == null && isHls(url)) hls = MediaStream(url, mediaHeaders(requestHeaders))
    }

    /** The controller script saw the <video>'s source (SamaBridge.source). */
    fun onVideoSource(url: String) {
        if (catching && videoSrc == null) videoSrc = MediaStream(url, mediaHeaders(emptyMap()))
    }

    /** Headers the stream must be fetched with: the ones the page used, else the page as Referer. */
    private fun mediaHeaders(requestHeaders: Map<String, String>): Map<String, String> {
        val headers = requestHeaders.filterKeys { it.equals("Referer", true) || it.equals("Origin", true) }.toMutableMap()
        if (headers.keys.none { it.equals("Referer", true) }) (pageUrl ?: embedUrl)?.let { headers["Referer"] = it }
        return headers
    }
}

/**
 * Keeps a page on the site it was sent to: scripts or clicks taking it elsewhere (the classic
 * invisible-overlay ad) are refused, server redirects are followed.
 */
class NavigationGuard {
    @Volatile var host: String? = null
        private set

    /** The page is deliberately sent to [url]. */
    fun allow(url: String) {
        host = Uri.parse(url).host
    }

    /** A server redirect landed on [url]: that site is fine too. */
    fun follow(url: String) {
        host = Uri.parse(url).host ?: host
    }

    /** For WebViewClient.shouldOverrideUrlLoading. */
    fun blocks(request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame) return false
        val url = request.url
        if (url.scheme != "http" && url.scheme != "https") return true // intent://, market://…
        val target = url.host ?: return true
        if (Services.adBlocker.isAdHost(target)) return true
        val current = host ?: return false
        if (sameSite(target, current)) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && request.isRedirect) return false
        return true
    }
}

/** For WebViewClient.shouldInterceptRequest: an empty answer to requests for ad hosts. */
fun blockedAd(url: Uri): WebResourceResponse? =
    if (Services.adBlocker.shouldBlock(url, Services.site.host)) WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))) else null

/** A synthetic tap in the middle of the view: starts players that wait for a click. */
fun View.tapCenter() {
    val x = width / 2f
    val y = height / 2f
    val downTime = SystemClock.uptimeMillis()
    for ((action, time) in listOf(MotionEvent.ACTION_DOWN to downTime, MotionEvent.ACTION_UP to downTime + 60)) {
        val event = MotionEvent.obtain(downTime, time, action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        dispatchTouchEvent(event)
        event.recycle()
    }
}

fun isHls(url: String): Boolean = url.contains(".m3u8", ignoreCase = true)

private fun hostOf(url: String): String? = runCatching { java.net.URI(url).host }.getOrNull()

/** Same registrable domain, roughly: compares the last two labels. */
fun sameSite(a: String, b: String): Boolean = a.split('.').takeLast(2) == b.split('.').takeLast(2)

/** How often the pages are checked while an episode's video is looked for. */
const val POLL_MS = 400L
const val RESOLVE_TIMEOUT_MS = 30_000L
const val JS_TIMEOUT_MS = 5_000L
