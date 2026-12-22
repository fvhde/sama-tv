package com.perso.samatv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The stream caught must be the host page's own, never the season page's preloaded player's. */
class StreamCatcherTest {

    private val site = "anime-sama.tv"
    private fun catcher() = StreamCatcher(siteHost = { site })

    @Test
    fun ignoresTheSeasonPagesPlayerUntilTheHostPageStarts() {
        val catcher = catcher()
        catcher.expect("https://uqload.vc/embed-abc.html")
        // The season page (still loaded) has the first host's player, which asks for its playlist.
        catcher.onRequest("https://cdn.first-host.net/master.m3u8", mapOf("Referer" to "https://first-host.net/"))
        catcher.onVideoSource("https://cdn.first-host.net/video.mp4")
        assertNull(catcher.stream)

        catcher.onPageStarted("https://uqload.vc/embed-abc.html")
        catcher.onRequest("https://cdn.uqload.vc/hls/master.m3u8", mapOf("Referer" to "https://uqload.vc/", "Accept" to "*/*"))
        assertEquals("https://cdn.uqload.vc/hls/master.m3u8", catcher.stream?.url)
        // Only Referer / Origin are kept for fetching it.
        assertEquals(mapOf("Referer" to "https://uqload.vc/"), catcher.stream?.headers)
    }

    @Test
    fun firstPlaylistWinsAndThePageIsTheDefaultReferer() {
        val catcher = catcher()
        catcher.expect("https://host.net/e/1")
        catcher.onPageStarted("https://host.net/e/1")
        catcher.onVideoSource("https://cdn.host.net/v.mp4")
        assertEquals("https://cdn.host.net/v.mp4", catcher.stream?.url)
        assertEquals(mapOf("Referer" to "https://host.net/e/1"), catcher.stream?.headers)

        catcher.onRequest("https://cdn.host.net/master.m3u8", emptyMap())
        catcher.onRequest("https://cdn.host.net/index-720.m3u8", emptyMap())
        // A playlist is preferred over the <video> URL, and the first one is the master.
        assertEquals("https://cdn.host.net/master.m3u8", catcher.stream?.url)
    }

    @Test
    fun catchesNothingOnceStoppedOrOnTheSite() {
        val catcher = catcher()
        catcher.expect("https://host.net/e/1")
        // A redirect back to the site itself (or a blank page) is not the host page.
        catcher.onPageStarted("about:blank")
        catcher.onPageStarted("https://anime-sama.tv/catalogue/x/saison1/vostfr/")
        catcher.onRequest("https://cdn.host.net/master.m3u8", emptyMap())
        assertNull(catcher.stream)

        catcher.onPageStarted("https://host.net/e/1")
        catcher.stop()
        catcher.onRequest("https://cdn.host.net/master.m3u8", emptyMap())
        assertNull(catcher.stream)
    }
}
