package com.perso.samatv.download

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Message
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.RequiresApi
import com.perso.samatv.Services
import com.perso.samatv.data.Http
import com.perso.samatv.player.PlayerScripts
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import kotlin.coroutines.resume

/**
 * Finds an episode's video stream the way the player does (see PlayerActivity): drive the season
 * page's pickers until its player iframe has the video host's URL, open that page muted, and catch
 * the stream it requests (HLS playlist, or the <video>'s MP4). Its WebView sits under the app's
 * screens while they are shown, else off-screen (see FinderWindow).
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
class StreamFinder(context: Context) {

    val view = WebView(context)

    /** The page's renderer crashed: this finder can't be used any more. */
    @Volatile var broken = false
        private set

    @Volatile private var navigationHost: String? = null
    @Volatile private var pageUrl: String? = null
    @Volatile private var embedUrl: String? = null
    @Volatile private var sniffing = false
    /** Loaded but not started yet: streams seen meanwhile come from the season page's own iframe. */
    @Volatile private var expectedEmbed: String? = null
    @Volatile private var hls: MediaStream? = null
    @Volatile private var videoSrc: MediaStream? = null
    private var syntheticTouch = false

    init {
        view.setBackgroundColor(Color.BLACK)
        view.isFocusable = false
        view.isFocusableInTouchMode = false
        // Hidden under the screens: a screen reader must not read the pages.
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // It sits under the app's screens: only our own taps may reach the page.
        view.setOnTouchListener { _, _ -> !syntheticTouch }
        with(view.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            loadWithOverviewMode = true
            useWideViewPort = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = Http.USER_AGENT
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        // Off-screen (app in the background), keep the page's renderer as important as the app.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        view.addJavascriptInterface(Bridge(), "SamaBridge")
        view.webChromeClient = Chrome()
        view.webViewClient = Client()
    }

    /**
     * The stream of episode [episode] with player [player] of the season page [seasonUrl], or null
     * if that player gives none in time. Stops early once [wanted] turns false.
     */
    suspend fun find(seasonUrl: String, episode: Int, player: Int, wanted: () -> Boolean): MediaStream? {
        try {
            sniffing = false
            navigationHost = Uri.parse(seasonUrl).host
            view.loadUrl(seasonUrl)
            val embed = resolveEmbed(episode, player, wanted) ?: return null

            hls = null
            videoSrc = null
            embedUrl = embed
            expectedEmbed = embed
            navigationHost = Uri.parse(embed).host
            view.loadUrl(embed, mapOf("Referer" to seasonUrl))

            val start = now()
            var stageStart = start
            var hops = 0
            var nextPoke = start + POKE_EVERY_MS
            var nextTap = start + 5_000
            while (now() - start < SNIFF_TIMEOUT_MS && wanted() && !broken) {
                delay(POLL_MS)
                (hls ?: videoSrc)?.let { return it }
                if (now() < nextPoke) continue
                nextPoke = now() + POKE_EVERY_MS
                view.evaluateJavascript(PlayerScripts.mute(true) + PlayerScripts.controller(0.0), null)
                val probe = evaluate(PlayerScripts.PROBE).orEmpty()
                if (probe.startsWith("iframe:") && now() - stageStart > 4_000 && hops < MAX_IFRAME_HOPS) {
                    // The player is nested in another iframe: open that one directly.
                    hops++
                    stageStart = now()
                    nextTap = now() + 5_000
                    val next = probe.removePrefix("iframe:")
                    val referer = view.url ?: embed
                    navigationHost = Uri.parse(next).host
                    view.loadUrl(next, mapOf("Referer" to referer))
                } else if (probe != "playing" && now() >= nextTap) {
                    // Some players wait for a click before loading anything.
                    nextTap = now() + 4_000
                    tapCenter()
                }
            }
            return null
        } finally {
            sniffing = false
            expectedEmbed = null
            if (!broken) {
                view.stopLoading()
                view.loadUrl("about:blank")
            }
        }
    }

    fun destroy() {
        view.stopLoading()
        view.destroy()
    }

    /** The host page (or where it redirects), not the season page nor a blank page. */
    private fun isHostPage(url: String): Boolean =
        url != "about:blank" && Uri.parse(url).host?.let { it != Services.site.host } == true

    private suspend fun resolveEmbed(episode: Int, player: Int, wanted: () -> Boolean): String? {
        val start = now()
        var candidate: String? = null
        while (now() - start < RESOLVE_TIMEOUT_MS && wanted() && !broken) {
            delay(POLL_MS)
            val result = evaluate(PlayerScripts.resolve(episode, player)) ?: continue
            when {
                result.startsWith("src:") -> {
                    val src = result.removePrefix("src:")
                    // Same URL on two consecutive polls: the page is done switching.
                    if (src == candidate) return src
                    candidate = src
                }
                else -> candidate = null
            }
        }
        return null
    }

    private fun tapCenter() {
        val x = view.width / 2f
        val y = view.height / 2f
        val downTime = SystemClock.uptimeMillis()
        syntheticTouch = true
        try {
            for ((action, time) in listOf(MotionEvent.ACTION_DOWN to downTime, MotionEvent.ACTION_UP to downTime + 60)) {
                val event = MotionEvent.obtain(downTime, time, action, x, y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                view.dispatchTouchEvent(event)
                event.recycle()
            }
        } finally {
            syntheticTouch = false
        }
    }

    /**
     * Runs [js] in the page. A page that doesn't answer (its renderer never started or hangs)
     * gives null; a few in a row and this finder is marked [broken], to be replaced.
     */
    private suspend fun evaluate(js: String): String? {
        val answer = withTimeoutOrNull(EVALUATE_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                view.evaluateJavascript(js) { raw ->
                    if (cont.isActive) cont.resume(raw?.let { runCatching { Json.parseToJsonElement(it).jsonPrimitive.contentOrNull }.getOrNull() } ?: "")
                }
            }
        }
        if (answer == null) {
            if (++unanswered >= MAX_UNANSWERED) broken = true
        } else {
            unanswered = 0
        }
        return answer?.ifEmpty { null }
    }

    private var unanswered = 0

    /** Headers the stream must be fetched with: the ones the page used, else the page as Referer. */
    private fun mediaHeaders(requestHeaders: Map<String, String>): Map<String, String> {
        val headers = requestHeaders.filterKeys { it.equals("Referer", true) || it.equals("Origin", true) }.toMutableMap()
        if (headers.keys.none { it.equals("Referer", true) }) (pageUrl ?: embedUrl)?.let { headers["Referer"] = it }
        return headers
    }

    private inner class Bridge {
        @JavascriptInterface
        fun progress(current: Double, total: Double, paused: Boolean) = Unit

        @JavascriptInterface
        fun source(url: String) {
            if (sniffing && videoSrc == null) videoSrc = MediaStream(url, mediaHeaders(emptyMap()))
        }

        @JavascriptInterface
        fun ended() = Unit
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url
            if (Services.adBlocker.shouldBlock(url, Services.site.host)) {
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }
            // The first playlist the host page asks for is the master one, with all the qualities.
            if (sniffing && hls == null && url.toString().contains(".m3u8", ignoreCase = true)) {
                hls = MediaStream(url.toString(), mediaHeaders(request.requestHeaders))
            }
            return null
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame) return false
            val url = request.url
            if (url.scheme != "http" && url.scheme != "https") return true
            val host = url.host ?: return true
            if (Services.adBlocker.isAdHost(host)) return true
            val current = navigationHost ?: return false
            if (host.split('.').takeLast(2) == current.split('.').takeLast(2)) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && request.isRedirect) return false
            return true // a script or a click taking the page to another site: an ad
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            pageUrl = url
            if (expectedEmbed != null && isHostPage(url)) {
                // The host page starts: from now on, its requests are the ones that count.
                expectedEmbed = null
                hls = null
                videoSrc = null
                sniffing = true
            }
            if (sniffing) navigationHost = Uri.parse(url).host ?: navigationHost
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (sniffing && url != "about:blank") view.evaluateJavascript(PlayerScripts.mute(true) + PlayerScripts.controller(0.0), null)
        }

        @RequiresApi(Build.VERSION_CODES.O)
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            broken = true
            return true
        }
    }

    private class Chrome : WebChromeClient() {
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean = false

        override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean = true.also { result.cancel() }

        override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean = true.also { result.cancel() }

        override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult): Boolean =
            true.also { result.cancel() }

        override fun onJsBeforeUnload(view: WebView, url: String, message: String, result: JsResult): Boolean = true.also { result.confirm() }

        override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    }

    private companion object {
        const val POLL_MS = 400L
        const val POKE_EVERY_MS = 1_200L
        const val RESOLVE_TIMEOUT_MS = 30_000L
        const val SNIFF_TIMEOUT_MS = 30_000L
        const val MAX_IFRAME_HOPS = 2
        const val EVALUATE_TIMEOUT_MS = 5_000L
        const val MAX_UNANSWERED = 3

        fun now() = SystemClock.elapsedRealtime()
    }
}
