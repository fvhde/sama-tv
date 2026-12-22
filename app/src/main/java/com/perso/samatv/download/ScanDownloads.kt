package com.perso.samatv.download

import android.content.Context
import android.util.Log
import com.perso.samatv.Services
import com.perso.samatv.data.Http
import com.perso.samatv.data.ScanChapters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.io.IOException

/** A scan chapter kept on the device. */
@Serializable
data class ScanChapterDownload(
    val slug: String,
    val title: String,
    val imageUrl: String,
    val scanName: String,
    val scanPath: String,
    val chapterIndex: Int,
    val chapterLabel: String,
    val state: DownloadState = DownloadState.WAITING,
    val pagesDone: Int = 0,
    val pageCount: Int = 0,
    val bytes: Long = 0,
    val error: String? = null,
    val addedAt: Long = System.currentTimeMillis(),
) {
    val id: String get() = scanChapterId(slug, scanPath, chapterIndex)
    val percent: Float get() = if (pageCount > 0) pagesDone * 100f / pageCount else 0f
    val isActive: Boolean get() = state != DownloadState.DONE && state != DownloadState.FAILED
}

fun scanChapterId(slug: String, scanPath: String, chapterIndex: Int) = "scan~$slug~${scanPath.replace('/', '~')}~$chapterIndex"

/** A scan panel's chapter list, saved so its downloaded chapters can be read offline. */
@Serializable
private data class SavedChapters(val workName: String, val labels: List<String>, val pages: Map<Int, Int>)

/**
 * Downloads scan chapters page by page (plain JPEG files) into the app's storage. The work runs
 * in [DownloadsService], next to the episodes'.
 */
class ScanDownloads(context: Context) {

    private val json = Json { ignoreUnknownKeys = true }
    private val prefs = context.getSharedPreferences("scan_downloads", Context.MODE_PRIVATE)
    private val directory = File(context.getExternalFilesDir(null) ?: context.filesDir, "scans")

    private val _items = MutableStateFlow(
        prefs.getString(KEY_ITEMS, null)?.let { runCatching { json.decodeFromString<List<ScanChapterDownload>>(it) }.getOrNull() }.orEmpty()
            // Interrupted by the app being closed: carry on.
            .map { if (it.state == DownloadState.DOWNLOADING) it.copy(state = DownloadState.WAITING) else it }
    )
    val items: StateFlow<List<ScanChapterDownload>> = _items.asStateFlow()

    private val saved: MutableMap<String, SavedChapters> =
        prefs.getString(KEY_CHAPTERS, null)?.let { runCatching { json.decodeFromString<Map<String, SavedChapters>>(it) }.getOrNull() }
            .orEmpty().toMutableMap()

    // ------------------------------------------------------------------ asking

    fun request(chapters: List<ScanChapterDownload>, list: ScanChapters? = null) {
        list?.let { remember(chapters.firstOrNull() ?: return, it) }
        val known = _items.value.associateBy { it.id }
        val added = chapters.filter { known[it.id] == null || known[it.id]?.state == DownloadState.FAILED }
        if (added.isEmpty()) return
        val ids = added.map { it.id }.toSet()
        update(_items.value.filterNot { it.id in ids } + added.map { it.copy(state = DownloadState.WAITING, error = null) })
        Services.downloads.ensureService()
    }

    fun remove(id: String) {
        val item = _items.value.find { it.id == id } ?: return
        update(_items.value.filterNot { it.id == id })
        chapterDir(item.slug, item.scanPath, item.chapterIndex).deleteRecursively()
    }

    fun removeAll(filter: (ScanChapterDownload) -> Boolean) = _items.value.filter(filter).forEach { remove(it.id) }

    fun retry(id: String) {
        update(_items.value.map { if (it.id == id) it.copy(state = DownloadState.WAITING, error = null) else it })
        Services.downloads.ensureService()
    }

    val hasWork: Boolean get() = _items.value.any { it.isActive }

    // ------------------------------------------------------------------ reading

    fun isDone(slug: String, scanPath: String, chapterIndex: Int): Boolean =
        _items.value.any { it.id == scanChapterId(slug, scanPath, chapterIndex) && it.state == DownloadState.DONE }

    /** The saved page file, if this page was downloaded. */
    fun pageFile(slug: String, scanPath: String, chapterIndex: Int, page: Int): File? =
        File(chapterDir(slug, scanPath, chapterIndex), "$page.jpg").takeIf { it.exists() }

