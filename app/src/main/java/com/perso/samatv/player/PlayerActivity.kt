package com.perso.samatv.player

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowManager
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
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.annotation.RequiresApi
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.perso.samatv.Services
import com.perso.samatv.data.Http
import com.perso.samatv.data.EpisodeArt
import com.perso.samatv.data.SeasonEpisodes
import com.perso.samatv.data.episodeNumber
import com.perso.samatv.data.SkipTimes
import com.perso.samatv.data.WatchEntry
import com.perso.samatv.download.DownloadInfo
import com.perso.samatv.download.MediaStream
import com.perso.samatv.download.downloadId
import com.perso.samatv.ui.goImmersive
import com.perso.samatv.ui.theme.SamaTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.lang.ref.WeakReference
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Plays an episode without the site's ads:
 *
 *  1. RESOLVING: load the Anime-Sama season page (hidden behind a black overlay) and drive its own
 *     episode / player pickers until its player iframe gets the video host's URL.
 *  2. SNIFFING: open that video host page directly (season page as Referer), muted and hidden, and
 *     watch its network requests for the stream (HLS .m3u8, or the <video>'s direct .mp4 URL).
 *  3. NATIVE: play that stream with ExoPlayer (quality choice, exact progress, remote-friendly).
 *     WEB: if no stream can be taken over, or ExoPlayer can't play it, keep the host's page and
 *     control its <video> through injected JS instead.
 *
 * Ads are kept out by dropping requests to ad hosts, refusing popups, and refusing cross-site
 * navigations (the classic "invisible overlay" redirect).
 *
 * A downloaded episode skips all that and plays from the device (see Downloads). On a phone or a
 * tablet, Home puts the video in a picture-in-picture window.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class PlayerActivity : ComponentActivity() {

    private enum class Phase { LOADING, RESOLVING, SNIFFING, NATIVE, WEB }

    private class MediaCandidate(val url: String, val headers: Map<String, String>)

    private class VideoQuality(val group: TrackGroup, val index: Int, val height: Int)

    private val ui = PlayerUiState()

    private lateinit var root: FrameLayout
    private lateinit var webView: WebView
    private lateinit var playerView: PlayerView
    private lateinit var overlayView: ComposeView
    private var exoPlayer: ExoPlayer? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private lateinit var request: PlayRequest
    private var episodes: SeasonEpisodes? = null
    private var episodeIndex = 0
    private var playerIndex = 0
    private var resumeAt = 0.0

    @Volatile private var phase = Phase.LOADING
    /** Host of the page we deliberately opened; navigations away from it are blocked. */
    @Volatile private var navigationHost: String? = null
    /** Current main-frame URL: the Referer of the streams it requests. */
    @Volatile private var pageUrl: String? = null
    @Volatile private var hlsCandidate: MediaCandidate? = null
    @Volatile private var videoSrcCandidate: MediaCandidate? = null
    private var embedUrl: String? = null
    private var embedReferer: String? = null
    /** The user asked for the web player for this episode. */
    private var forceWeb = false
    /** When the host page's own <video> started playing (muted) while we were sniffing. */
    private var webVideoStartedAt = 0L
    private var playing = false
    /** The video reached its end (players report "paused" from then on). */
    private var ended = false
    private var nativeRetried = false
    private var position = 0.0
    private var duration = 0.0
    private var lastSavedAt = 0L
    private var qualities: List<VideoQuality> = emptyList()
    private var qualityApplied = false
    /** Opening / ending times of the current episode (AniSkip), once looked up. */
    private var skipTimes: SkipTimes? = null
    private var skipLookupStarted = false
    private var introSkipped = false
    /** The user chose to watch the credits: no "next episode" popup until the video ends. */
    private var creditsDismissed = false

    /** The next episode's stream, found in the background while this one played (see [prefetchNext]). */
    private class Prefetched(
        val episodeIndex: Int,
        val playerIndex: Int,
        val embedUrl: String,
        val referer: String,
        val stream: MediaCandidate,
        val foundAt: Long,
    )
    private var prefetched: Prefetched? = null
    /** Pictures and titles of the season's episodes, for the loading screen. */
    private var episodeArt: Map<Int, EpisodeArt> = emptyMap()
    private var prefetchJob: Job? = null
    private var nextPrefetchRequested = false
    /** Playing a downloaded episode, from the device. */
    private var offline = false
    /** The next episode is downloaded: nothing to look for in advance. */
    private var nextDownloaded = false
    /** The stream playing now (from the network), for "Télécharger l'épisode". */
    private var currentStream: MediaCandidate? = null
    /** Last picture-in-picture setup given to the system (see [syncPip]). */
    private var pipKey: String? = null
    /** What Android shows of the playback: media session and notification (see [syncSession]). */
    private lateinit var session: EpisodeSession
    private var sessionPositionMs = 0L
    private var sessionPositionAt = 0L
    private var sessionMoving = false
    /** True while the hidden WebView looks for the next episode's stream. */
    @Volatile private var prefetching = false
    /** The host page just asked for: streams seen before it starts belong to the season page's own iframe. */
    @Volatile private var expectedEmbed: String? = null

    private var resolveJob: Job? = null
    private var watchdogJob: Job? = null
    private var progressJob: Job? = null
    private var hideControlsJob: Job? = null
    private var upNextJob: Job? = null
    private var toastJob: Job? = null

    private val playerPrefs by lazy { getSharedPreferences("player", MODE_PRIVATE) }

    private val actions = object : PlayerActions {
        override fun togglePlayPause() = togglePlayback()

        override fun seekBy(seconds: Double) = seek(seconds)

        override fun seekTo(seconds: Double) = seekAbsolute(seconds)

        override fun toggleControls() {
            if (ui.controlsVisible) ui.controlsVisible = false else showControls()
        }

        override fun openMenu() = this@PlayerActivity.openMenu()

        override fun selectQuality(index: Int) {
            closeMenu()
            applyQuality(index, remember = true)
        }

        override fun selectPlayer(index: Int) {
            closeMenu()
            if (playing) resumeAt = position
            playerIndex = index
            startEpisode()
        }

        override fun useWebPlayer() {
            closeMenu()
            if (playing) resumeAt = position
            forceWeb = true
            switchToWeb(reload = true)
        }

        override fun nextEpisode() = jumpTo(episodeIndex + 1)

        override fun previousEpisode() = jumpTo(episodeIndex - 1)

        override fun skipIntro() {
            val intro = skipTimes?.intro
            introSkipped = true
            ui.skipIntroLabel = null
            if (intro != null) seekAbsolute(intro.end) else seek(FALLBACK_INTRO_SEC)
        }

        override fun playNextNow() = jumpTo(episodeIndex + 1)

        override fun cancelUpNext() {
            upNextJob?.cancel()
            creditsDismissed = true
            ui.upNextIn = null
            ui.upNextLabel = null
            showControls()
        }

        override fun reload() {
            closeMenu()
            if (playing) resumeAt = position
            if (episodes == null) loadSeason() else startEpisode()
        }

        override fun tapScreen() {
            closeMenu()
            tapCenter()
        }

        override fun toggleBackground() {
            ui.hideBackground = !ui.hideBackground
        }

        override fun quit() = finish()

        override fun enterPip() = this@PlayerActivity.enterPip()

        override fun download() = downloadCurrent()
    }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getStringExtra(EXTRA_PIP_COMMAND)) {
                PIP_TOGGLE -> togglePlayback()
                PIP_NEXT -> if (ui.hasNext) jumpTo(episodeIndex + 1)
                PIP_PREVIOUS -> if (ui.hasPrevious) jumpTo(episodeIndex - 1)
            }
            syncPip()
        }
    }

    private val sessionControls = object : EpisodeSession.Controls {
        override fun play() {
            if (playing && ui.paused) togglePlayback()
        }

        override fun pause() {
            if (playing && !ui.paused) togglePlayback()
        }

        override fun seekTo(positionMs: Long) = seekAbsolute(positionMs / 1000.0)

        override fun next() {
            if (ui.hasNext) jumpTo(episodeIndex + 1)
        }

        override fun previous() {
            if (ui.hasPrevious) jumpTo(episodeIndex - 1)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying && phase == Phase.NATIVE && !playing) onPlaybackStarted()
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED && phase == Phase.NATIVE) onEnded()
        }

        override fun onPlayerError(error: PlaybackException) {
            if (phase != Phase.NATIVE) return
            if (offline) {
                if (!nativeRetried) {
                    nativeRetried = true
                    exoPlayer?.prepare()
                    return
                }
                showError("L'épisode téléchargé ne se lit pas (${error.errorCodeName}). Supprimez-le puis téléchargez-le à nouveau.")
                return
            }
            if (playing && !nativeRetried) {
                // Network hiccup mid-episode: retry once from where we are.
                nativeRetried = true
                exoPlayer?.prepare()
                return
            }
            if (playing) resumeAt = position
            showToast("Lecteur natif indisponible (${error.errorCodeName}) : lecteur web")
            switchToWeb(reload = true)
        }

        override fun onTracksChanged(tracks: Tracks) = updateQualities(tracks)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        request = PlayRequest.from(intent) ?: run {
            finish()
            return
        }
        // One player at a time: a new episode replaces the one left in picture-in-picture.
        current?.get()?.takeIf { it !== this && !it.isFinishing }?.finish()
        current = WeakReference(this)
        ui.pipAvailable = pipSupported
        ContextCompat.registerReceiver(this, pipReceiver, IntentFilter(ACTION_PIP), ContextCompat.RECEIVER_NOT_EXPORTED)
        session = EpisodeSession(this, sessionControls)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        goImmersive()
        episodeIndex = request.episodeIndex
        resumeAt = request.startSec
        ui.title = request.title
        ui.subtitle = request.seasonName
        ui.episodeTag = request.seasonName.uppercase()
        ui.backdropUrl = showBackdrop()

        webView = WebView(this).also(::configureWebView)
        playerView = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShutterBackgroundColor(Color.BLACK)
            isFocusable = false
            isVisible = false
        }
        overlayView = ComposeView(this).apply {
            setContent { SamaTheme { PlayerOverlay(ui, actions) } }
        }
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(webView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(playerView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(overlayView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        setContentView(root)
        // Phones: the back gesture doesn't go through dispatchKeyEvent.
        onBackPressedDispatcher.addCallback(this) { onBack() }
        loadSeason()
    }

    override fun onPause() {
        saveProgress()
        Services.sync.flush()
        // Going to (or in) picture-in-picture: paused, but still on screen. onStop pauses otherwise.
        val toPip = isInPictureInPictureMode || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && autoPip())
        if (!toPip) pausePlayback()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        pausePlayback()
    }

    private fun pausePlayback() {
        exoPlayer?.pause()
        if (::webView.isInitialized) webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) webView.onResume()
    }

    override fun onDestroy() {
        if (current?.get() === this) current = null
        runCatching { unregisterReceiver(pipReceiver) }
        if (::session.isInitialized) session.release()
        cancelPrefetch()
        resolveJob?.cancel()
        watchdogJob?.cancel()
        progressJob?.cancel()
        exoPlayer?.release()
        exoPlayer = null
        if (::webView.isInitialized) {
            root.removeAllViews()
            webView.destroy()
        }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- flow

    private fun loadSeason() {
        phase = Phase.LOADING
        ui.error = null
        ui.status = "Chargement des épisodes…"
        lifecycleScope.launch {
            // The episode list saved with the season's downloads: enough to play them offline.
            val saved = Services.downloads.offlineSeason(request.slug, request.seasonPath)
            val downloaded = Services.downloads.completed(request.slug, request.seasonPath, episodeIndex) != null
            val eps = if (saved != null && (downloaded || !isOnline())) {
                saved
            } else try {
                Services.repo.episodes(request.slug, request.seasonPath)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                saved ?: run {
                    showError("Erreur réseau : ${e.message}")
                    return@launch
                }
            }
            if (eps == null || eps.labels.isEmpty()) {
                showError("Épisodes indisponibles pour cette saison.")
                return@launch
            }
            episodes = eps
            ui.players = eps.players
            if (episodeIndex > eps.labels.lastIndex) {
                // "Épisode suivant" after the season's last episode: it isn't out yet.
                leave("Pas encore d'épisode suivant")
                return@launch
            }
            startEpisode()
            if (eps === saved && isOnline()) refreshEpisodeList()
            episodeArt = runCatching {
                Services.episodeArt.find(request.title, request.slug, request.seasonPath, eps.labels)
            }.getOrDefault(emptyMap())
            updateEpisodeHeader()
        }
    }

    /** Playing from the saved list: the site may have newer episodes for "Épisode suivant". */
    private fun refreshEpisodeList() {
        lifecycleScope.launch {
            val fresh = runCatching { Services.repo.episodes(request.slug, request.seasonPath) }.getOrNull() ?: return@launch
            val known = episodes ?: return@launch
            if (fresh.labels.size < known.labels.size) return@launch
            episodes = fresh
            ui.players = fresh.players
            ui.hasNext = episodeIndex < fresh.labels.lastIndex
        }
    }

    private fun isOnline(): Boolean {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return true
        val network = manager.activeNetwork ?: return false
        return manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    /** The show's large artwork (1280×720), sharper than the card picture in [PlayRequest.imageUrl]. */
    private fun showBackdrop() = "https://raw.githubusercontent.com/Anime-Sama/IMG/img/contenu/${request.slug}.jpg"

    private fun updateEpisodeHeader() {
        val eps = episodes ?: return
        val label = eps.labels[episodeIndex]
        val art = episodeNumber(label)?.let(episodeArt::get)
        ui.episodeTag = "${request.seasonName} · $label".uppercase()
        ui.episodeTitle = art?.title
        ui.backdropUrl = art?.imageUrl ?: showBackdrop()
    }

    private fun jumpTo(index: Int) {
        closeMenu()
        val eps = episodes ?: return
        if (index !in eps.labels.indices) return
        saveProgress()
        episodeIndex = index
        resumeAt = 0.0
        forceWeb = false
        startEpisode()
    }

    private fun startEpisode() {
        val eps = episodes ?: return
        cancelPrefetch()
        resolveJob?.cancel()
        watchdogJob?.cancel()
        upNextJob?.cancel()
        stopNative()
        episodeIndex = episodeIndex.coerceIn(0, eps.labels.lastIndex)
        playerIndex = playerIndex.coerceIn(0, maxOf(0, eps.players.lastIndex))
        val ready = prefetched?.takeIf {
            it.episodeIndex == episodeIndex && it.playerIndex == playerIndex && !forceWeb &&
                SystemClock.elapsedRealtime() - it.foundAt < PREFETCH_MAX_AGE_MS
        }
        prefetched = null
        nextPrefetchRequested = false
        playing = false
        ended = false
        position = 0.0
        duration = 0.0
        skipTimes = null
        skipLookupStarted = false
        introSkipped = false
        creditsDismissed = false
        ui.skipIntroLabel = null

        ui.subtitle = "${request.seasonName} · ${eps.labels[episodeIndex]}"
        updateEpisodeHeader()
        ui.playerIndex = playerIndex
        nextDownloaded = Services.downloads.completed(request.slug, request.seasonPath, episodeIndex + 1) != null
        // Without the network, only a downloaded episode can come next.
        ui.hasNext = episodeIndex < eps.labels.lastIndex && (nextDownloaded || isOnline())
        ui.hasPrevious = episodeIndex > 0
        ui.position = 0.0
        ui.duration = 0.0
        ui.upNextIn = null
        ui.upNextLabel = null
        ui.error = null
        ui.status = "Ouverture de la page de l'épisode…"
        ui.hideBackground = true
        offline = false
        ui.offline = false
        ui.canDownload = false
        currentStream = null

        val download = if (forceWeb) null else Services.downloads.completed(request.slug, request.seasonPath, episodeIndex)
        if (download != null) {
            Log.i(TAG, "Episode ${episodeIndex + 1}: playing its download")
            startOffline(download)
            return
        }
        if (!isOnline()) {
            showError("Pas de connexion, et cet épisode n'est pas téléchargé.")
            return
        }

        syncSession()
        if (ready != null) {
            // Found while the previous episode played: skip the pages, start the stream now.
            Log.i(TAG, "Episode ${episodeIndex + 1}: using the stream found in advance")
            embedUrl = ready.embedUrl
            embedReferer = ready.referer
            startNative(ready.stream)
            return
        }

        phase = Phase.RESOLVING
        navigationHost = Uri.parse(eps.seasonUrl).host
        webView.loadUrl(eps.seasonUrl)
        resolveJob = lifecycleScope.launch { resolveEmbed(eps.seasonUrl) }
    }

    private suspend fun resolveEmbed(seasonUrl: String) {
        val embed = resolveEmbedUrl(episodeIndex, playerIndex) { ui.status = "Récupération de la vidéo…" }
        if (embed != null) openEmbed(embed, seasonUrl) else showError("Le lecteur n'a pas répondu. Essayez-en un autre.")
    }

    /** Drives the season page loaded in the WebView until its player iframe has the video host's URL. */
    private suspend fun resolveEmbedUrl(episode: Int, player: Int, onSelected: () -> Unit = {}): String? {
        val deadline = SystemClock.elapsedRealtime() + RESOLVE_TIMEOUT_MS
        var candidate: String? = null
        while (SystemClock.elapsedRealtime() < deadline) {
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
     * While the native player plays, the WebView is free: use it to find the next episode's stream
     * now (muted, hidden), so "Épisode suivant" can start it without the slow page steps.
     */
    private fun prefetchNext() {
        val eps = episodes ?: return
        nextPrefetchRequested = true
        val target = episodeIndex + 1
        val player = playerIndex
        prefetchJob = lifecycleScope.launch {
            prefetching = true
            Log.i(TAG, "Episode ${target + 1}: looking for its stream in advance")
            try {
                hlsCandidate = null
                videoSrcCandidate = null
                navigationHost = Uri.parse(eps.seasonUrl).host
                webView.loadUrl(eps.seasonUrl)
                val embed = resolveEmbedUrl(target, player) ?: return@launch
                navigationHost = Uri.parse(embed).host
                expectedEmbed = embed
                webView.loadUrl(embed, mapOf("Referer" to eps.seasonUrl))
                val deadline = SystemClock.elapsedRealtime() + PREFETCH_SNIFF_TIMEOUT_MS
                var nextTap = SystemClock.elapsedRealtime() + 5_000
                var stream: MediaCandidate? = null
                while (stream == null && SystemClock.elapsedRealtime() < deadline) {
                    delay(POLL_MS)
                    stream = hlsCandidate ?: videoSrcCandidate
                    if (stream == null && SystemClock.elapsedRealtime() > nextTap) {
                        nextTap += 4_000
                        webView.evaluateJavascript(PlayerScripts.mute(true) + PlayerScripts.controller(0.0), null)
                        tap(webView)
                    }
                }
                if (stream == null || !streamAnswers(stream)) {
                    Log.i(TAG, "Episode ${target + 1}: no usable stream found in advance")
                    return@launch
                }
                prefetched = Prefetched(target, player, embed, eps.seasonUrl, stream, SystemClock.elapsedRealtime())
                Log.i(TAG, "Episode ${target + 1}: stream ready in advance")
            } finally {
                prefetching = false
                // Close the hidden page, unless the WebView has been taken back meanwhile.
                if (phase == Phase.NATIVE) {
                    webView.stopLoading()
                    webView.loadUrl("about:blank")
                }
            }
        }
    }

    private fun cancelPrefetch() {
        prefetchJob?.cancel()
        prefetchJob = null
        prefetching = false
    }

    /** Checks the stream still answers (links expire) and warms up the connection to its server. */
    private suspend fun streamAnswers(stream: MediaCandidate): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder()
                .url(stream.url)
                .apply { stream.headers.forEach { (name, value) -> header(name, value) } }
                .apply { if (!isHls(stream.url)) header("Range", "bytes=0-0") }
                .build()
            mediaClient.newCall(request).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    private fun openEmbed(url: String, referer: String) {
        embedUrl = url
        embedReferer = referer
        hlsCandidate = null
        videoSrcCandidate = null
        webVideoStartedAt = 0L
        phase = if (forceWeb) Phase.WEB else Phase.SNIFFING
        ui.native = false
        ui.status = "Chargement de la vidéo…"
        navigationHost = Uri.parse(url).host
        expectedEmbed = url
        webView.loadUrl(url, mapOf("Referer" to referer))
        watchdogJob?.cancel()
        watchdogJob = lifecycleScope.launch { watchEmbed(url) }
    }

    /**
     * While the host page is open: hand the stream to the native player as soon as one shows up,
     * else keep the page's own <video> going: inject the controller, open a nested player iframe
     * directly, and click the middle of the screen for players that wait for a click.
     */
    private suspend fun watchEmbed(url: String) {
        var stageStart = SystemClock.elapsedRealtime()
        var hops = 0
        var taps = 0
        while (phase == Phase.SNIFFING || (phase == Phase.WEB && !playing)) {
            // Look for the stream often; poke the page about once a second.
            repeat(3) {
                delay(POLL_MS)
                if (phase == Phase.SNIFFING) (hlsCandidate ?: videoSrcCandidate)?.let {
                    startNative(it)
                    return
                }
            }
            if (phase == Phase.SNIFFING) {
                val stream = hlsCandidate ?: videoSrcCandidate
                if (stream != null) {
                    startNative(stream)
                    return
                }
                // The page plays a video but we saw no stream we can take over: stay on the web player.
                if (webVideoStartedAt > 0 && SystemClock.elapsedRealtime() - webVideoStartedAt > 4_000) {
                    switchToWeb(reload = false)
                }
            }
            if (phase != Phase.SNIFFING && phase != Phase.WEB) return
            if (phase == Phase.WEB && playing) return
            webView.evaluateJavascript(PlayerScripts.mute(phase == Phase.SNIFFING) + PlayerScripts.controller(resumeAt), null)
            val elapsed = SystemClock.elapsedRealtime() - stageStart
            val probe = evaluate(PlayerScripts.PROBE).orEmpty()
            when {
                probe.startsWith("iframe:") && elapsed > 4_000 && hops < MAX_IFRAME_HOPS -> {
                    hops++
                    taps = 0
                    stageStart = SystemClock.elapsedRealtime()
                    val next = probe.removePrefix("iframe:")
                    val referer = webView.url ?: url
                    navigationHost = Uri.parse(next).host
                    webView.loadUrl(next, mapOf("Referer" to referer))
                }
                elapsed > PLAYBACK_TIMEOUT_MS -> {
                    showError("La vidéo ne démarre pas. Essayez un autre lecteur.")
                    return
                }
                probe != "playing" && taps < MAX_TAPS && elapsed > 5_000 + taps * 3_000L -> {
                    taps++
                    tapCenter()
                }
            }
        }
    }

    private fun startNative(stream: MediaCandidate) {
        val dataSource = OkHttpDataSource.Factory(mediaClient)
            .setUserAgent(Http.USER_AGENT)
            .setDefaultRequestProperties(stream.headers)
        val item = MediaItem.Builder()
            .setUri(stream.url)
            .apply { if (isHls(stream.url)) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .build()
        currentStream = stream
        playSource(DefaultMediaSourceFactory(dataSource).createMediaSource(item), fromDevice = false)
    }

    /** A downloaded episode: straight from the device, no page to open. */
    private fun startOffline(download: Download) {
        currentStream = null
        playSource(Services.downloads.mediaSource(download), fromDevice = true)
    }

    private fun playSource(source: MediaSource, fromDevice: Boolean) {
        phase = Phase.NATIVE
        offline = fromDevice
        ui.offline = fromDevice
        ui.canDownload = !Services.isTv && !fromDevice && currentStream != null &&
            Services.downloads.items.value.none { it.id == downloadId(request.slug, request.seasonPath, episodeIndex) }
        nativeRetried = false
        qualityApplied = false
        ui.native = true
        ui.status = "Chargement de la vidéo…"
        // Silence the host page; its cookies stay available to the native player.
        webView.stopLoading()
        webView.loadUrl("about:blank")

        val player = exoPlayer ?: ExoPlayer.Builder(this)
            // Takes the audio focus (other apps' music pauses, a call pauses the episode) and pauses
            // when headphones are unplugged; keeps the Wi-Fi awake in picture-in-picture.
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build().also {
            it.addListener(playerListener)
            exoPlayer = it
            playerView.player = it
        }
        player.setMediaSource(source, (resumeAt * 1000).toLong())
        player.prepare()
        player.playWhenReady = true
        playerView.isVisible = true

        progressJob?.cancel()
        progressJob = lifecycleScope.launch {
            while (phase == Phase.NATIVE) {
                val p = exoPlayer ?: break
                position = p.currentPosition / 1000.0
                duration = p.duration.takeIf { it > 0 }?.let { it / 1000.0 } ?: 0.0
                ui.position = position
                ui.duration = duration
                ui.paused = !p.playWhenReady || p.playbackState == Player.STATE_ENDED
                ui.currentQuality = p.videoFormat?.height?.takeIf { it > 0 }?.let { "${it}p" }
                onPosition()
                syncPip()
                if (playing && SystemClock.elapsedRealtime() - lastSavedAt > SAVE_EVERY_MS) saveProgress()
                delay(500)
            }
        }
    }

    private fun stopNative() {
        progressJob?.cancel()
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
        if (::playerView.isInitialized) playerView.isVisible = false
        ui.native = false
        ui.qualities = emptyList()
        ui.qualityIndex = -1
        ui.currentQuality = null
        qualities = emptyList()
    }

    /** Falls back to the host's own web player, reloading its page if it was closed. */
    private fun switchToWeb(reload: Boolean) {
        cancelPrefetch()
        stopNative()
        phase = Phase.WEB
        playing = false
        webView.evaluateJavascript(PlayerScripts.mute(false), null)
        if (!reload) return
        val url = embedUrl ?: return startEpisode()
        ui.status = "Chargement du lecteur web…"
        ui.hideBackground = true
        navigationHost = Uri.parse(url).host
        webView.loadUrl(url, mapOf("Referer" to (embedReferer ?: url)))
        watchdogJob?.cancel()
        watchdogJob = lifecycleScope.launch { watchEmbed(url) }
    }

    private fun onPlaybackStarted() {
        playing = true
        ui.status = null
        ui.error = null
        ui.hideBackground = false
        if (ui.menuOpen) closeMenu()
        showControls()
        if (resumeAt > 5) showToast("Reprise à ${formatTime(resumeAt)}")
        syncPip()
    }

    /** Progress reported by the web player's controller. */
    private fun onWebProgress(current: Double, total: Double, paused: Boolean) {
        if (phase == Phase.SNIFFING) {
            if (current > 0.5 && !paused && webVideoStartedAt == 0L) webVideoStartedAt = SystemClock.elapsedRealtime()
            return
        }
        if (phase != Phase.WEB) return
        position = current
        duration = total
        ui.position = current
        ui.duration = total
        ui.paused = paused
        if (!playing && current > 0.5 && !paused) onPlaybackStarted()
        onPosition()
        syncPip()
        if (playing && SystemClock.elapsedRealtime() - lastSavedAt > SAVE_EVERY_MS) saveProgress()
    }

    private fun onWebVideoSource(url: String) {
        if ((phase != Phase.SNIFFING && !prefetching) || videoSrcCandidate != null) return
        videoSrcCandidate = MediaCandidate(url, mediaHeaders(emptyMap()))
    }

    /** Shows "Passer l'intro" during the opening and the "next episode" popup at the credits. */
    private fun onPosition() {
        if (!playing || duration < MIN_EPISODE_SEC) return
        if (!skipLookupStarted) lookupSkipTimes()
        val times = skipTimes
        val intro = times?.intro
        ui.skipIntroLabel = when {
            introSkipped -> null
            intro != null -> "Passer l'intro".takeIf { position >= intro.start - 1 && position < intro.end - 3 }
            // Nothing known about this episode: offer a plain jump during the first minutes.
            times == null || !times.found -> "Passer l'intro (+${FALLBACK_INTRO_SEC.toInt()} s)".takeIf { position in 10.0..FALLBACK_INTRO_WINDOW_SEC }
            else -> null
        }
        if (phase == Phase.NATIVE && ui.hasNext && !nextDownloaded && !nextPrefetchRequested && duration - position < PREFETCH_BEFORE_END_SEC) {
            prefetchNext()
        }
        val creditsStart = times?.credits?.start?.takeIf { it > duration / 2 } ?: (duration - FALLBACK_CREDITS_SEC)
        when {
            position >= creditsStart && ui.hasNext && !creditsDismissed && ui.upNextIn == null -> startUpNext()
            // Went back before the credits: put the popup away.
            position < creditsStart - 2 && ui.upNextIn != null -> {
                upNextJob?.cancel()
                ui.upNextIn = null
                ui.upNextLabel = null
            }
        }
    }

    private fun lookupSkipTimes() {
        val eps = episodes ?: return
        skipLookupStarted = true
        val index = episodeIndex
        val length = duration
        lifecycleScope.launch {
            val found = runCatching {
                Services.skipTimes.find(request.title, request.slug, request.seasonPath, eps.labels[index], length)
            }.getOrNull()
            if (index == episodeIndex) skipTimes = found ?: SkipTimes(null, null, found = false)
        }
    }

    private fun startUpNext() {
        val eps = episodes ?: return
        if (!ui.hasNext) return
        ui.upNextLabel = eps.labels[episodeIndex + 1]
        upNextJob?.cancel()
        upNextJob = lifecycleScope.launch {
            var seconds = UP_NEXT_MAX
            while (seconds > 0) {
                ui.upNextIn = seconds
                delay(1000)
                // An ended video counts as paused, but nothing is left to wait for.
                if (!ui.paused || ended) seconds--
            }
            jumpTo(episodeIndex + 1)
        }
    }

    private fun onEnded() {
        // Short videos are pre-roll ads or intros, not the episode.
        if (duration < MIN_EPISODE_SEC) return
        position = duration
        saveProgress()
        ended = true
        syncSession()
        if (!ui.hasNext) {
            val lastOfSeason = episodeIndex >= (episodes?.labels?.lastIndex ?: 0)
            leave(if (lastOfSeason) "Fin de la saison" else "Épisode suivant non téléchargé")
            return
        }
        if (ui.upNextIn == null) startUpNext()
    }

    /** Nothing more to play: back to the screen the player was opened from. */
    private fun leave(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
        finish()
    }

    private fun saveProgress() {
        val eps = episodes ?: return
        if (!playing || duration < MIN_EPISODE_SEC) return
        lastSavedAt = SystemClock.elapsedRealtime()
        Services.library.saveProgress(
            WatchEntry(
                slug = request.slug,
                title = request.title,
                imageUrl = request.imageUrl,
                seasonName = request.seasonName,
                seasonPath = request.seasonPath,
                episodeIndex = episodeIndex,
                episodeLabel = eps.labels[episodeIndex],
                positionSec = position,
                durationSec = duration,
                updatedAt = System.currentTimeMillis(),
            )
        )
    }

    private fun showError(message: String) {
        resolveJob?.cancel()
        watchdogJob?.cancel()
        ui.status = null
        ui.error = message
        openMenu()
        syncSession()
    }

    private fun showToast(message: String) {
        ui.toast = message
        toastJob?.cancel()
        toastJob = lifecycleScope.launch {
            delay(3_500)
            ui.toast = null
        }
    }

    // ---------------------------------------------------------------- quality (native player)

    private fun updateQualities(tracks: Tracks) {
        qualities = tracks.groups
            .filter { it.type == C.TRACK_TYPE_VIDEO }
            .flatMap { group ->
                (0 until group.length)
                    .filter { group.isTrackSupported(it) }
                    .map { VideoQuality(group.mediaTrackGroup, it, group.getTrackFormat(it).height) }
            }
            .filter { it.height > 0 }
            .sortedByDescending { it.height }
            .distinctBy { it.height }
        ui.qualities = qualities.map { "${it.height}p" }
        if (!qualityApplied && qualities.isNotEmpty()) {
            qualityApplied = true
            // Reuse the quality picked last time: the closest one at or below it.
            val preferred = playerPrefs.getInt(KEY_MAX_HEIGHT, 0)
            val index = if (preferred <= 0) -1 else qualities.indexOfFirst { it.height <= preferred }.takeIf { it >= 0 } ?: qualities.lastIndex
            applyQuality(index, remember = false)
        }
    }

    /** [index] in the qualities list, or -1 for automatic (adaptive). */
    private fun applyQuality(index: Int, remember: Boolean) {
        val player = exoPlayer ?: return
        val quality = qualities.getOrNull(index)
        val builder = player.trackSelectionParameters.buildUpon()
        if (quality == null) {
            builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        } else {
            builder.setOverrideForType(TrackSelectionOverride(quality.group, quality.index))
        }
        player.trackSelectionParameters = builder.build()
        ui.qualityIndex = if (quality == null) -1 else index
        if (remember) {
            playerPrefs.edit().putInt(KEY_MAX_HEIGHT, quality?.height ?: 0).apply()
            Services.sync.onQualityChanged(quality?.height ?: 0)
            showToast(if (quality == null) "Qualité automatique" else "Qualité ${quality.height}p")
        }
    }

    // ---------------------------------------------------------------- downloads

    /** "Télécharger l'épisode": saves the stream playing now. */
    private fun downloadCurrent() {
        closeMenu()
        val eps = episodes ?: return
        val stream = currentStream ?: return
        val info = DownloadInfo(
            request.slug, request.title, request.imageUrl, request.seasonName, request.seasonPath,
            episodeIndex, eps.labels[episodeIndex], labels = eps.labels, players = eps.players,
        )
        ui.canDownload = false
        Services.appScope.launch(Dispatchers.Main) {
            try {
                Services.downloads.start(Services.downloads.buildRequest(info, MediaStream(stream.url, stream.headers)))
                showToast("Téléchargement lancé")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The download screen will look for the video again.
                Services.downloads.request(listOf(info))
                showToast("Téléchargement ajouté")
            }
        }
    }

    // ---------------------------------------------------------------- media session

    /** Publishes the playback state to Android (lock screen, quick settings, headset buttons…). */
    private fun syncSession() {
        if (!::session.isInitialized) return
        val label = episodes?.labels?.getOrNull(episodeIndex)
        val failed = ui.error != null
        val playWhenReady = !failed && (!playing || !ui.paused)
        val buffering = !failed && (!playing || ui.status != null)
        val moving = playWhenReady && !buffering && !ended
        session.update(
            EpisodeSession.Snapshot(
                episodeKey = "${request.slug}/${request.seasonPath}/$episodeIndex",
                title = request.title,
                subtitle = listOfNotNull(request.seasonName.ifEmpty { null }, label, ui.episodeTitle).joinToString(" · "),
                artworkUrl = ui.backdropUrl,
                playing = playWhenReady,
                buffering = buffering,
                ended = ended,
                positionMs = sessionPosition(moving),
                durationMs = (duration * 1000).toLong(),
                hasNext = ui.hasNext,
                hasPrevious = ui.hasPrevious,
            )
        )
        lifecycleScope.launch { runCatching { session.loadArtwork(ui.backdropUrl) } }
    }

    /** The session extrapolates the position: only correct it when it drifts (seek, buffering…). */
    private fun sessionPosition(moving: Boolean): Long {
        val actual = (position * 1000).toLong()
        val now = SystemClock.elapsedRealtime()
        val expected = sessionPositionMs + if (sessionMoving) now - sessionPositionAt else 0
        if (moving != sessionMoving || abs(actual - expected) > 2_000) {
            sessionPositionMs = actual
            sessionPositionAt = now
            sessionMoving = moving
        }
        return sessionPositionMs
    }

    // ---------------------------------------------------------------- picture-in-picture

    private val pipSupported by lazy {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    /** On a TV, Home goes home: the small window is only offered from the menu there. */
    private val isTv by lazy {
        (getSystemService(UI_MODE_SERVICE) as UiModeManager).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
    }

    /** Leaving the app while a video plays puts it in picture-in-picture. */
    private fun autoPip() = pipSupported && !isTv && playing && !ended && (phase == Phase.NATIVE || phase == Phase.WEB)

    private fun enterPip() {
        closeMenu()
        if (!pipSupported || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching { enterPictureInPictureMode(pipParams()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ enters by itself (setAutoEnterEnabled, see pipParams).
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && autoPip()) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        ui.pip = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            ui.menuOpen = false
            ui.controlsVisible = false
        } else if (lifecycle.currentState == Lifecycle.State.CREATED) {
            // The small window was closed (not expanded): the activity is already stopped.
            finish()
        } else {
            goImmersive()
        }
    }

    /** Keeps the system's picture-in-picture setup (buttons, shape, auto-enter) in step with playback. */
    private fun syncPip() {
        syncSession()
        if (!pipSupported || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val size = exoPlayer?.videoSize?.takeIf { phase == Phase.NATIVE }
        val key = "${autoPip()}|${ui.paused}|${ui.hasNext}|${size?.width}x${size?.height}"
        if (key == pipKey) return
        pipKey = key
        runCatching { setPictureInPictureParams(pipParams()) }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun pipParams(): PictureInPictureParams {
        val size = exoPlayer?.videoSize?.takeIf { phase == Phase.NATIVE && it.width > 0 && it.height > 0 }
        val ratio = (size?.let { it.width.toFloat() / it.height } ?: (16f / 9f)).coerceIn(1 / 2.39f, 2.39f)
        val actions = listOfNotNull(
            if (ui.paused) pipAction(android.R.drawable.ic_media_play, "Lecture", PIP_TOGGLE, 1)
            else pipAction(android.R.drawable.ic_media_pause, "Pause", PIP_TOGGLE, 1),
            if (ui.hasNext) pipAction(android.R.drawable.ic_media_next, "Épisode suivant", PIP_NEXT, 2) else null,
        )
        return PictureInPictureParams.Builder()
            .setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
            .setActions(actions)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setAutoEnterEnabled(autoPip())
                    setSeamlessResizeEnabled(true)
                }
            }
            .build()
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun pipAction(icon: Int, title: String, command: String, requestCode: Int): RemoteAction {
        val intent = Intent(ACTION_PIP).setPackage(packageName).putExtra(EXTRA_PIP_COMMAND, command)
        val pending = PendingIntent.getBroadcast(this, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return RemoteAction(Icon.createWithResource(this, icon), title, title, pending)
    }

    // ---------------------------------------------------------------- remote control

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (ui.menuOpen) {
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU) {
                if (event.action == KeyEvent.ACTION_UP) closeMenu()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (code !in HANDLED_KEYS) return super.dispatchKeyEvent(event)
        if (code == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) onBack()
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return true

        if (ui.upNextIn != null && code in CONFIRM_KEYS) {
            actions.playNextNow()
            return true
        }
        if (ui.skipIntroLabel != null && code in CONFIRM_KEYS) {
            actions.skipIntro()
            return true
        }
        when (code) {
            in CONFIRM_KEYS, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ->
                if (playing) togglePlayback() else if (event.repeatCount == 0) tapCenter()
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (ui.paused) togglePlayback()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> if (!ui.paused) togglePlayback()
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> seek(-seekStep(event))
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> seek(seekStep(event))
            KeyEvent.KEYCODE_DPAD_UP -> showControls()
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> openMenu()
            KeyEvent.KEYCODE_MEDIA_NEXT -> if (ui.hasNext) actions.nextEpisode()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (ui.hasPrevious) actions.previousEpisode()
        }
        return true
    }

    private fun onBack() {
        when {
            ui.menuOpen -> closeMenu()
            ui.upNextIn != null -> actions.cancelUpNext()
            else -> finish()
        }
    }

    private fun seekStep(event: KeyEvent) = if (event.repeatCount >= 6) 30.0 else 10.0

    private fun togglePlayback() {
        if (!playing) return
        when (phase) {
            Phase.NATIVE -> exoPlayer?.let { it.playWhenReady = !it.playWhenReady }
            Phase.WEB -> webView.evaluateJavascript(PlayerScripts.command("toggle"), null)
            else -> return
        }
        ui.paused = !ui.paused
        showControls()
        syncPip()
    }

    private fun seek(delta: Double) {
        if (!playing) return
        seekAbsolute(ui.position + delta)
    }

    private fun seekAbsolute(seconds: Double) {
        if (!playing) return
        val target = seconds.coerceIn(0.0, maxOf(0.0, ui.duration - 1))
        ended = false
        when (phase) {
            Phase.NATIVE -> exoPlayer?.seekTo((target * 1000).toLong())
            Phase.WEB -> webView.evaluateJavascript(PlayerScripts.command("seekTo", target), null)
            else -> return
        }
        ui.position = target
        position = target
        showControls()
        syncSession()
    }

    private fun showControls() {
        ui.controlsVisible = true
        hideControlsJob?.cancel()
        hideControlsJob = lifecycleScope.launch {
            delay(CONTROLS_TIMEOUT_MS)
            ui.controlsVisible = false
        }
    }

    private fun openMenu() {
        ui.menuOpen = true
        overlayView.requestFocus()
    }

    private fun closeMenu() {
        ui.menuOpen = false
        webView.requestFocus()
    }

    /** A synthetic touch in the middle of the web player: starts players that wait for a click. */
    private fun tapCenter() {
        if (phase == Phase.NATIVE) return
        tap(customView ?: webView)
    }

    private fun tap(target: View) {
        val x = target.width / 2f
        val y = target.height / 2f
        val downTime = SystemClock.uptimeMillis()
        for ((action, time) in listOf(MotionEvent.ACTION_DOWN to downTime, MotionEvent.ACTION_UP to downTime + 60)) {
            val event = MotionEvent.obtain(downTime, time, action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            target.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    // ---------------------------------------------------------------- WebView

    /** Runs [js] in the page; null if it doesn't answer in time (its renderer hangs or never started). */
    private suspend fun evaluate(js: String): String? = withTimeoutOrNull(EVALUATE_TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            webView.evaluateJavascript(js) { raw -> if (cont.isActive) cont.resume(decodeJsString(raw)) }
        }
    }

    private fun decodeJsString(raw: String?): String? =
        raw?.let { runCatching { Json.parseToJsonElement(it).jsonPrimitive.contentOrNull }.getOrNull() }

    /** Headers the stream must be fetched with: the ones the page used, else the page as Referer. */
    private fun mediaHeaders(requestHeaders: Map<String, String>): Map<String, String> {
        val headers = requestHeaders.filterKeys { it.equals("Referer", true) || it.equals("Origin", true) }.toMutableMap()
        if (headers.keys.none { it.equals("Referer", true) }) {
            (pageUrl ?: embedUrl)?.let { headers["Referer"] = it }
        }
        return headers
    }

    private inner class Bridge {
        @JavascriptInterface
        fun progress(current: Double, total: Double, paused: Boolean) {
            runOnUiThread { onWebProgress(current, total, paused) }
        }

        @JavascriptInterface
        fun source(url: String) {
            runOnUiThread { onWebVideoSource(url) }
        }

        @JavascriptInterface
        fun ended() {
            runOnUiThread { if (phase == Phase.WEB) onEnded() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(view: WebView) {
        view.setBackgroundColor(Color.BLACK)
        view.isFocusable = true
        with(view.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true) // window.open() then goes to onCreateWindow, which refuses it
            loadWithOverviewMode = true
            useWideViewPort = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = Http.USER_AGENT
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.addJavascriptInterface(Bridge(), "SamaBridge")
        view.webChromeClient = ChromeClient()
        view.webViewClient = Client()
    }

    private inner class Client : WebViewClient() {

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url
            if (Services.adBlocker.shouldBlock(url, Services.site.host)) {
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }
            // The first playlist the host page asks for is the master one, with all the qualities.
            if ((phase == Phase.SNIFFING || prefetching) && hlsCandidate == null && isHls(url.toString())) {
                hlsCandidate = MediaCandidate(url.toString(), mediaHeaders(request.requestHeaders))
            }
            return null
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame) return false
            val url = request.url
            if (url.scheme != "http" && url.scheme != "https") return true // intent://, market://…
            val host = url.host ?: return true
            if (Services.adBlocker.isAdHost(host)) return true
            val current = navigationHost ?: return false
            if (sameSite(host, current)) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && request.isRedirect) return false
            // A script or a click trying to take the page to another site: that's an ad.
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            pageUrl = url
            // The host page starts: anything caught so far came from the season page's preloaded player.
            if (expectedEmbed != null && url != "about:blank" && Uri.parse(url).host != Services.site.host) {
                expectedEmbed = null
                hlsCandidate = null
                videoSrcCandidate = null
            }
            // Follow server redirects (e.g. a host moving to a new domain).
            if (phase == Phase.SNIFFING || phase == Phase.WEB || prefetching) navigationHost = Uri.parse(url).host ?: navigationHost
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (phase == Phase.SNIFFING || phase == Phase.WEB) {
                view.evaluateJavascript(PlayerScripts.mute(phase == Phase.SNIFFING) + PlayerScripts.controller(resumeAt), null)
            } else if (prefetching && url != "about:blank") {
                view.evaluateJavascript(PlayerScripts.mute(true) + PlayerScripts.controller(0.0), null)
            }
        }

        @RequiresApi(Build.VERSION_CODES.O)
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            finish()
            return true
        }
    }

    private inner class ChromeClient : WebChromeClient() {

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean = false

        override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
            result.cancel()
            return true
        }

        override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
            result.cancel()
            return true
        }

        override fun onJsPrompt(view: WebView, url: String, message: String, defaultValue: String?, result: JsPromptResult): Boolean {
            result.cancel()
            return true
        }

        override fun onJsBeforeUnload(view: WebView, url: String, message: String, result: JsResult): Boolean {
            result.confirm()
            return true
        }

        /** Avoids the grey "play" placeholder WebView draws before a video starts. */
        override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            if (customView != null) {
                callback.onCustomViewHidden()
                return
            }
            customView = view
            customViewCallback = callback
            // Above the WebView and the native player, below the overlay.
            root.addView(view, root.indexOfChild(overlayView), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }

        override fun onHideCustomView() {
            customView?.let(root::removeView)
            customView = null
            customViewCallback = null
        }
    }

    internal companion object {
        const val TAG = "SamaPlayer"
        const val RESOLVE_TIMEOUT_MS = 30_000L
        /** How often the pages are checked while an episode loads. */
        const val POLL_MS = 400L
        /** Start finding the next episode's stream this long before the end of the current one. */
        const val PREFETCH_BEFORE_END_SEC = 240.0
        const val PREFETCH_SNIFF_TIMEOUT_MS = 25_000L
        /** Streaming links expire: a stream found in advance is only reused within this time. */
        const val PREFETCH_MAX_AGE_MS = 15 * 60_000L
        const val PLAYBACK_TIMEOUT_MS = 40_000L
        const val EVALUATE_TIMEOUT_MS = 5_000L
        const val SAVE_EVERY_MS = 10_000L
        const val CONTROLS_TIMEOUT_MS = 4_000L
        const val MIN_EPISODE_SEC = 120.0
        const val MAX_IFRAME_HOPS = 2
        const val MAX_TAPS = 3
        /** Without AniSkip data: jump length, and how long the "Passer l'intro" button stays. */
        const val FALLBACK_INTRO_SEC = 85.0
        const val FALLBACK_INTRO_WINDOW_SEC = 240.0
        /** Without AniSkip data: the credits are assumed to start this long before the end. */
        const val FALLBACK_CREDITS_SEC = 100.0
        const val KEY_MAX_HEIGHT = "max_height"

        /** Native player HTTP: same User-Agent and cookies as the WebView that found the stream. */
        val mediaClient get() = MediaHttp.client

        /** The player on screen (or in picture-in-picture). */
        var current: WeakReference<PlayerActivity>? = null

        const val ACTION_PIP = "com.perso.samatv.action.PIP"
        const val EXTRA_PIP_COMMAND = "command"
        const val PIP_TOGGLE = "toggle"
        const val PIP_NEXT = "next"
        const val PIP_PREVIOUS = "previous"

        val CONFIRM_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE,
        )

        val HANDLED_KEYS = CONFIRM_KEYS + setOf(
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        )

        fun isHls(url: String): Boolean = url.contains(".m3u8", ignoreCase = true)

        /** Same registrable domain, roughly: compares the last two labels. */
        fun sameSite(a: String, b: String): Boolean = a.split('.').takeLast(2) == b.split('.').takeLast(2)
    }
}
