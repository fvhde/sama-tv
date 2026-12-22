package com.perso.samatv.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.perso.samatv.MainActivity
import com.perso.samatv.Services
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps downloads going with the app closed or the screen off: finds each requested episode's
 * video ([DownloadPreparer]), lets Media3's DownloadManager save it, and shows their progress in a
 * single notification. Runs while something is left to prepare or download, then says how it went.
 */
class DownloadsService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var preparer: DownloadPreparer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    /** Downloads this run has worked on, for the summary at the end. */
    private val seen = mutableSetOf<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        if (!goForeground()) {
            // Not allowed from the background (Android 12+): it starts again when the app is opened.
            stopSelf()
            return
        }
        acquireLocks()
        // Waiting for a (Wi-Fi) network: no need to keep the device awake meanwhile.
        scope.launch { Services.downloads.waitingForNetwork.collect { waiting -> if (waiting) releaseLocks() else acquireLocks() } }
        preparer = DownloadPreparer(this).also { it.start(scope) }
        scope.launch { Services.scanDownloads.run() }
        scope.launch {
            combine(Services.downloads.items, Services.scanDownloads.items) { videos, chapters -> videos to chapters }.collect { (videos, chapters) ->
                val active = videos.filter { it.isActive }.map { it.id } + chapters.filter { it.isActive }.map { it.id }
                seen += active
                if (active.isEmpty()) finish(videos, chapters) else notifications.notify(NOTIFICATION_ID, progressNotification(videos, chapters))
            }
        }
    }

    /** Every start must be followed by startForeground, even when the service already runs. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (preparer != null) goForeground()
        return START_STICKY
    }

    private fun goForeground(): Boolean = runCatching {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, progressNotification(Services.downloads.items.value, Services.scanDownloads.items.value), type)
    }.isSuccess

    /** Android 15 limits data-sync services to 6 hours a day: stop for now, the app restarts it later. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        preparer?.release()
        preparer = null
        releaseLocks()
        super.onDestroy()
    }

    private fun finish(videos: List<DownloadItem>, chapters: List<ScanChapterDownload>) {
        val done = videos.count { it.id in seen && it.state == DownloadState.DONE }
        val chaptersDone = chapters.count { it.id in seen && it.state == DownloadState.DONE }
        val failed = videos.count { it.id in seen && it.state == DownloadState.FAILED } +
            chapters.count { it.id in seen && it.state == DownloadState.FAILED }
        if (done + chaptersDone + failed > 0) notifications.notify(SUMMARY_ID, summaryNotification(done, chaptersDone, failed))
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun progressNotification(items: List<DownloadItem>, chapters: List<ScanChapterDownload>): Notification {
        val active = items.filter { it.isActive }
        val activeChapters = chapters.filter { it.isActive }
        val chapter = activeChapters.firstOrNull { it.state == DownloadState.DOWNLOADING }
        val downloading = active.filter { it.state == DownloadState.DOWNLOADING || it.state == DownloadState.QUEUED }
        val current = active.firstOrNull { it.state == DownloadState.DOWNLOADING }
        val preparing = active.firstOrNull { it.state == DownloadState.PREPARING }
        val toPrepare = active.count { it.state == DownloadState.WAITING || it.state == DownloadState.PREPARING }
        val waitingForNetwork = Services.downloads.waitingForNetwork.value

        val parts = listOfNotNull(
            downloading.size.takeIf { it > 0 }?.let { "$it épisode${if (it > 1) "s" else ""}" },
            activeChapters.size.takeIf { it > 0 }?.let { "$it chapitre${if (it > 1) "s" else ""}" },
        )
        val title = when {
            parts.isNotEmpty() -> "Téléchargement · " + parts.joinToString(" · ")
            else -> "Préparation des téléchargements"
        }
        val text = when {
            waitingForNetwork -> if (Services.downloads.wifiOnly.value) "En attente du Wi-Fi" else "En attente du réseau"
            current != null -> "${current.info.title} · ${current.info.episodeLabel} · ${current.percent.toInt()} %"
            chapter != null -> "${chapter.title} · ${chapter.chapterLabel} · ${chapter.percent.toInt()} %"
            preparing != null -> "Recherche de la vidéo : ${preparing.info.title} · ${preparing.info.episodeLabel}"
            else -> "En attente"
        }
        val progress = downloading.map { it.percent } + activeChapters.map { it.percent }
        val percent = progress.takeIf { it.isNotEmpty() && (downloading.isNotEmpty() || chapter != null) }?.average()?.toInt()
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .apply { if (toPrepare > 0 && downloading.isNotEmpty()) setSubText("$toPrepare à préparer") }
            .setProgress(100, percent ?: 0, percent == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openDownloads())
            .build()
    }

    private fun summaryNotification(done: Int, chapters: Int, failed: Int): Notification {
        val ready = listOfNotNull(
            done.takeIf { it > 0 }?.let { "$it épisode${if (it > 1) "s" else ""}" },
            chapters.takeIf { it > 0 }?.let { "$it chapitre${if (it > 1) "s" else ""}" },
        )
        val plural = done + chapters > 1
        val title = if (ready.isNotEmpty()) ready.joinToString(" et ") + (if (plural) " prêts" else " prêt") + " hors connexion" else "Téléchargements interrompus"
        val text = if (failed > 0) "$failed échec${if (failed > 1) "s" else ""} : à réessayer dans Téléchargements" else "Touchez pour les voir"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openDownloads())
            .build()
    }

    private fun openDownloads(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_DOWNLOADS),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Téléchargements", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
        )
    }

    /** The screen may turn off during a long batch: keep the CPU and the Wi-Fi awake meanwhile. */
    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        val wake = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SamaTV:downloads")
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        if (!wake.isHeld) wake.acquire(6 * 60 * 60 * 1000L)
        val wifi = wifiLock ?: applicationContext.getSystemService(WifiManager::class.java)
            ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SamaTV:downloads")
            ?.apply { setReferenceCounted(false) }
            ?.also { wifiLock = it }
        if (wifi?.isHeld == false) wifi.acquire()
    }

    private fun releaseLocks() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
    }

    private val DownloadItem.isActive: Boolean
        get() = state != DownloadState.DONE && state != DownloadState.FAILED

    private companion object {
        const val CHANNEL_ID = "downloads"
        const val NOTIFICATION_ID = 7001
        const val SUMMARY_ID = 7002
    }
}
