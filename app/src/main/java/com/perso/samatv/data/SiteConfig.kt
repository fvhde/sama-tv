package com.perso.samatv.data

import android.content.Context
import android.os.SystemClock
import com.perso.samatv.update.AppUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup

/**
 * Anime-Sama moves between domains regularly (.fr -> .org -> .si -> .to -> .tv ...). The live domain is
 * found, in order, from:
 *  1. the last domain that worked (remembered across launches),
 *  2. site.txt in the app's GitHub repository, which the maintainer can edit when the app no longer
 *     finds the site on its own, without having to publish a new version,
 *  3. the official status page anime-sama.pw ("Accéder à Anime-Sama" link + its domain list),
 *  4. a built-in list of known domains, which redirect to the live one.
 * A retired domain may instead send every page to an "Anime-Sama déménage sur …" page: the domain
 * it names is followed. It is checked at launch, again whenever requests start failing, and requests
 * that get redirected to another Anime-Sama domain switch the app to it.
 */
class SiteConfig(context: Context, private val client: OkHttpClient) {

    private val prefs = context.getSharedPreferences("site", Context.MODE_PRIVATE)
    private val mutex = Mutex()

    @Volatile private var checked = false
    @Volatile private var lastDiscovery = 0L

    @Volatile var baseUrl: String = prefs.getString(KEY_BASE_URL, null) ?: DEFAULT_BASE_URL
        private set

    val host: String get() = baseUrl.toHttpUrl().host

    fun url(path: String): String = baseUrl + "/" + path.trimStart('/')

    /** Before the first request of the session: make sure the remembered domain still works. */
    suspend fun ensureResolved() {
        if (!checked) discover(trustCurrent = true)
    }

    /** The current domain stopped answering properly: look for the live one. True if it changed. */
    suspend fun rediscover(): Boolean {
        val before = baseUrl
        discover(trustCurrent = false)
        return baseUrl != before
    }

    /** A request was redirected to another Anime-Sama domain: follow it. */
    fun adopt(landed: HttpUrl) {
        if (landed.host != host && landed.host.contains("anime-sama")) save("${landed.scheme}://${landed.host}")
    }

    private suspend fun discover(trustCurrent: Boolean) = mutex.withLock {
        if (trustCurrent && checked) return@withLock
        // Several failing requests in a row would each trigger a discovery: one is enough.
        if (!trustCurrent && SystemClock.elapsedRealtime() - lastDiscovery < 20_000) return@withLock
        lastDiscovery = SystemClock.elapsedRealtime()

        if (trustCurrent) probe(baseUrl)?.let {
            save(it)
            checked = true
            return@withLock
        }
        val candidates = (siteFileCandidates() + statusPageCandidates() + KNOWN_DOMAINS).distinct()
        for (candidate in candidates) {
            val landed = probe(candidate) ?: continue
            save(landed)
            break
        }
        checked = true
    }

    /** The addresses listed in site.txt on GitHub (nothing if it can't be read). */
    private suspend fun siteFileCandidates(): List<String> = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(Request.Builder().url(SITE_FILE).build()).execute().use { response ->
                if (!response.isSuccessful) return@use emptyList()
                SitePages.parseSiteFile(response.body?.string().orEmpty())
            }
        }.getOrDefault(emptyList())
    }

    /** The official link first, then the domains the status page monitors. */
    private suspend fun statusPageCandidates(): List<String> = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(Request.Builder().url(STATUS_PAGE).build()).execute().use { response ->
                if (!response.isSuccessful) return@use emptyList()
                val html = response.body?.string().orEmpty()
                val doc = Jsoup.parse(html, STATUS_PAGE)
                val official = doc.select("a.btn-primary[href], a[href]:contains(Accéder)").map { it.absUrl("href") }
                val monitored = STATUS_DOMAIN.findAll(html).map { "https://${it.groupValues[1]}" }
                (official + monitored).filter { it.startsWith("http") && !it.contains("anime-sama.pw") }
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Returns "https://<host>" where [url] lands after redirects, if that is the real site. A
     * "moved to anime-sama.xx" page is followed to the domain it names (a few hops at most).
     */
    private suspend fun probe(url: String, hops: Int = 3): String? {
        val (landed, body) = withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    response.request.url to response.peekBody(512 * 1024).string()
                }
            }.getOrNull()
        } ?: return null
        if (SitePages.isSite(body)) return "${landed.scheme}://${landed.host}"
        val next = SitePages.movedTo(body, landed.host) ?: return null
        return if (hops > 0) probe(next, hops - 1) else null
    }

    private fun save(url: String) {
        baseUrl = url
        prefs.edit().putString(KEY_BASE_URL, url).apply()
    }

    private companion object {
        const val KEY_BASE_URL = "base_url"
        const val DEFAULT_BASE_URL = "https://anime-sama.tv"
        const val STATUS_PAGE = "https://anime-sama.pw/"
        const val SITE_FILE = "https://raw.githubusercontent.com/${AppUpdater.REPOSITORY}/main/site.txt"
        /** `{ name: 'anime-sama.si' }` entries of the status page's domain table. */
        val STATUS_DOMAIN = Regex("""name:\s*['"]([a-z0-9.-]*anime-sama[a-z0-9.-]*)['"]""")
        val KNOWN_DOMAINS = listOf(
            "https://anime-sama.tv",
            "https://anime-sama.to",
            "https://anime-sama.si",
            "https://anime-sama.org",
            "https://anime-sama.fr",
            "https://anime-sama.eu",
        )
    }
}

/** Tells Anime-Sama's real pages apart from the other pages its domains can serve. */
internal object SitePages {

    /**
     * A real page of the site: it names Anime-Sama and links to the catalogue. A parked or seized
     * domain, or the "Anime-Sama déménage sur …" page of a retired one, does not link to it.
     */
    fun isSite(html: String): Boolean = html.contains("Anime-Sama", ignoreCase = true) && CATALOGUE_LINK.containsMatchIn(html)

    /**
     * The "https://<host>" of the Anime-Sama domain a page served on [fromHost] points to, e.g. the
     * "Anime-Sama déménage sur anime-sama.tv" page every page of anime-sama.to redirects to since 13/12/2026.
     */
    fun movedTo(html: String, fromHost: String): String? {
        if (!html.contains("Anime-Sama", ignoreCase = true)) return null
        val from = fromHost.removePrefix("www.")
        return SITE_URL.findAll(html)
            .map { it.groupValues[1].lowercase().removePrefix("www.") }
            .firstOrNull { it != from && it != "anime-sama.pw" }
            ?.let { "https://$it" }
    }

    /**
     * The addresses in site.txt: one per line, "https://anime-sama.tv" or just "anime-sama.tv";
     * blank lines and "#" comments are ignored.
     */
    fun parseSiteFile(text: String): List<String> = text.lineSequence()
        .map { it.substringBefore('#').trim() }
        .filter { it.isNotEmpty() }
        .mapNotNull { (if ("://" in it) it else "https://$it").toHttpUrlOrNull() }
        .map { "${it.scheme}://${it.host}" }
        .distinct()
        .toList()

    private val CATALOGUE_LINK = Regex("""href=["'][^"']*/catalogue""")
    private val SITE_URL = Regex("""https?://((?:www\.)?anime-sama\.[a-z]{2,})(?![a-z0-9.-])""", RegexOption.IGNORE_CASE)
}
