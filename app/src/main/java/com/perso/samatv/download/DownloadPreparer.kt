package com.perso.samatv.download

import android.content.Context
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.WebView
import android.widget.FrameLayout
import com.perso.samatv.Services
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Finds the video of each requested download, one after the other, in [DownloadsService]. Its
 * WebView sits under the app's screens while they are shown ([FinderWindow]), else off-screen.
 */
class DownloadPreparer(private val context: Context) {

    private val downloads = Services.downloads
    private var finder: StreamFinder? = null
    private var job: Job? = null
    /** Per season, the player that worked last: tried first next time. */
    private val goodPlayer = mutableMapOf<String, Int>()

    fun start(scope: CoroutineScope) {
        job = scope.launch { run() }
    }

    fun release() {
        job?.cancel()
        job = null
        downloads.setPreparing(null)
        releaseFinder()
    }

    private suspend fun run() {
        while (true) {
            val next = downloads.pending.value.firstOrNull { it.error == null }
            if (next == null) {
                releaseFinder()
                downloads.pending.first { list -> list.any { it.error == null } }
                continue
            }
            // "Wi-Fi uniquement" on mobile data (or no network at all): wait.
            if (!downloads.networkAllowed()) {
                downloads.refreshWaiting()
                delay(15_000)
                continue
            }
            downloads.refreshWaiting()
            prepare(next.info)
        }
    }

    private suspend fun prepare(info: DownloadInfo) {
        val wanted = { downloads.isPending(info.id) }
        downloads.setPreparing(info.id)
        try {
            val eps = try {
                Services.repo.episodes(info.slug, info.seasonPath)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // No network (or the site is down): try again in a while.
                Log.i(TAG, "${info.id}: episode list unavailable (${e.message}), retrying later")
                delay(30_000)
                return
            }
            if (eps == null || info.episodeIndex !in eps.labels.indices) {
                downloads.fail(info.id, "épisode introuvable sur le site")
                return
            }
            val complete = info.copy(episodeLabel = eps.labels[info.episodeIndex], labels = eps.labels, players = eps.players)
            val season = "${info.slug}/${info.seasonPath}"
            val order = (listOfNotNull(goodPlayer[season]) + eps.players.indices).distinct()
            var unreachable = 0
            // 720p asked, but the host only has 1080p and 480p: try a couple of others for a real
            // 720p before settling for this 480p one.
            var fallback: Pair<Int, Downloads.Built>? = null
            var betterTries = 0
            for (player in order) {
                if (fallback != null && betterTries >= MAX_BETTER_TRIES) break
                if (!wanted()) return
                val finder = finder() ?: return
                val stream = finder.find(eps.seasonUrl, info.episodeIndex, player, wanted)
                if (finder.broken) {
                    // Its renderer crashed or never started: give the system a minute before the next
                    // one (Android stops restarting renderers that keep failing back to back).
                    Log.w(TAG, "${info.id}: page renderer unavailable, pausing before a new one")
                    releaseFinder()
                    delay(RENDERER_COOLDOWN_MS)
                }
                if (stream == null) {
                    Log.i(TAG, "${info.id}: no stream from player ${eps.players.getOrNull(player)}")
                    continue
                }
                val built = try {
                    downloads.buildRequest(complete, stream)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "${info.id}: stream from ${eps.players.getOrNull(player)} unusable: ${stream.url.take(120)}", e)
                    unreachable++
                    continue
                }
                if (!wanted()) return
                if (fallback != null) betterTries++
                val height = built.height
                if (downloads.maxHeight.value == 720 && height != null && height < 540) {
                    Log.i(TAG, "${info.id}: only ${height}p from ${eps.players.getOrNull(player)}, looking for 720p elsewhere")
                    if (fallback == null) fallback = player to built
                    continue
                }
                start(info, season, player, eps.players.getOrNull(player), built)
                return
            }
            fallback?.let { (player, built) ->
                if (!wanted()) return
                start(info, season, player, eps.players.getOrNull(player), built)
                return
            }
            if (wanted()) {
                downloads.fail(
                    info.id,
                    // Found, but their servers don't answer: blocked by the internet provider, typically.
                    if (unreachable > 0) "les serveurs vidéo ne répondent pas depuis ce réseau (bloqués ?)"
                    else "aucun lecteur n'a donné la vidéo",
                )
            }
        } finally {
            downloads.setPreparing(null)
        }
    }

    private fun start(info: DownloadInfo, season: String, player: Int, host: String?, built: Downloads.Built) {
        goodPlayer[season] = player
        Log.i(TAG, "${info.id}: downloading from $host (${built.height?.let { "${it}p" } ?: "MP4"})")
        downloads.start(built.request)
    }

    private fun finder(): StreamFinder? {
        finder?.let { return it }
        return runCatching { StreamFinder(context) }.getOrNull()?.also {
            FinderWindow.adopt(it.view)
            finder = it
        }
    }

    private fun releaseFinder() {
        val current = finder ?: return
        finder = null
        FinderWindow.release(current.view)
        current.destroy()
    }

    private companion object {
        const val TAG = "SamaDownloads"
        const val RENDERER_COOLDOWN_MS = 65_000L
        /** Other hosts tried for a real 720p when the first only has 1080p and 480p. */
        const val MAX_BETTER_TRIES = 2
    }
}

/**
 * Where the finder's WebView sits: under MainActivity's screens while they are shown (pages run
 * there exactly as in the player), else in no window at all, laid out at a TV-like size.
 */
object FinderWindow {
    private var container: FrameLayout? = null
    private var view: WebView? = null

    /** MainActivity is on screen. */
    fun attach(container: FrameLayout) {
        this.container = container
        view?.let(::place)
    }

    /** MainActivity left the screen. */
    fun detach(container: FrameLayout) {
        if (this.container !== container) return
        this.container = null
        view?.let(::place)
    }

    fun adopt(view: WebView) {
        this.view = view
        place(view)
    }

    fun release(view: WebView) {
        (view.parent as? ViewGroup)?.removeView(view)
        if (this.view === view) this.view = null
    }

    private fun place(view: WebView) {
        val target = container
        if (target != null && view.parent === target) return
        (view.parent as? ViewGroup)?.removeView(view)
        if (target != null) {
            // Runs as a visible page, but is never drawn: no cost for the screens above it.
            view.alpha = 0f
            target.addView(view, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else {
            view.measure(
                View.MeasureSpec.makeMeasureSpec(OFFSCREEN_WIDTH, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(OFFSCREEN_HEIGHT, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, OFFSCREEN_WIDTH, OFFSCREEN_HEIGHT)
        }
    }

    private const val OFFSCREEN_WIDTH = 1280
    private const val OFFSCREEN_HEIGHT = 720
}
