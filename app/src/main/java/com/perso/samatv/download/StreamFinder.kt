package com.perso.samatv.download

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Message
import android.os.SystemClock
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
import com.perso.samatv.data.Http
import com.perso.samatv.player.NavigationGuard
import com.perso.samatv.player.POLL_MS
import com.perso.samatv.player.PlayerScripts
import com.perso.samatv.player.StreamCatcher
import com.perso.samatv.player.blockedAd
import com.perso.samatv.player.resolveEmbedUrl
import com.perso.samatv.player.runJs
import com.perso.samatv.player.tapCenter
import kotlinx.coroutines.delay

/**
 * Finds an episode's video stream for a download, the way the player does and with the same code
 * (HostPages.kt): drive the season page to the episode's host page, open it muted and catch the
 * stream it asks for. Its WebView sits under the app's screens while they are shown, else
 * off-screen (see FinderWindow).
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
class StreamFinder(context: Context) {

    val view = WebView(context)

    /** The page's renderer crashed or stopped answering: this finder must be replaced. */
    @Volatile var broken = false
        private set

    private val catcher = StreamCatcher()
    private val guard = NavigationGuard()
    /** A host page is open (not the season page): keep its player going, muted. */
    @Volatile private var onHostPage = false
    private var syntheticTouch = false
    private var unanswered = 0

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
            onHostPage = false
            catcher.stop()
            guard.allow(seasonUrl)
            view.loadUrl(seasonUrl)
            val embed = resolveEmbedUrl(::evaluate, episode, player, wanted = { wanted() && !broken }) ?: return null

            onHostPage = true
            catcher.expect(embed)
            guard.allow(embed)
            view.loadUrl(embed, mapOf("Referer" to seasonUrl))

            val start = now()
            var stageStart = start
            var hops = 0
            var nextPoke = start + POKE_EVERY_MS
            var nextTap = start + 5_000
            while (now() - start < SNIFF_TIMEOUT_MS && wanted() && !broken) {
                delay(POLL_MS)
                catcher.stream?.let { return it }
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
                    guard.allow(next)
                    view.loadUrl(next, mapOf("Referer" to referer))
                } else if (probe != "playing" && now() >= nextTap) {
                    // Some players wait for a click before loading anything.
                    nextTap = now() + 4_000
                    tap()
                }
            }
            return null
        } finally {
            onHostPage = false
            catcher.stop()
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

    /** Runs [js] in the page; a few calls in a row without an answer and this finder is [broken]. */
    private suspend fun evaluate(js: String): String? {
        val answer = view.runJs(js)
        if (answer == null) {
            if (++unanswered >= MAX_UNANSWERED) broken = true
        } else {
            unanswered = 0
        }
        return answer?.value
    }

    private fun tap() {
        syntheticTouch = true
        try {
            view.tapCenter()
        } finally {
            syntheticTouch = false
        }
    }

    private inner class Bridge {
        @JavascriptInterface
        fun progress(current: Double, total: Double, paused: Boolean) = Unit

        @JavascriptInterface
        fun source(url: String) = catcher.onVideoSource(url)

        @JavascriptInterface
        fun ended() = Unit
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            blockedAd(request.url)?.let { return it }
            catcher.onRequest(request.url.toString(), request.requestHeaders)
            return null
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = guard.blocks(request)

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            catcher.onPageStarted(url)
            if (onHostPage) guard.follow(url)
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (onHostPage && url != "about:blank") view.evaluateJavascript(PlayerScripts.mute(true) + PlayerScripts.controller(0.0), null)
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
        const val POKE_EVERY_MS = 1_200L
        const val SNIFF_TIMEOUT_MS = 30_000L
        const val MAX_IFRAME_HOPS = 2
        const val MAX_UNANSWERED = 3

        fun now() = SystemClock.elapsedRealtime()
    }
}
