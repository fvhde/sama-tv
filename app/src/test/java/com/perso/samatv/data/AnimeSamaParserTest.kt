package com.perso.samatv.data

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs the parsers on pages saved from anime-sama.tv (22/12/2026). */
class AnimeSamaParserTest {

    private fun fixture(name: String, url: String): Document {
        val html = javaClass.getResource("/fixtures/$name")!!.readText()
        return Jsoup.parse(html, url)
    }

    @Test
    fun home() {
        val home = AnimeSamaParser.home(fixture("home.html", "https://anime-sama.tv/"))
        println("hero: " + home.hero.map { "${it.title} -> ${it.slug}/${it.seasonPath}" })
        home.sections.forEach { s -> println("section '${s.title}': ${s.items.size} — ${s.items.take(3).map { "${it.title} [${it.seasonPath}] ${it.subtitle}" }}") }

        assertTrue(home.hero.isNotEmpty())
        assertTrue(home.hero.all { it.imageUrl.startsWith("https://") })
        // Scans have their own row; the other rows stay animes only.
        val scans = home.sections.first { it.title.contains("scan", ignoreCase = true) }
        assertTrue(scans.items.isNotEmpty() && scans.items.all { "SCANS" in it.langs })
        assertFalse(home.sections.filter { it !== scans }.any { row -> row.items.any { "SCANS" in it.langs } })
        val latest = home.sections.first { it.title.startsWith("Derniers épisodes") }
        assertTrue(latest.items.isNotEmpty())
        assertTrue(latest.items.all { it.seasonPath != null && it.imageUrl.startsWith("https://") })
        // Weekly release calendar goes last.
        assertTrue(home.sections.last().title.startsWith("Sorties"))
    }

    @Test
    fun catalogue() {
        val page = AnimeSamaParser.catalogue(fixture("catalogue.html", "https://anime-sama.tv/catalogue/"), 1)
        println("catalogue: ${page.items.size} items, hasNext=${page.hasNext}, first=${page.items.take(3)}")
        assertTrue(page.items.size > 10)
        assertTrue(page.hasNext)

        val search = AnimeSamaParser.catalogue(fixture("search.html", "https://anime-sama.tv/catalogue/?search=naruto"), 1)
        println("search naruto: ${search.items.map { it.title }}")
        assertTrue(search.items.any { it.slug == "naruto" })
    }

    @Test
    fun details() {
        val d = AnimeSamaParser.details(fixture("one-piece.html", "https://anime-sama.tv/catalogue/one-piece/"), "one-piece")
        println("details: ${d.title} | ${d.meta} | ${d.genres} | backdrop=${d.backdropUrl} | thumb=${d.thumbUrl}")
        d.seasons.forEach { println("  season ${it.name} -> ${it.path}") }

        assertEquals("One Piece", d.title)
        assertTrue("Action" in d.genres)
        assertTrue(d.synopsis.startsWith("Il fut un temps"))
        assertEquals("saison1/vostfr", d.seasons.first().path)
        assertTrue(d.seasons.any { it.path == "film/vostfr" })
        assertFalse(d.seasons.any { it.path == "url" || it.name == "nom" || it.path.startsWith("scan") })
        assertEquals(listOf("scan/vf", "scan_noir-et-blanc/vf"), d.scans.map { it.path })
        assertEquals("Scans (couleur)", d.scans.first().name)
    }

    @Test
    fun scanChapters() {
        val doc = fixture("one-piece-scan-vf.html", "https://anime-sama.tv/catalogue/one-piece/scan/vf/")
        val name = AnimeSamaParser.scanWorkName(doc)
        assertEquals("One Piece Couleur", name)
        val pages = javaClass.getResource("/fixtures/one-piece-scan-vf-pages.json")!!.readText()
        val chapters = AnimeSamaParser.scanChapters(doc, name!!, pages)!!
        println("scans: ${chapters.labels.size} chapters (${chapters.labels.first()} .. ${chapters.labels.last()}), chapter 1 = ${chapters.pageCount(0)} pages")
        assertEquals("Chapitre 1", chapters.labels.first())
        assertEquals(55, chapters.pageCount(0))
        assertEquals(chapters.pages.keys.max(), chapters.labels.size)
    }

    @Test
    fun searchFindsScanOnlyWorks() {
        val page = AnimeSamaParser.catalogue(fixture("search-berserk.html", "https://anime-sama.tv/catalogue/?search=berserk"), 1)
        println("search berserk: ${page.items.map { "${it.title} ${it.langs}" }}")
        assertTrue(page.items.any { it.slug == "berserk" })
        assertTrue(page.items.any { "SCANS" in it.langs })
    }

    @Test
    fun episodes() {
        val url = "https://anime-sama.tv/catalogue/one-piece/saison11/vostfr/"
        val eps = AnimeSamaParser.episodes(fixture("one-piece-saison11-vostfr.html", url), url)!!
        println("episodes: ${eps.labels.size} (${eps.labels.first()} .. ${eps.labels.last()}), players=${eps.players}")

        // The page's last live calls are resetListe(); creerListe(1089, 1155);
        assertEquals(67, eps.labels.size)
        assertEquals("Episode 1089", eps.labels.first())
        assertEquals("Episode 1155", eps.labels.last())
        assertEquals(7, eps.players.size)
        assertFalse(eps.players.any { it.startsWith("Lecteur ") })
    }

    @Test
    fun episodeLabelsWithSpecials() {
        val code = """
            resetListe();
            creerListe(1, 3);
            newSPF("Récap");
            finirListe(4);
        """
        assertEquals(listOf("Episode 1", "Episode 2", "Episode 3", "Récap", "Episode 4", "Episode 5"), EpisodeLabels.build(code, 6))
        assertEquals(listOf("Episode 1", "Episode 2"), EpisodeLabels.build("", 2))
    }
}
