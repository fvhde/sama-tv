package com.perso.samatv.tv

import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.tvprovider.media.tv.Channel
import androidx.tvprovider.media.tv.ChannelLogoUtils
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import com.perso.samatv.MainActivity
import com.perso.samatv.R
import com.perso.samatv.data.LibraryStore
import com.perso.samatv.data.WatchEntry
import com.perso.samatv.data.continueWatching
import com.perso.samatv.data.episodeNumber
import com.perso.samatv.player.toPlayRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Mirrors "Reprendre la lecture" onto the TV's home screen, like Netflix does, in two places:
 *  - the system "Continue watching" row (Watch Next), shown by Google TV's home screen;
 *  - SamaTV's own channel, a row of the app's picks that launchers such as ATV Launcher Pro show
 *    (its "Recommandé" row).
 * One entry per show, opening straight into the player. Does nothing on phones.
 */
class WatchNextPublisher(private val context: Context, private val library: LibraryStore) {

    private val enabled = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    @OptIn(FlowPreview::class)
    fun start(scope: CoroutineScope) {
        if (!enabled) return
        scope.launch {
            combine(library.episodes, library.resumeHidden) { episodes, hidden -> episodes.continueWatching(hidden).take(MAX_SHOWS) }
                .distinctUntilChanged()
                .debounce(2_000)
                .collect { entries ->
                    withContext(Dispatchers.IO) {
                        runCatching { publish(entries) }
                            .onSuccess { Log.i(TAG, "Watch Next: ${entries.size} shows published") }
                            .onFailure { Log.w(TAG, "Watch Next not updated", it) }
                    }
                }
        }
    }

