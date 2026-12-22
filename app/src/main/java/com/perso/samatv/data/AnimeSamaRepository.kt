package com.perso.samatv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URI
import java.net.URLEncoder

/**
 * Reads Anime-Sama's public HTML pages (home, catalogue, anime page, season page) and turns
 * them into models for the TV UI. Video links are not resolved here: playback goes through
 * the site's own season page in a WebView (see PlayerActivity).
 */
class AnimeSamaRepository(
    private val client: OkHttpClient,
    private val site: SiteConfig,
) {

    class NotFoundException(url: String) : IOException("Page introuvable : $url")

    suspend fun home(): HomeData = AnimeSamaParser.home(document("/"))

    suspend fun catalogue(query: String, page: Int): CataloguePage {
        val q = URLEncoder.encode(query, "UTF-8")
        // Animes and works that only have scans.
        return AnimeSamaParser.catalogue(document("/catalogue/?search=$q&page=$page"), page)
    }

    /** The chapters of a scan panel ("scan/vf"), or null if it doesn't exist. */
    suspend fun scanChapters(slug: String, scanPath: String): ScanChapters? {
        val doc = try {
            document("/catalogue/$slug/$scanPath/")
        } catch (e: NotFoundException) {
            return null
        }
        val workName = AnimeSamaParser.scanWorkName(doc) ?: return null
        val json = withContext(Dispatchers.IO) {
            val url = site.url("/s2/scans/get_nb_chap_et_img.php?oeuvre=" + URLEncoder.encode(workName, "UTF-8").replace("+", "%20"))
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code} pour $url")
                response.body?.string().orEmpty()
            }
        }
        return AnimeSamaParser.scanChapters(doc, workName, json)
    }

    /** Where page [page] (1-based) of chapter [index] (0-based) is. */
    fun scanPageUrl(workName: String, index: Int, page: Int): String =
        site.url("/s2/scans/" + URLEncoder.encode(workName, "UTF-8").replace("+", "%20") + "/${index + 1}/$page.jpg")

    suspend fun details(slug: String): AnimeDetails = AnimeSamaParser.details(document("/catalogue/$slug/"), slug)

    /** Returns null when the season does not exist in that language (404 or no episode list). */
    suspend fun episodes(slug: String, seasonPath: String): SeasonEpisodes? {
        val path = "/catalogue/$slug/$seasonPath/"
        val doc = try {
            document(path)
        } catch (e: NotFoundException) {
            return null
        }
        return AnimeSamaParser.episodes(doc, site.url(path))
    }

    private suspend fun document(path: String): Document {
        site.ensureResolved()
        return try {
            fetch(path)
        } catch (e: NotFoundException) {
            throw e
        } catch (e: IOException) {
            // Domain gone, seized or parked: find the live one and try again.
            if (site.rediscover()) fetch(path) else throw e
        }
    }

    private suspend fun fetch(path: String): Document = withContext(Dispatchers.IO) {
        val url = site.url(path)
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            val html = response.body?.string().orEmpty()
            val isAnimeSama = html.contains("Anime-Sama", ignoreCase = true)
            if (response.code == 404 && isAnimeSama) throw NotFoundException(url)
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} pour $url")
            // Also catches the "Anime-Sama déménage sur …" page a retired domain sends every page to.
            if (!SitePages.isSite(html)) throw IOException("$url ne renvoie plus Anime-Sama")
            site.adopt(response.request.url)
            Jsoup.parse(html, response.request.url.toString())
        }
    }
}

/** Pure HTML -> model parsing, kept apart from the network so it can be tested on saved pages. */
internal object AnimeSamaParser {

    fun home(doc: Document): HomeData {
        val hero = doc.select("div.ak-slide:not([aria-hidden])")
            .mapNotNull(::parseSlide)
            .distinctBy { it.slug }

        // Section titles are <h2> elements and their cards follow them in document order.
        val sections = mutableListOf<HomeSection>()
        var title: String? = null
        var items = mutableListOf<AnimeCard>()
        fun flush() {
            val t = title ?: return
            if (items.isEmpty() || t.startsWith("Reprenez", ignoreCase = true)) return
            sections += HomeSection(t, items.distinctBy { it.slug to it.seasonPath })
        }
        for (el in doc.body().allElements) {
            if (el.tagName() == "h2" && !el.hasClass("ak-slide-title")) {
                flush()
                title = sectionTitle(el)
                items = mutableListOf()
            } else if (el.hasClass("as-carte") && title != null) {
                // Scan cards only in the scans section (the release calendar mixes both).
                parseCard(el, allowScans = title.orEmpty().contains("scan", ignoreCase = true))?.let(items::add)
            }
        }
        flush()

        val (daily, others) = sections.partition { it.title.startsWith("Sorties", ignoreCase = true) }
        return HomeData(hero, others + daily)
    }

