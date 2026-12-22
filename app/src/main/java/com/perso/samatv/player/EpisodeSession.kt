package com.perso.samatv.player

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Tells Android what the player is doing, whichever way the episode plays (native, web or
 * downloaded): a media session (lock screen and quick settings controls, headset and Bluetooth
 * buttons, "now playing" on a TV) and its media notification.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class EpisodeSession(private val context: Context, private val controls: Controls) {

    /** What the session's controls do, in the player. */
    interface Controls {
        fun play()
        fun pause()
        fun seekTo(positionMs: Long)
        fun next()
        fun previous()
    }

    /** What the player shows, as published. */
    data class Snapshot(
        val episodeKey: String,
        val title: String,
        val subtitle: String,
        val artworkUrl: String?,
        val playing: Boolean,
        val buffering: Boolean,
        val ended: Boolean,
        val positionMs: Long,
        val durationMs: Long,
        val hasNext: Boolean,
        val hasPrevious: Boolean,
    )

    private val player = SessionPlayer()
    private val session = MediaSession.Builder(context, player)
        // Unique: the previous player may not be released yet when the next one starts.
        .setId("samatv-${System.nanoTime()}")
        .setSessionActivity(openApp())
        .build()
    private val notifications = NotificationManagerCompat.from(context)
    private var snapshot: Snapshot? = null
    private var artwork: Bitmap? = null
    private var artworkUrl: String? = null

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Lecture en cours", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
            )
        }
    }

    fun update(next: Snapshot) {
        if (next == snapshot) return
        val previous = snapshot
        snapshot = next
        player.publish(next)
        // The notification only changes with the episode or play / pause (the position is extrapolated).
        if (previous == null || previous.episodeKey != next.episodeKey || previous.playing != next.playing ||
            previous.hasNext != next.hasNext || previous.title != next.title || previous.subtitle != next.subtitle
        ) {
            postNotification(next)
        }
    }

    /** Loads the artwork for the notification (older Android versions show it there). */
    suspend fun loadArtwork(url: String?) {
        if (url == null || url == artworkUrl) return
        artworkUrl = url
        val result = context.imageLoader.execute(ImageRequest.Builder(context).data(url).allowHardware(false).size(512).build())
        artwork = (result as? SuccessResult)?.drawable?.toBitmap()
        snapshot?.let(::postNotification)
    }

    fun release() {
        notifications.cancel(NOTIFICATION_ID)
        session.release()
        player.release()
    }

    private fun postNotification(state: Snapshot) {
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(state.title)
            .setContentText(state.subtitle)
            .setLargeIcon(artwork)
            .setContentIntent(openApp())
            .setOngoing(state.playing)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            // Android 13+ builds the controls from the session; older versions use these buttons.
            .addAction(android.R.drawable.ic_media_previous, "Précédent", command(PlayerActivity.PIP_PREVIOUS, 11))
            .addAction(
                if (state.playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (state.playing) "Pause" else "Lecture",
                command(PlayerActivity.PIP_TOGGLE, 12),
            )
            .addAction(android.R.drawable.ic_media_next, "Épisode suivant", command(PlayerActivity.PIP_NEXT, 13))
            .setStyle(MediaStyleNotificationHelper.MediaStyle(session).setShowActionsInCompactView(0, 1, 2))
            .build()
        runCatching { notifications.notify(NOTIFICATION_ID, notification) } // no notification permission: session only
    }

    private fun command(name: String, requestCode: Int): PendingIntent = PendingIntent.getBroadcast(
        context,
        requestCode,
        Intent(PlayerActivity.ACTION_PIP).setPackage(context.packageName).putExtra(PlayerActivity.EXTRA_PIP_COMMAND, name),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Brings the app back as the launcher does: the player on top of it stays. */
    private fun openApp(): PendingIntent {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            ?: Intent()
        return PendingIntent.getActivity(context, 10, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /**
     * The player as the session sees it: the current episode between its neighbours (so that
     * "previous" and "next" work), playing, paused, loading or ended.
     */
    private inner class SessionPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        private var state: Snapshot? = null
        private var position: PositionSupplier = PositionSupplier.ZERO

        fun publish(next: Snapshot) {
            val moving = next.playing && !next.buffering && !next.ended
            position = PositionSupplier.getExtrapolating(next.positionMs, if (moving) 1f else 0f)
            state = next
            invalidateState()
        }

        private val currentIndex get() = if (state?.hasPrevious == true) 1 else 0

        override fun getState(): State {
            val s = state ?: return State.Builder().build()
            val metadata = MediaMetadata.Builder()
                .setTitle(s.title)
                .setDisplayTitle(s.title)
                .setArtist(s.subtitle)
                .setArtworkUri(s.artworkUrl?.let(Uri::parse))
                .setMediaType(MediaMetadata.MEDIA_TYPE_TV_SHOW)
                .build()
            val playlist = buildList {
                if (s.hasPrevious) add(MediaItemData.Builder("previous:${s.episodeKey}").build())
                add(
                    MediaItemData.Builder("episode:${s.episodeKey}")
                        .setMediaMetadata(metadata)
                        .setDurationUs(if (s.durationMs > 0) s.durationMs * 1000 else C.TIME_UNSET)
                        .setIsSeekable(true)
                        .build()
                )
                if (s.hasNext) add(MediaItemData.Builder("next:${s.episodeKey}").build())
            }
            val commands = Player.Commands.Builder()
                .addAll(
                    COMMAND_PLAY_PAUSE, COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, COMMAND_SEEK_BACK, COMMAND_SEEK_FORWARD,
                    COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_DEFAULT_POSITION,
                    COMMAND_GET_CURRENT_MEDIA_ITEM, COMMAND_GET_TIMELINE, COMMAND_GET_METADATA,
                )
                .apply {
                    if (s.hasPrevious) add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    if (s.hasNext) addAll(COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                }
                .build()
            return State.Builder()
                .setAvailableCommands(commands)
                .setPlaylist(playlist)
                .setCurrentMediaItemIndex(currentIndex)
                .setPlayWhenReady(s.playing, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaybackState(
                    when {
                        s.ended -> STATE_ENDED
                        s.buffering -> STATE_BUFFERING
                        else -> STATE_READY
                    }
                )
                .setContentPositionMs(position)
                .setSeekBackIncrementMs(SEEK_STEP_MS)
                .setSeekForwardIncrementMs(SEEK_STEP_MS)
                .build()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            if (playWhenReady) controls.play() else controls.pause()
            return Futures.immediateVoidFuture()
        }

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            when {
                mediaItemIndex > currentIndex -> controls.next()
                mediaItemIndex < currentIndex -> controls.previous()
                else -> controls.seekTo(if (positionMs == C.TIME_UNSET) 0 else positionMs.coerceAtLeast(0))
            }
            return Futures.immediateVoidFuture()
        }
    }

    private companion object {
        const val CHANNEL_ID = "playback"
        const val NOTIFICATION_ID = 7101
        const val SEEK_STEP_MS = 10_000L
    }
}