    private fun publish(entries: List<WatchEntry>) {
        publishWatchNext(entries)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) publishChannel(entries)
    }

    @SuppressLint("RestrictedApi")
    private fun publishWatchNext(entries: List<WatchEntry>) {
        val resolver = context.contentResolver
        // Only this app's entries come back from the query.
        val existing = mutableMapOf<String, WatchNextProgram>()
        resolver.query(TvContractCompat.WatchNextPrograms.CONTENT_URI, WatchNextProgram.PROJECTION, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val program = WatchNextProgram.fromCursor(cursor)
                program.internalProviderId?.let { existing[it] = program }
            }
        }
        val wanted = entries.associateBy { it.slug }
        existing.filterKeys { it !in wanted }.values.forEach {
            resolver.delete(TvContractCompat.buildWatchNextProgramUri(it.id), null, null)
        }
        for (entry in entries) {
            val old = existing[entry.slug]
            val values = program(entry).toContentValues()
            when {
                old == null -> resolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, values)
                // Removed from the TV home by the user: leave it out until something newer is watched.
                !old.isBrowsable -> if (entry.updatedAt > old.lastEngagementTimeUtcMillis) {
                    resolver.delete(TvContractCompat.buildWatchNextProgramUri(old.id), null, null)
                    resolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, values)
                }
                else -> resolver.update(TvContractCompat.buildWatchNextProgramUri(old.id), values, null, null)
            }
        }
    }

    /** The app's "Reprendre la lecture" channel: its programs are replaced with the current shows. */
    @RequiresApi(Build.VERSION_CODES.O)
    private fun publishChannel(entries: List<WatchEntry>) {
        val resolver = context.contentResolver
        val channelId = channelId() ?: return
        resolver.delete(TvContractCompat.buildPreviewProgramsUriForChannel(channelId), null, null)
        for (entry in entries) {
            val program = PreviewProgram.Builder()
                .setChannelId(channelId)
                .setType(TvContractCompat.PreviewProgramColumns.TYPE_TV_EPISODE)
                .setTitle(entry.title)
                .setEpisodeTitle(if (entry.finished) "Épisode suivant" else entry.episodeLabel)
                .setDescription("${entry.seasonName} · ${entry.episodeLabel}")
                .setPosterArtUri(posterUri(entry))
                .setPosterArtAspectRatio(TvContractCompat.PreviewProgramColumns.ASPECT_RATIO_16_9)
                .setLastPlaybackPositionMillis(if (entry.finished) 0 else (entry.positionSec * 1000).toInt())
                .setDurationMillis(if (entry.finished) 0 else (entry.durationSec * 1000).toInt())
                .setIntentUri(playUri(entry))
                .setInternalProviderId(entry.slug)
                .build()
            resolver.insert(TvContractCompat.PreviewPrograms.CONTENT_URI, program.toContentValues())
        }
    }

    /** Creates the channel once (and asks for it to be shown); later calls reuse it. */
    @RequiresApi(Build.VERSION_CODES.O)
    private fun channelId(): Long? {
        val prefs = context.getSharedPreferences("tv_home", Context.MODE_PRIVATE)
        val saved = prefs.getLong(KEY_CHANNEL, -1L)
        if (saved >= 0) {
            val stillThere = context.contentResolver.query(TvContractCompat.buildChannelUri(saved), null, null, null, null)
                ?.use { it.moveToFirst() } == true
            if (stillThere) return saved
        }
        val home = Intent(context, MainActivity::class.java)
        val channel = Channel.Builder()
            .setType(TvContractCompat.Channels.TYPE_PREVIEW)
            .setDisplayName("SamaTV · Reprendre la lecture")
            .setAppLinkIntentUri(Uri.parse(home.toUri(Intent.URI_INTENT_SCHEME)))
            .build()
        val uri = context.contentResolver.insert(TvContractCompat.Channels.CONTENT_URI, channel.toContentValues()) ?: return null
        val id = ContentUris.parseId(uri)
        prefs.edit().putLong(KEY_CHANNEL, id).apply()
        logo()?.let { ChannelLogoUtils.storeChannelLogo(context, id, it) }
        // The app's first channel is shown without asking the user.
        TvContractCompat.requestChannelBrowsable(context, id)
        return id
    }

    private fun logo(): Bitmap? = runCatching {
        val drawable = ContextCompat.getDrawable(context, R.drawable.ic_launcher) ?: return null
        Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888).also { bitmap ->
            drawable.setBounds(0, 0, 160, 160)
            drawable.draw(Canvas(bitmap))
        }
    }.getOrNull()

    private fun posterUri(entry: WatchEntry): Uri =
        Uri.parse("https://raw.githubusercontent.com/Anime-Sama/IMG/img/contenu/${entry.slug}.jpg")

    /** Through MainActivity, so Back from the player lands on the app's home screen. */
    private fun playUri(entry: WatchEntry): Uri {
        val intent = entry.toPlayRequest().intent(context)
            .setClass(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_PLAY)
        return Uri.parse(intent.toUri(Intent.URI_INTENT_SCHEME))
    }

    private fun program(entry: WatchEntry): WatchNextProgram {
        return WatchNextProgram.Builder()
            .setType(TvContractCompat.PreviewProgramColumns.TYPE_TV_EPISODE)
            .setWatchNextType(
                if (entry.finished) TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_NEXT
                else TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE
            )
            .setLastEngagementTimeUtcMillis(entry.updatedAt)
            .setTitle(entry.title)
            .setEpisodeTitle(if (entry.finished) "Épisode suivant" else entry.episodeLabel)
            .setDescription("${entry.seasonName} · ${entry.episodeLabel}")
            .apply { if (!entry.finished) episodeNumber(entry.episodeLabel)?.let { setEpisodeNumber(it) } }
            .setPosterArtUri(posterUri(entry))
            .setPosterArtAspectRatio(TvContractCompat.PreviewProgramColumns.ASPECT_RATIO_16_9)
            .setLastPlaybackPositionMillis(if (entry.finished) 0 else (entry.positionSec * 1000).toInt())
            .setDurationMillis(if (entry.finished) 0 else (entry.durationSec * 1000).toInt())
            .setIntentUri(playUri(entry))
            .setInternalProviderId(entry.slug)
            .build()
    }

    private companion object {
        const val TAG = "SamaWatchNext"
        const val MAX_SHOWS = 10
        const val KEY_CHANNEL = "channel_id"
    }
}
