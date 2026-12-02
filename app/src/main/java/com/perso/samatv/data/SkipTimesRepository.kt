package com.perso.samatv.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.OkHttpClient
import okhttp3.Request

data class Interval(val start: Double, val end: Double)

/** [found] is false when nothing is known about this episode (the player then guesses). */
data class SkipTimes(val intro: Interval?, val credits: Interval?, val found: Boolean)

/** "Episode 12" -> 12; null for specials ("Episode 12.5", "EggHead SP 1"). */
fun episodeNumber(label: String): Int? = Regex("""Episode (\d+)""").matchEntire(label.trim())?.groupValues?.get(1)?.toIntOrNull()

/**
 * Finds the MyAnimeList id of an Anime-Sama season (title + "saisonN") through AniList's API,
 * cached per season. Used to look up skip times and episode pictures.
 */
class MalIdResolver(context: Context, private val client: OkHttpClient) {

    private val prefs = context.getSharedPreferences("skip", Context.MODE_PRIVATE)
    /** Anime seasons with no MyAnimeList match this session: don't search them again. */
    private val unmatched: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * Blocking: call it off the main thread. [episode] is one episode number of that season (it
     * helps pick the right entry). Only regular seasons ("saison2/vostfr") are matched: films, OAVs
     * and specials aren't numbered the same way.
     */
    fun malId(title: String, slug: String, seasonPath: String, episode: Int): Int? {
        val base = seasonPath.substringBefore('/')
        val season = SEASON_PATH.matchEntire(base)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val cacheKey = "$slug|$base"
        prefs.getInt(cacheKey, 0).takeIf { it > 0 }?.let { return it }
        if (cacheKey in unmatched) return null
        val body = buildJsonObject {
            put("query", ANILIST_SEARCH)
            put("variables", buildJsonObject { put("search", title) })
        }.toString()
        val request = Request.Builder()
            .url("https://graphql.anilist.co")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        val candidates = runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                Json.parseToJsonElement(response.body?.string().orEmpty())
                    .jsonObject["data"]!!.jsonObject["Page"]!!.jsonObject["media"]!!.jsonArray.map { it.jsonObject }
            }
        }.getOrNull() ?: return null
        val id = AnimeMatcher.bestMalId(candidates, title, season, episode)
        if (id == null) unmatched += cacheKey else prefs.edit().putInt(cacheKey, id).apply()
        return id
    }

    private companion object {
        const val ANILIST_SEARCH =
            "query(\$search: String) { Page(perPage: 15) { media(search: \$search, type: ANIME) " +
                "{ idMal format episodes title { romaji english native } synonyms } } }"
        val SEASON_PATH = Regex("""saison(\d+)""")
    }
}

/** Opening / ending timestamps from AniSkip (crowd-sourced, keyed by MyAnimeList id). */
class SkipTimesRepository(private val client: OkHttpClient, private val malIds: MalIdResolver) {

    suspend fun find(title: String, slug: String, seasonPath: String, episodeLabel: String, durationSec: Double): SkipTimes? =
        withContext(Dispatchers.IO) {
            val episode = episodeNumber(episodeLabel) ?: return@withContext null
            val malId = malIds.malId(title, slug, seasonPath, episode) ?: return@withContext null
            skipTimes(malId, episode, durationSec)
        }

    private fun skipTimes(malId: Int, episode: Int, durationSec: Double): SkipTimes {
        val url = "https://api.aniskip.com/v2/skip-times/$malId/$episode".toHttpUrl().newBuilder()
            .apply { listOf("op", "ed", "mixed-op", "mixed-ed").forEach { addQueryParameter("types[]", it) } }
            .addQueryParameter("episodeLength", durationSec.toInt().toString())
            .build()
        val results = runCatching { getJson(url.toString())["results"]?.jsonArray }.getOrNull()
            ?: return SkipTimes(null, null, found = false)
        fun interval(vararg types: String): Interval? = results.map { it.jsonObject }
            .firstOrNull { it["skipType"]?.jsonPrimitive?.contentOrNull in types }
            ?.get("interval")?.jsonObject
            ?.let { i ->
                val start = i["startTime"]?.jsonPrimitive?.doubleOrNull ?: return@let null
                val end = i["endTime"]?.jsonPrimitive?.doubleOrNull ?: return@let null
                Interval(start, end)
            }
        return SkipTimes(intro = interval("op", "mixed-op"), credits = interval("ed", "mixed-ed"), found = true)
    }

    private fun getJson(url: String): JsonObject =
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            // AniSkip answers 404 when it has nothing for the episode.
            if (!response.isSuccessful) error("HTTP ${response.code}")
            Json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
        }

}

/** Picks the AniList result that is the same show and season as an Anime-Sama title. */
internal object AnimeMatcher {
    private val SERIES_FORMATS = setOf("TV", "TV_SHORT", "ONA")
    private val SEASON_NUMBER = Regex("""(\d+)(?:st|nd|rd|th) season|season (\d+)""", RegexOption.IGNORE_CASE)
    private val SEASON_MARKER = Regex("""\d+(?:st|nd|rd|th) season|season \d+|part \d+|cour \d+""")
    private val TRAILING_NUMBER = Regex("""\s(\d)$""")
    private val NON_ALNUM = Regex("[^a-z0-9]+")

    fun bestMalId(candidates: List<JsonObject>, title: String, season: Int, episode: Int): Int? =
        candidates
            .filter { it["idMal"]?.jsonPrimitive?.intOrNull != null }
            .map { it to score(it, title, season, episode) }
            .filter { it.second > 0.3 }
            .maxByOrNull { it.second }
            ?.first
            ?.get("idMal")?.jsonPrimitive?.intOrNull

    /** How well an AniList result matches: same title words, same season, enough episodes. */
    private fun score(anime: JsonObject, title: String, season: Int, episode: Int): Double {
        val titles = buildList {
            anime["title"]?.jsonObject?.values?.mapNotNull { it.jsonPrimitive.contentOrNull }?.let(::addAll)
            anime["synonyms"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }?.let(::addAll)
        }.distinct()
        if (titles.isEmpty()) return 0.0
        val wanted = words(title)
        val similarity = titles.maxOf { jaccard(words(it), wanted) }
        if (similarity < 0.5) return 0.0
        val candidateSeason = titles.mapNotNull(::seasonOf).maxOrNull() ?: 1
        val episodes = anime["episodes"]?.jsonPrimitive?.intOrNull
        val format = anime["format"]?.jsonPrimitive?.contentOrNull
        var score = similarity
        score += if (candidateSeason == season) 0.4 else -0.6
        if (episodes != null && episodes > 0 && episode > episodes) score -= 1.0
        if (format !in SERIES_FORMATS) score -= 0.3
        return score
    }

    private fun words(s: String): Set<String> =
        s.lowercase().replace(SEASON_MARKER, " ").split(NON_ALNUM).filter { it.isNotBlank() }.toSet()

    private fun jaccard(a: Set<String>, b: Set<String>): Double =
        if (a.isEmpty() || b.isEmpty()) 0.0 else (a intersect b).size.toDouble() / (a union b).size

    private fun seasonOf(title: String): Int? {
        SEASON_NUMBER.find(title)?.let { m -> return m.groupValues.drop(1).first { it.isNotEmpty() }.toInt() }
        return when {
            title.trimEnd().endsWith(" III") -> 3
            title.trimEnd().endsWith(" II") -> 2
            else -> TRAILING_NUMBER.find(title.trim())?.groupValues?.get(1)?.toIntOrNull()
        }
    }

}
