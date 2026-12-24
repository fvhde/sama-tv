package com.perso.samatv.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class WatchEntry(
    val slug: String,
    val title: String,
    val imageUrl: String,
    val seasonName: String,
    val seasonPath: String,
    val episodeIndex: Int,
    val episodeLabel: String,
    val positionSec: Double,
    val durationSec: Double,
    val updatedAt: Long,
) {
    val progress: Float
        get() = if (durationSec > 0) (positionSec / durationSec).toFloat().coerceIn(0f, 1f) else 0f

    val finished: Boolean
        get() = durationSec > 0 && positionSec / durationSec > 0.92

    /** False for an episode marked "non vu": kept (it syncs) but ignored everywhere. */
    val watched: Boolean
        get() = durationSec > 0

    fun sameEpisode(other: WatchEntry) =
        slug == other.slug && seasonPath == other.seasonPath && episodeIndex == other.episodeIndex

    /** Unique per episode and usable as a Firestore document id (no '/'). */
    val syncKey: String
        get() = "$slug~${seasonPath.replace('/', '~')}~$episodeIndex"
}

@Serializable
data class FavoriteEntry(val slug: String, val title: String, val imageUrl: String, val addedAt: Long)

/**
 * Latest episode per anime, most recent first: the "Reprendre la lecture" row. A show removed from
 * the row ([hidden]: slug -> when) comes back once something newer is watched.
 */
fun List<WatchEntry>.continueWatching(hidden: Map<String, Long> = emptyMap()): List<WatchEntry> =
    filter { it.watched }
        .sortedByDescending { it.updatedAt }
        .distinctBy { it.slug }
        .filter { it.updatedAt > (hidden[it.slug] ?: 0L) }
        .take(30)

/**
 * Watch progress and "Ma liste", stored on the device. Local changes are reported to [listener]
 * (the sync); changes coming from the other devices are applied with the merge* functions, where
 * the most recent change wins.
 */
class LibraryStore(context: Context) {

    interface Listener {
        fun onEpisodeSaved(entry: WatchEntry)
        fun onFavoriteChanged(slug: String, favorite: FavoriteEntry?, updatedAt: Long)
        fun onResumeHiddenChanged()
    }

    var listener: Listener? = null

    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val _episodes = MutableStateFlow(read<List<WatchEntry>>(KEY_EPISODES).orEmpty())
    val episodes: StateFlow<List<WatchEntry>> = _episodes.asStateFlow()

    private val _favorites = MutableStateFlow(read<List<FavoriteEntry>>(KEY_FAVORITES).orEmpty())
    val favorites: StateFlow<List<FavoriteEntry>> = _favorites.asStateFlow()

    /** Shows removed from "Reprendre la lecture": slug -> when. */
    private val _resumeHidden = MutableStateFlow(read<Map<String, Long>>(KEY_RESUME_HIDDEN).orEmpty())
    val resumeHidden: StateFlow<Map<String, Long>> = _resumeHidden.asStateFlow()

    /** When each favorite was last added or removed, removals included, to merge with other devices. */
    private val favoriteStamps: MutableMap<String, Long> =
        read<Map<String, Long>>(KEY_FAVORITE_STAMPS).orEmpty().toMutableMap()

    fun lastWatched(slug: String): WatchEntry? =
        _episodes.value.filter { it.slug == slug && it.watched }.maxByOrNull { it.updatedAt }

    fun markWatched(episode: WatchEntry) {
        val length = maxOf(episode.durationSec, 1.0)
        saveProgress(episode.copy(positionSec = length, durationSec = length, updatedAt = System.currentTimeMillis()))
    }

    /** Marks as watched every episode of [episodes]: a season's, in order, up to the one held. */
    fun markWatchedUpTo(episodes: List<WatchEntry>) {
        val times = catchUpTimes(episodes.map { it.finished }, episodes.map { it.updatedAt }, System.currentTimeMillis())
        val marked = episodes.zip(times).mapNotNull { (entry, at) ->
            val length = maxOf(entry.durationSec, 1.0)
            at?.let { entry.copy(positionSec = length, durationSec = length, updatedAt = it) }
        }
        if (marked.isEmpty()) return
        val keys = marked.map { it.syncKey }.toSet()
        val list = _episodes.updateAndGet { list -> (marked.reversed() + list.filterNot { it.syncKey in keys }).take(MAX_EPISODES) }
        write(KEY_EPISODES, list)
        listener?.onEpisodeSaved(marked.last())
    }

