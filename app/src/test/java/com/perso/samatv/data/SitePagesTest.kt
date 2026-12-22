package com.perso.samatv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SitePagesTest {

    private fun fixture(name: String) = javaClass.getResource("/fixtures/$name")!!.readText()

    @Test
    fun realPages() {
        for (page in listOf("home.html", "catalogue.html", "search.html", "one-piece.html", "one-piece-saison11-vostfr.html")) {
            assertTrue(page, SitePages.isSite(fixture(page)))
        }
    }

    /** Since 13/12/2026 every page of anime-sama.to redirects to anime-sama.to/transfert/. */
    @Test
    fun transferPage() {
        val html = fixture("transfert.html")
        assertFalse(SitePages.isSite(html))
        assertEquals("https://anime-sama.tv", SitePages.movedTo(html, "anime-sama.to"))
        assertEquals("https://anime-sama.tv", SitePages.movedTo(html, "www.anime-sama.to"))
    }

    @Test
    fun unrelatedPages() {
        assertFalse(SitePages.isSite("<html><title>Domain for sale</title><a href=\"/buy\">Buy</a></html>"))
        assertNull(SitePages.movedTo("<html>This domain is parked. https://anime-sama.si</html>", "anime-sama.si"))
        assertNull(SitePages.movedTo("<html>Visit https://example.com</html>", "anime-sama.si"))
    }

    @Test
    fun siteFile() {
        val text = """
            # Where Anime-Sama lives right now.
            https://anime-sama.tv
            anime-sama.new   # without https://
            https://anime-sama.tv/catalogue/

            not a url at all
        """
        assertEquals(listOf("https://anime-sama.tv", "https://anime-sama.new"), SitePages.parseSiteFile(text))
        assertEquals(emptyList<String>(), SitePages.parseSiteFile(""))
    }

    /** The site.txt shipped in the repository is readable by the app. */
    @Test
    fun repositorySiteFile() {
        val file = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.map { java.io.File(it, "site.txt") }.first { it.exists() }
        assertTrue(SitePages.parseSiteFile(file.readText()).isNotEmpty())
    }
}