    fun catalogue(doc: Document, page: Int): CataloguePage {
        val items = doc.select("div.as-carte").mapNotNull { parseCard(it, allowScans = true) }.distinctBy { it.slug }
        val hasNext = doc.select("a[href*=page=${page + 1}]").isNotEmpty()
        return CataloguePage(items, hasNext)
    }

    fun details(doc: Document, slug: String): AnimeDetails {
        val scripts = stripJsComments(doc.select("script").joinToString("\n") { it.data() })
        val seasons = SEASON_PANEL.findAll(scripts)
            .map { Season(name = it.groupValues[1].trim(), path = it.groupValues[2].trim().trim('/')) }
            .filter { it.path.isNotEmpty() && it.path != "url" && !it.path.startsWith("scan") }
            .distinctBy { it.path }
            .toList()
        val scans = SCAN_PANEL.findAll(scripts)
            .map { Season(name = it.groupValues[1].trim(), path = it.groupValues[2].trim().trim('/')) }
            .filter { it.path.isNotEmpty() && it.path != "url" && it.name != "nom" }
            .distinctBy { it.path }
            .toList()
        val genres = doc.select("script[type=application/ld+json]").firstNotNullOfOrNull { script ->
            runCatching {
                Json.parseToJsonElement(script.data()).jsonObject["genre"]?.jsonArray?.map { it.jsonPrimitive.content }
            }.getOrNull()
        }.orEmpty()

        return AnimeDetails(
            slug = slug,
            title = doc.selectFirst("#titreOeuvre")?.text()?.trim().orEmpty().ifEmpty { slug },
            altTitles = doc.selectFirst("#titreAlter")?.text().orEmpty(),
            meta = doc.selectFirst(".oe-meta")?.text().orEmpty().replace("·", " · ").replace(Regex("\\s+"), " "),
            synopsis = doc.selectFirst("#synopsisText")?.text().orEmpty(),
            genres = genres,
            backdropUrl = doc.selectFirst("meta[property=og:image]")?.attr("content").orEmpty(),
            thumbUrl = doc.selectFirst("#imgOeuvre")?.absUrl("src").orEmpty(),
            seasons = seasons,
            scans = scans,
        )
    }

    /** The name the scan images are filed under (the scan page's title, as scans.js reads it). */
    fun scanWorkName(doc: Document): String? =
        doc.selectFirst("#titreOeuvre")?.html()?.trim()?.ifEmpty { null }

    /** [pagesJson]: get_nb_chap_et_img.php's {"1": 57, "2": 25, …} (chapter folder -> pages). */
    fun scanChapters(doc: Document, workName: String, pagesJson: String): ScanChapters? {
        val pages = runCatching {
            Json.parseToJsonElement(pagesJson).jsonObject.mapNotNull { (key, value) ->
                val chapter = key.toIntOrNull() ?: return@mapNotNull null
                val count = value.jsonPrimitive.content.toIntOrNull() ?: return@mapNotNull null
                chapter to count
            }.toMap()
        }.getOrNull() ?: return null
        // As scans.js: the last chapter is the highest folder number, even if some are missing.
        val count = pages.keys.maxOrNull() ?: return null
        val scripts = stripJsComments(doc.select("script").joinToString("\n") { it.data() })
        return ScanChapters(workName, EpisodeLabels.build(scripts, count, prefix = "Chapitre "), pages)
    }

    fun episodes(doc: Document, seasonUrl: String): SeasonEpisodes? {
        val scripts = doc.select("script").joinToString("\n") { it.data() }

        // `var eps1 = ["lien:104954", ...]` — one array per player, one entry per episode.
        val arrays = EPS_ARRAY.findAll(scripts)
            .map { m -> m.groupValues[1].toInt() to STRING_LITERAL.findAll(m.groupValues[2]).map { it.stringValue() }.toList() }
            .sortedBy { it.first }
            .map { it.second }
            .toList()
        if (arrays.isEmpty() || arrays.first().isEmpty()) return null

        // `var epsMeta = {"104954": ["vidmoly.to"], ...}` — host name of each link.
        val meta = EPS_META.find(scripts)?.let { runCatching { Json.parseToJsonElement(it.groupValues[1]).jsonObject }.getOrNull() }
        val players = arrays.mapIndexed { i, entries ->
            // Name a player after the host most of its episodes use (not every link is in epsMeta).
            entries.mapNotNull { playerName(it, meta) }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
                ?: "Lecteur ${i + 1}"
        }

        return SeasonEpisodes(
            seasonUrl = seasonUrl,
            labels = EpisodeLabels.build(stripJsComments(scripts), arrays.first().size),
            players = players,
        )
    }

