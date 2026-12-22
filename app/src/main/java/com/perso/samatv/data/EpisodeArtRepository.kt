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

/** Picture, title and details of one episode (ani.zip's summaries are in English). */
data class EpisodeArt(
    val title: String?,
    val imageUrl: String?,
    val overview: String? = null,
    val runtimeMinutes: Int? = null,
    /** "2026-10-04". */
    val airDate: String? = null,
) {
    /** "24 min · 4 oct. 2026". */
    val details: String?
        get() = listOfNotNull(runtimeMinutes?.let { "$it min" }, airDate?.let(::frenchDate)).joinToString(" · ").ifEmpty { null }
}

/** "4 oct." this year, "4 oct. 2025" otherwise. */
internal fun frenchDate(isoDate: String, currentYear: Int = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)): String? = runCatching {
    val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(isoDate) ?: return null
    val pattern = if (isoDate.take(4).toIntOrNull() == currentYear) "d MMM" else "d MMM yyyy"
    java.text.SimpleDateFormat(pattern, java.util.Locale.FRANCE).format(date)
}.getOrNull()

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
        val overview = listOf("overview", "summary").firstNotNullOfOrNull { episode[it]?.jsonPrimitive?.contentOrNull?.ifBlank { null } }
        val runtime = listOf("runtime", "length").firstNotNullOfOrNull { episode[it]?.jsonPrimitive?.contentOrNull?.toIntOrNull()?.takeIf { m -> m > 0 } }
        val airDate = listOf("airDate", "airdate").firstNotNullOfOrNull { episode[it]?.jsonPrimitive?.contentOrNull?.take(10)?.ifBlank { null } }
        if (title == null && image == null) null else number to EpisodeArt(title, image, overview, runtime, airDate)
    }.toMap()
}
