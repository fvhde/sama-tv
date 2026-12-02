package com.perso.samatv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap

/** Picture and title of one episode. */
data class EpisodeArt(val title: String?, val imageUrl: String?)

/**
 * Per-episode pictures and titles from ani.zip (TheTVDB artwork, keyed by MyAnimeList id).
 * Keyed by the episode numbers Anime-Sama shows ("Episode 1089" -> 1089).
 */
class EpisodeArtRepository(private val client: OkHttpClient, private val malIds: MalIdResolver) {

    private val cache = ConcurrentHashMap<Int, Map<Int, EpisodeArt>>()

    /** [episodeLabels] are the season's labels; empty map when nothing is known. */
    suspend fun find(title: String, slug: String, seasonPath: String, episodeLabels: List<String>): Map<Int, EpisodeArt> =
        withContext(Dispatchers.IO) {
            val firstEpisode = episodeLabels.firstNotNullOfOrNull(::episodeNumber) ?: return@withContext emptyMap()
            val malId = malIds.malId(title, slug, seasonPath, firstEpisode) ?: return@withContext emptyMap()
            cache[malId] ?: load(malId).also { if (it.isNotEmpty()) cache[malId] = it }
        }

    private fun load(malId: Int): Map<Int, EpisodeArt> = runCatching {
        val request = Request.Builder().url("https://api.ani.zip/mappings?mal_id=$malId").build()
        client.newCall(request).execute().use { response ->
            if (response.isSuccessful) parseAniZip(response.body?.string().orEmpty()) else emptyMap()
        }
    }.getOrDefault(emptyMap())
}

/** ani.zip "episodes" -> by episode number. Keys are absolute numbers ("1089"); specials ("S1"…) are skipped. */
internal fun parseAniZip(body: String): Map<Int, EpisodeArt> {
    val episodes = Json.parseToJsonElement(body).jsonObject["episodes"] as? JsonObject ?: return emptyMap()
    return episodes.mapNotNull { (key, value) ->
        val number = key.toIntOrNull() ?: return@mapNotNull null
        val episode = value as? JsonObject ?: return@mapNotNull null
        val titles = episode["title"] as? JsonObject
        val title = listOf("en", "x-jat", "ja").firstNotNullOfOrNull { titles?.get(it)?.jsonPrimitive?.contentOrNull?.ifBlank { null } }
        val image = episode["image"]?.jsonPrimitive?.contentOrNull?.ifBlank { null }
        if (title == null && image == null) null else number to EpisodeArt(title, image)
    }.toMap()
}