    /** The chapter list saved with this panel's downloads, for reading without the network. */
    fun offlineChapters(slug: String, scanPath: String): ScanChapters? =
        saved[key(slug, scanPath)]?.let { ScanChapters(it.workName, it.labels, it.pages) }

    fun usedBytes(): Long = _items.value.sumOf { it.bytes }

    // ------------------------------------------------------------------ downloading (DownloadsService)

    /** Downloads the waiting chapters one after the other, until cancelled. */
    suspend fun run() {
        while (true) {
            val next = _items.value.firstOrNull { it.state == DownloadState.WAITING }
            if (next == null) {
                _items.first { list -> list.any { it.state == DownloadState.WAITING } }
                continue
            }
            // "Wi-Fi uniquement" on mobile data (or no network at all): wait.
            if (!Services.downloads.networkAllowed()) {
                delay(15_000)
                continue
            }
            download(next)
        }
    }

    private suspend fun download(chapter: ScanChapterDownload) {
        val id = chapter.id
        val list = try {
            saved[key(chapter.slug, chapter.scanPath)]?.let { ScanChapters(it.workName, it.labels, it.pages) }
                ?: Services.repo.scanChapters(chapter.slug, chapter.scanPath)?.also { remember(chapter, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "$id: chapter list unavailable (${e.message}), retrying later")
            delay(30_000)
            return
        }
        val count = list?.pageCount(chapter.chapterIndex) ?: 0
        if (list == null || count == 0) {
            patch(id) { it.copy(state = DownloadState.FAILED, error = "chapitre pas encore en ligne") }
            return
        }
        patch(id) { it.copy(state = DownloadState.DOWNLOADING, pageCount = count) }
        val dir = chapterDir(chapter.slug, chapter.scanPath, chapter.chapterIndex).apply { mkdirs() }
        val permits = Semaphore(PARALLEL_PAGES)
        try {
            coroutineScope {
                (1..count).map { page ->
                    async(Dispatchers.IO) {
                        permits.withPermit {
                            val file = File(dir, "$page.jpg")
                            if (!file.exists()) fetch(Services.repo.scanPageUrl(list.workName, chapter.chapterIndex, page), file)
                            val size = file.length()
                            withContext(Dispatchers.Main) {
                                if (_items.value.none { it.id == id }) throw Removed()
                                patch(id) { it.copy(pagesDone = it.pagesDone + 1, bytes = it.bytes + size) }
                            }
                        }
                    }
                }.awaitAll()
            }
            patch(id) { it.copy(state = DownloadState.DONE, pagesDone = count) }
        } catch (e: CancellationException) {
            // The service stops: this chapter starts again next time.
            patch(id) { it.copy(state = DownloadState.WAITING, pagesDone = 0, bytes = 0) }
            throw e
        } catch (e: Removed) {
            dir.deleteRecursively()
        } catch (e: Exception) {
            Log.w(TAG, "$id: download failed", e)
            patch(id) { it.copy(state = DownloadState.FAILED, error = e.message ?: "erreur réseau", pagesDone = 0, bytes = 0) }
        }
    }

    private fun fetch(url: String, file: File) {
        val tmp = File(file.parentFile, file.name + ".part")
        Http.client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("réponse vide")
            tmp.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        if (!tmp.renameTo(file)) throw IOException("écriture impossible")
    }

    // ------------------------------------------------------------------ internals

    private fun remember(chapter: ScanChapterDownload, list: ScanChapters) {
        saved[key(chapter.slug, chapter.scanPath)] = SavedChapters(list.workName, list.labels, list.pages)
        prefs.edit().putString(KEY_CHAPTERS, json.encodeToString(saved.toMap())).apply()
    }

    private fun patch(id: String, change: (ScanChapterDownload) -> ScanChapterDownload) =
        update(_items.value.map { if (it.id == id) change(it) else it })

    private fun update(list: List<ScanChapterDownload>) {
        _items.value = list
        prefs.edit().putString(KEY_ITEMS, json.encodeToString(list)).apply()
    }

    private fun chapterDir(slug: String, scanPath: String, chapterIndex: Int) =
        File(directory, "$slug/${scanPath.replace('/', '_')}/${chapterIndex + 1}")

    private fun key(slug: String, scanPath: String) = "$slug/$scanPath"

    /** The chapter was deleted while it downloaded. */
    private class Removed : Exception()

    private companion object {
        const val TAG = "SamaScans"
        const val KEY_ITEMS = "items"
        const val KEY_CHAPTERS = "chapters"
        const val PARALLEL_PAGES = 4
    }
}
