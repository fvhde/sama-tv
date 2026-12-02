package com.perso.samatv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parses a saved ani.zip answer (Blue Box season 2, MAL 61323). */
class EpisodeArtTest {

    @Test
    fun picturesAndTitlesByEpisodeNumber() {
        val art = parseAniZip(javaClass.getResource("/fixtures/anizip-61323.json")!!.readText())
        // 12 episodes listed; the ones not aired yet have no picture or title and are left out.
        assertEquals(8, art.size)
        assertEquals(null, art[12])
        assertEquals("Deja Vu", art[1]?.title)
        assertEquals("Admiration", art[2]?.title)
        assertTrue(art.values.all { it.imageUrl?.startsWith("https://") == true })
    }

    @Test
    fun episodeNumbersFromLabels() {
        assertEquals(1089, episodeNumber("Episode 1089"))
        assertEquals(null, episodeNumber("EggHead SP 1"))
    }
}
