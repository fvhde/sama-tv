package com.perso.samatv.download

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.offline.DownloaderFactory
import androidx.media3.exoplayer.source.MediaSource
import com.perso.samatv.Services
import com.perso.samatv.data.Http
import com.perso.samatv.data.SeasonEpisodes
import com.perso.samatv.player.MediaHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Episodes kept on the device for offline viewing.
 *
 * A download starts as a [PendingDownload] until [DownloadPreparer] finds its video (that takes the
 * site's pages, so a WebView). The video then goes to Media3's DownloadManager, which saves it
 * (HLS segments or MP4) in a cache that only it fills, and plays it back from there.
 * [DownloadsService] keeps all that going in the background while there is work.
 * Everything here runs on the main thread.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class Downloads(private val context: Context) {

    companion object {
        /** 1080p: about 1 GB per episode. */
        const val HIGH_QUALITY = 1080
        /** Up to 720p (often 480p: many hosts offer only 1080p and 480p), about 100 to 300 MB. */
        const val STANDARD_QUALITY = 720

        private const val KEY_PENDING = "pending"
        private const val KEY_MAX_HEIGHT = "max_height"
        private const val CHECK_TIMEOUT_MS = 10_000L
        private const val PREPARE_TIMEOUT_MS = 30_000L
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val prefs = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())

    val directory = File(context.getExternalFilesDir(null) ?: context.filesDir, "downloads")
    private val database = StandaloneDatabaseProvider(context)
    private val cache = SimpleCache(directory, NoOpCacheEvictor(), database)
    private val executor = Executors.newFixedThreadPool(4)

    val manager: DownloadManager = DownloadManager(context, DefaultDownloadIndex(database), HeaderDownloaderFactory()).apply {
        maxParallelDownloads = 2
        minRetryCount = 5
        // A new DownloadManager starts paused (Media3's DownloadService, not used here, resumes it).
        resumeDownloads()
    }

    /** Media3's downloads, by id. */
    private val downloads = mutableMapOf<String, Download>()
    /** Handed to the DownloadManager, which hasn't reported them yet. */
    private val handingOver = mutableMapOf<String, DownloadInfo>()

    private val _pending = MutableStateFlow(readPending())
    val pending: StateFlow<List<PendingDownload>> = _pending.asStateFlow()

    private var preparingId: String? = null

    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    /** Every download, pending or not, oldest first. */
    val items: StateFlow<List<DownloadItem>> = _items.asStateFlow()

    private val _maxHeight = MutableStateFlow(prefs.getInt(KEY_MAX_HEIGHT, HIGH_QUALITY))
    /** Best video height kept for new downloads: [HIGH_QUALITY] or [STANDARD_QUALITY]. */
    val maxHeight: StateFlow<Int> = _maxHeight.asStateFlow()

    fun setMaxHeight(height: Int) {
        _maxHeight.value = height
        prefs.edit().putInt(KEY_MAX_HEIGHT, height).apply()
    }

    private val _waitingForNetwork = MutableStateFlow(false)
    val waitingForNetwork: StateFlow<Boolean> = _waitingForNetwork.asStateFlow()

    init {
        runCatching {
            manager.downloadIndex.getDownloads().use { cursor ->
                while (cursor.moveToNext()) cursor.download.let { downloads[it.request.id] = it }
            }
        }
        manager.addListener(object : DownloadManager.Listener {
            override fun onDownloadChanged(manager: DownloadManager, download: Download, finalException: Exception?) {
                downloads[download.request.id] = download
                handingOver.remove(download.request.id)
                refresh()
                if (download.state == Download.STATE_DOWNLOADING) startProgressUpdates()
            }

            override fun onDownloadRemoved(manager: DownloadManager, download: Download) {
                downloads.remove(download.request.id)
                refresh()
            }

            override fun onWaitingForRequirementsChanged(manager: DownloadManager, waitingForRequirements: Boolean) {
                _waitingForNetwork.value = waitingForRequirements
            }
        })
        refresh()
    }

    // ------------------------------------------------------------------ asking

    /** Queues these episodes (already downloaded or queued ones are skipped, failed ones retried). */
    fun request(infos: List<DownloadInfo>) {
        val queued = _pending.value.map { it.info.id }.toSet()
        val added = infos.filter { info ->
            val existing = downloads[info.id]
            when {
                info.id in queued -> false
                existing == null -> true
                existing.state == Download.STATE_FAILED -> true.also { removeDownload(info.id) }
                else -> false
            }
        }
        if (added.isEmpty()) return
        setPending(_pending.value + added.map { PendingDownload(it) })
        ensureService()
    }

    /** Starts [DownloadsService] if something is left to prepare or download (the app must be on screen). */
    fun ensureService() {
        val videos = _items.value.any { it.state != DownloadState.DONE && it.state != DownloadState.FAILED }
        if (!videos && !Services.scanDownloads.hasWork) return
        runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadsService::class.java)) }
    }

    /** Cancels a download, or deletes its file. */
    fun remove(id: String) {
        if (_pending.value.any { it.info.id == id }) setPending(_pending.value.filterNot { it.info.id == id })
        if (downloads.containsKey(id)) removeDownload(id)
    }

    fun retry(id: String) {
        val pending = _pending.value.find { it.info.id == id }
        if (pending != null) {
            setPending(_pending.value.map { if (it.info.id == id) it.copy(error = null) else it })
        } else {
            val info = downloads[id]?.let(::infoOf) ?: return
            removeDownload(id)
            setPending(_pending.value + PendingDownload(info.copy(headers = emptyMap())))
        }
        ensureService()
    }

    /** Deletes every download (and cancels every pending one) matching [filter]. */
    fun removeAll(filter: (DownloadInfo) -> Boolean) {
        _items.value.filter { filter(it.info) }.forEach { remove(it.id) }
    }

    fun isPending(id: String): Boolean = _pending.value.any { it.info.id == id && it.error == null }

    // ------------------------------------------------------------------ preparing (DownloadPreparer)

    fun setPreparing(id: String?) {
        preparingId = id
        refresh()
    }

    fun fail(id: String, message: String) =
        setPending(_pending.value.map { if (it.info.id == id) it.copy(error = message) else it })

    /**
     * The download request for [stream]: for HLS, the quality to keep is chosen here (the best up to
     * [maxHeight]), which needs the master playlist, so this fails if the stream doesn't answer.
     */
    suspend fun buildRequest(info: DownloadInfo, stream: MediaStream): DownloadRequest = withContext(Dispatchers.Main) {
        val data = json.encodeToString(info.copy(headers = stream.headers)).toByteArray()
        // A server that doesn't answer fails here in seconds (Media3 would retry for minutes).
        checkAnswers(stream)
        if (!stream.isHls) return@withContext DownloadRequest.Builder(info.id, Uri.parse(stream.url)).setData(data).build()
        val item = MediaItem.Builder().setUri(stream.url).setMimeType(MimeTypes.APPLICATION_M3U8).build()
        val helper = DownloadHelper.forMediaItem(context, item, DefaultRenderersFactory(context), upstream(stream.headers))
        try {
            withTimeout(PREPARE_TIMEOUT_MS) { helper.prepareAwait() }
            val quality = DownloadHelper.getDefaultTrackSelectorParameters(context).buildUpon()
                .clearViewportSizeConstraints()
                .setMaxVideoSize(Int.MAX_VALUE, _maxHeight.value)
                .build()
            for (period in 0 until helper.periodCount) {
                helper.clearTrackSelections(period)
                helper.addTrackSelection(period, quality)
            }
            helper.getDownloadRequest(info.id, data)
        } finally {
            helper.release()
        }
    }

    /** Hands a found video to the downloader. */
    fun start(request: DownloadRequest) {
        runCatching { json.decodeFromString<DownloadInfo>(String(request.data)) }.getOrNull()?.let { handingOver[request.id] = it }
        manager.addDownload(request)
        setPending(_pending.value.filterNot { it.info.id == request.id })
        ensureService()
    }

    // ------------------------------------------------------------------ playing

    /** The finished download of this episode, if any. */
    fun completed(slug: String, seasonPath: String, episodeIndex: Int): Download? =
        downloads[downloadId(slug, seasonPath, episodeIndex)]?.takeIf { it.state == Download.STATE_COMPLETED }

    /** The season's episode list as saved with its downloads, for the player without the network. */
    fun offlineSeason(slug: String, seasonPath: String): SeasonEpisodes? {
        val info = downloads.values
            .mapNotNull(::infoOf)
            .filter { it.slug == slug && it.seasonPath == seasonPath && it.labels.isNotEmpty() }
            .maxByOrNull { it.addedAt } ?: return null
        return SeasonEpisodes(Services.site.url("/catalogue/$slug/$seasonPath/"), info.labels, info.players)
    }

    /** Plays a download from the device (the network is only used for what isn't saved, i.e. nothing). */
    fun mediaSource(download: Download): MediaSource {
        val factory = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream(infoOf(download)?.headers.orEmpty()))
            .setCacheWriteDataSinkFactory(null)
        return DownloadHelper.createMediaSource(download.request, factory)
    }

    fun usedBytes(): Long = runCatching { cache.cacheSpace }.getOrDefault(0L)

    fun freeBytes(): Long = directory.usableSpace

    // ------------------------------------------------------------------ internals

    private fun removeDownload(id: String) {
        handingOver.remove(id)
        manager.removeDownload(id)
    }

    private fun infoOf(download: Download): DownloadInfo? =
        runCatching { json.decodeFromString<DownloadInfo>(String(download.request.data)) }.getOrNull()

    private fun upstream(headers: Map<String, String>): DataSource.Factory =
        OkHttpDataSource.Factory(MediaHttp.client)
            .setUserAgent(Http.USER_AGENT)
            .setDefaultRequestProperties(headers)

    private suspend fun checkAnswers(stream: MediaStream) = withContext(Dispatchers.IO) {
        val request = okhttp3.Request.Builder()
            .url(stream.url)
            .apply { stream.headers.forEach { (name, value) -> header(name, value) } }
            .apply { if (!stream.isHls) header("Range", "bytes=0-0") }
            .build()
        checkClient.newCall(request).execute().use { if (!it.isSuccessful) throw IOException("HTTP ${it.code}") }
    }

    private val checkClient by lazy { MediaHttp.client.newBuilder().callTimeout(CHECK_TIMEOUT_MS, TimeUnit.MILLISECONDS).build() }

    private suspend fun DownloadHelper.prepareAwait() = suspendCancellableCoroutine { cont ->
        prepare(object : DownloadHelper.Callback {
            override fun onPrepared(helper: DownloadHelper) {
                if (cont.isActive) cont.resume(Unit)
            }

            override fun onPrepareError(helper: DownloadHelper, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }
        })
    }

    private fun setPending(list: List<PendingDownload>) {
        _pending.value = list
        prefs.edit().putString(KEY_PENDING, json.encodeToString(list)).apply()
        refresh()
    }

    private fun readPending(): List<PendingDownload> =
        prefs.getString(KEY_PENDING, null)?.let { runCatching { json.decodeFromString<List<PendingDownload>>(it) }.getOrNull() }.orEmpty()

    private fun refresh() {
        val saved = downloads.values
            .filter { it.state != Download.STATE_REMOVING }
            .mapNotNull { download ->
                val info = infoOf(download) ?: return@mapNotNull null
                val state = when (download.state) {
                    Download.STATE_COMPLETED -> DownloadState.DONE
                    Download.STATE_DOWNLOADING -> DownloadState.DOWNLOADING
                    Download.STATE_FAILED -> DownloadState.FAILED
                    else -> DownloadState.QUEUED
                }
                DownloadItem(
                    info = info,
                    state = state,
                    percent = download.percentDownloaded.takeIf { it >= 0 } ?: 0f,
                    bytes = download.bytesDownloaded,
                    error = if (state == DownloadState.FAILED) "le téléchargement s'est interrompu" else null,
                )
            }
        val handedOver = handingOver.values.map { DownloadItem(it, DownloadState.QUEUED) }
        val waiting = _pending.value.map { pending ->
            DownloadItem(
                info = pending.info,
                state = when {
                    pending.error != null -> DownloadState.FAILED
                    pending.info.id == preparingId -> DownloadState.PREPARING
                    else -> DownloadState.WAITING
                },
                error = pending.error,
            )
        }
        _items.value = (saved + handedOver + waiting).distinctBy { it.id }.sortedWith(compareBy({ it.info.addedAt }, { it.info.episodeIndex }))
    }

    /** Media3 doesn't report progress: read it every second while something downloads. */
    private var progressRunning = false

    private fun startProgressUpdates() {
        if (progressRunning) return
        progressRunning = true
        main.post(object : Runnable {
            override fun run() {
                val current = manager.currentDownloads
                current.forEach { downloads[it.request.id] = it }
                refresh()
                if (current.any { it.state == Download.STATE_DOWNLOADING }) main.postDelayed(this, 1_000) else progressRunning = false
            }
        })
    }

    /** Each download fetches with the headers its video host wants (saved in its request). */
    private inner class HeaderDownloaderFactory : DownloaderFactory {
        override fun createDownloader(request: DownloadRequest): Downloader {
            val headers = runCatching { json.decodeFromString<DownloadInfo>(String(request.data)).headers }.getOrDefault(emptyMap())
            val factory = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream(headers))
            return DefaultDownloaderFactory(factory, executor).createDownloader(request)
        }
    }
}