    private fun parseCard(el: Element, allowScans: Boolean = false): AnimeCard? {
        val isAnime = el.hasClass("as-carte-anime") || el.selectFirst(".as-badge-anime") != null
        val isScan = el.hasClass("as-carte-scan") || el.selectFirst(".as-badge-scan, .as-badge-webtoon") != null
        if (!isAnime && !(allowScans && isScan)) return null
        val slug = slugOf(el.attr("data-url")) ?: return null
        val href = el.selectFirst("a.as-carte-lien")?.attr("href").orEmpty()
        return AnimeCard(
            slug = slug,
            title = el.attr("data-nom").trim().ifEmpty { el.selectFirst(".as-carte-titre")?.text().orEmpty() },
            imageUrl = el.selectFirst(".as-carte-image img")?.absUrl("src")?.ifEmpty { null } ?: el.attr("data-img"),
            subtitle = el.selectFirst(".as-carte-info span")?.text()?.ifBlank { null },
            seasonPath = seasonPathOf(href, slug),
            langs = (el.select(".as-drapeau img").map { it.attr("alt").uppercase() } + el.classNames().filter { it == "VF" || it == "VOSTFR" })
                .filter { it == "VF" || it == "VOSTFR" }
                .distinct() + listOfNotNull("SCANS".takeIf { isScan && !isAnime }),
        )
    }

    private fun parseSlide(el: Element): HeroSlide? {
        val href = (el.selectFirst("a.ak-slide-cta[href*=/catalogue/]") ?: el.selectFirst("a[href*=/catalogue/]"))
            ?.attr("href") ?: return null
        val slug = slugOf(href) ?: return null
        val img = el.selectFirst(".ak-slide-bg img") ?: return null
        return HeroSlide(
            slug = slug,
            title = el.selectFirst(".ak-slide-title")?.text().orEmpty(),
            synopsis = el.selectFirst(".ak-slide-synopsis")?.text().orEmpty(),
            genres = el.select(".ak-genre-tag").map { it.text() },
            imageUrl = largestSrc(img) ?: img.absUrl("src"),
            seasonPath = seasonPathOf(href, slug),
        )
    }

    private fun sectionTitle(h2: Element): String {
        val raw = h2.selectFirst(".titre-long")?.text()
            ?: h2.ownText().ifBlank { h2.text().removeSuffix("Voir tout") }
        return raw.trim().replaceFirstChar { it.titlecase() }
    }

    private fun largestSrc(img: Element): String? {
        val best = img.attr("srcset").split(',')
            .mapNotNull { candidate ->
                val parts = candidate.trim().split(Regex("\\s+"))
                val url = parts.firstOrNull()?.ifBlank { null } ?: return@mapNotNull null
                url to (parts.getOrNull(1)?.removeSuffix("w")?.toIntOrNull() ?: 0)
            }
            .maxByOrNull { it.second }
            ?.first ?: return null
        return runCatching { URI(img.baseUri()).resolve(best).toString() }.getOrNull()
    }

    private fun playerName(entry: String, meta: JsonObject?): String? =
        if (entry.startsWith("lien:")) {
            meta?.get(entry.removePrefix("lien:"))?.jsonArray?.firstOrNull()?.jsonPrimitive?.content
        } else {
            entry.toHttpUrlOrNull()?.host?.removePrefix("www.")
        }

    private val SLUG = Regex("/catalogue/([^/?#]+)")
    private val SCAN_PANEL = Regex("""panneauScan\(\s*"([^"]*)"\s*,\s*"([^"]*)"\s*\)""")
    private val SEASON_PANEL = Regex("""panneauAnime\(\s*"([^"]*)"\s*,\s*"([^"]*)"\s*\)""")
    private val EPS_ARRAY = Regex("""var\s+eps(\d+)\s*=\s*\[(.*?)\]\s*;""", RegexOption.DOT_MATCHES_ALL)
    private val EPS_META = Regex("""var\s+epsMeta\s*=\s*(\{.*?\})\s*;""", RegexOption.DOT_MATCHES_ALL)
    private val STRING_LITERAL = Regex(""""([^"]*)"|'([^']*)'""")

    private fun MatchResult.stringValue(): String = groupValues[1].ifEmpty { groupValues[2] }

    private fun slugOf(url: String): String? = SLUG.find(url)?.groupValues?.get(1)

    /** "/catalogue/blue-box/saison2/vostfr/" -> "saison2/vostfr". */
    private fun seasonPathOf(href: String, slug: String): String? =
        href.substringAfter("/catalogue/$slug/", "").trim('/').takeIf { '/' in it }
}