    fun markUnwatched(episode: WatchEntry) =
        saveProgress(episode.copy(positionSec = 0.0, durationSec = 0.0, updatedAt = System.currentTimeMillis()))

    fun hideFromResume(slug: String) {
        val hidden = _resumeHidden.updateAndGet { it + (slug to System.currentTimeMillis()) }
        write(KEY_RESUME_HIDDEN, hidden)
        listener?.onResumeHiddenChanged()
    }

    fun mergeRemoteResumeHidden(remote: Map<String, Long>) {
        val merged = _resumeHidden.value.toMutableMap()
        var changed = false
        remote.forEach { (slug, at) ->
            if (at > (merged[slug] ?: 0L)) {
                merged[slug] = at
                changed = true
            }
        }
        if (!changed) return
        _resumeHidden.value = merged
        write(KEY_RESUME_HIDDEN, merged.toMap())
    }

    fun saveProgress(entry: WatchEntry) {
        val list = _episodes.updateAndGet { list ->
            (listOf(entry) + list.filterNot { it.sameEpisode(entry) }).take(MAX_EPISODES)
        }
        write(KEY_EPISODES, list)
        listener?.onEpisodeSaved(entry)
    }

    /** Applies progress from another device: per episode, the most recent wins. */
    fun mergeRemoteEpisodes(remote: List<WatchEntry>) {
        val byKey = _episodes.value.associateBy { it.syncKey }.toMutableMap()
        var changed = false
        for (entry in remote) {
            val local = byKey[entry.syncKey]
            if (local == null || entry.updatedAt > local.updatedAt) {
                byKey[entry.syncKey] = entry
                changed = true
            }
        }
        if (!changed) return
        val list = byKey.values.sortedByDescending { it.updatedAt }.take(MAX_EPISODES)
        _episodes.value = list
        write(KEY_EPISODES, list)
    }

    /** Applies a favorite added (or removed, when [favorite] is null) on another device. */
    fun mergeRemoteFavorite(slug: String, favorite: FavoriteEntry?, updatedAt: Long) {
        if (updatedAt <= (favoriteStamps[slug] ?: 0L)) return
        favoriteStamps[slug] = updatedAt
        val list = _favorites.updateAndGet { list ->
            (listOfNotNull(favorite) + list.filterNot { it.slug == slug }).sortedByDescending { it.addedAt }
        }
        write(KEY_FAVORITES, list)
        write(KEY_FAVORITE_STAMPS, favoriteStamps.toMap())
    }

    /** Every favorite this device knows about, removals included (favorite = null), with its time. */
    fun favoriteChanges(): List<Triple<String, FavoriteEntry?, Long>> {
        val present = _favorites.value.associateBy { it.slug }
        return (favoriteStamps.keys + present.keys).map { slug ->
            Triple(slug, present[slug], favoriteStamps[slug] ?: present[slug]?.addedAt ?: 0L)
        }
    }

    fun toggleFavorite(slug: String, title: String, imageUrl: String) {
        val now = System.currentTimeMillis()
        val added = FavoriteEntry(slug, title, imageUrl, now).takeIf { _favorites.value.none { it.slug == slug } }
        val list = _favorites.updateAndGet { list -> listOfNotNull(added) + list.filterNot { it.slug == slug } }
        favoriteStamps[slug] = now
        write(KEY_FAVORITES, list)
        write(KEY_FAVORITE_STAMPS, favoriteStamps.toMap())
        listener?.onFavoriteChanged(slug, added, now)
    }

    private inline fun <reified T> read(key: String): T? =
        prefs.getString(key, null)?.let { runCatching { json.decodeFromString<T>(it) }.getOrNull() }

    private inline fun <reified T> write(key: String, value: T) {
        prefs.edit().putString(key, json.encodeToString(value)).apply()
    }

    private companion object {
        const val KEY_EPISODES = "episodes"
        const val KEY_FAVORITES = "favorites"
        const val KEY_FAVORITE_STAMPS = "favorite_stamps"
        const val KEY_RESUME_HIDDEN = "resume_hidden"
        const val MAX_EPISODES = 5000
    }
}
