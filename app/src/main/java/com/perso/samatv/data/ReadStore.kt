package com.perso.samatv.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Where a scan chapter was left: the page reached, out of [pageCount]. */
@Serializable
data class ReadEntry(
    val slug: String,
    val title: String,
    val imageUrl: String,
    val scanName: String,
    val scanPath: String,
    val chapterIndex: Int,
    val chapterLabel: String,
    /** 0-based. */
    val page: Int,
    val pageCount: Int,
    val updatedAt: Long,
) {
    val finished: Boolean get() = pageCount > 0 && page >= pageCount - 1
    val progress: Float get() = if (pageCount > 0) ((page + 1).toFloat() / pageCount).coerceIn(0f, 1f) else 0f

    fun sameChapter(other: ReadEntry) = slug == other.slug && scanPath == other.scanPath && chapterIndex == other.chapterIndex
}

/** Reading progress of the scan chapters, on this device. */
class ReadStore(context: Context) {
    private val prefs = context.getSharedPreferences("reading", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val _entries = MutableStateFlow(
        prefs.getString(KEY, null)?.let { runCatching { json.decodeFromString<List<ReadEntry>>(it) }.getOrNull() }.orEmpty()
    )
    val entries: StateFlow<List<ReadEntry>> = _entries.asStateFlow()

    /** The chapter read last in this scan panel. */
    fun last(slug: String, scanPath: String): ReadEntry? =
        _entries.value.filter { it.slug == slug && it.scanPath == scanPath }.maxByOrNull { it.updatedAt }

    fun save(entry: ReadEntry) {
        val list = _entries.updateAndGet { list -> (listOf(entry) + list.filterNot { it.sameChapter(entry) }).take(MAX) }
        prefs.edit().putString(KEY, json.encodeToString(list)).apply()
    }

    fun markRead(entry: ReadEntry) =
        save(entry.copy(page = maxOf(entry.pageCount - 1, 0), pageCount = maxOf(entry.pageCount, 1), updatedAt = System.currentTimeMillis()))

    /** Marks as read every chapter of [chapters]: a panel's, in order, up to the one held. */
    fun markReadUpTo(chapters: List<ReadEntry>) {
        val times = catchUpTimes(chapters.map { it.finished && it.updatedAt > 0 }, chapters.map { it.updatedAt }, System.currentTimeMillis())
        val marked = chapters.zip(times).mapNotNull { (entry, at) ->
            at?.let { entry.copy(page = maxOf(entry.pageCount - 1, 0), pageCount = maxOf(entry.pageCount, 1), updatedAt = it) }
        }
        if (marked.isEmpty()) return
        // All of the same scan panel.
        val (slug, path) = marked.first().let { it.slug to it.scanPath }
        val indices = marked.map { it.chapterIndex }.toSet()
        val list = _entries.updateAndGet { list ->
            (marked.reversed() + list.filterNot { it.slug == slug && it.scanPath == path && it.chapterIndex in indices }).take(MAX)
        }
        prefs.edit().putString(KEY, json.encodeToString(list)).apply()
    }

    fun markUnread(entry: ReadEntry) {
        val list = _entries.updateAndGet { list -> list.filterNot { it.sameChapter(entry) } }
        prefs.edit().putString(KEY, json.encodeToString(list)).apply()
    }

    private companion object {
        const val KEY = "chapters"
        const val MAX = 5000
    }
}
