package com.perso.samatv.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Runs the AniList -> MyAnimeList matching on saved AniList answers (Dec 2026). */
class AnimeMatcherTest {

    private fun candidates(name: String): List<JsonObject> =
        Json.parseToJsonElement(javaClass.getResource("/fixtures/$name")!!.readText())
            .jsonObject["data"]!!.jsonObject["Page"]!!.jsonObject["media"]!!.jsonArray.map { it.jsonObject }

    @Test
    fun picksTheRightSeason() {
        val blueBox = candidates("anilist-blue-box.json")
        assertEquals(57181, AnimeMatcher.bestMalId(blueBox, "Blue Box", season = 1, episode = 3))
        assertEquals(61323, AnimeMatcher.bestMalId(blueBox, "Blue Box", season = 2, episode = 3))
    }

    @Test
    fun longRunningShowUsesOneEntry() {
        // Anime-Sama splits One Piece into sagas ("saison11") but numbers episodes absolutely.
        assertEquals(21, AnimeMatcher.bestMalId(candidates("anilist-one-piece.json"), "One Piece", season = 11, episode = 1089))
    }
}
