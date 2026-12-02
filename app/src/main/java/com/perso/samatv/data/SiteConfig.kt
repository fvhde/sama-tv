package com.perso.samatv.data

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup

/**
 * Anime-Sama moves between domains regularly (.fr -> .org -> .si -> .to ...). The live domain is
 * found, in order, from:
 *  1. the last domain that worked (remembered across launches),
 *  2. the official status page anime-sama.pw ("Accéder à Anime-Sama" link + its domain list),
 *  3. a built-in list of known domains, which redirect to the live one.
 * It is checked at launch, again whenever requests start failing, and requests that get redirected
 * to another Anime-Sama domain switch the app to it.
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
        val candidates = (statusPageCandidates() + KNOWN_DOMAINS).distinct()
        for (candidate in candidates) {
            val landed = probe(candidate) ?: continue
            save(landed)
            break
        }
        checked = true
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

    /** Returns "https://<host>" where [url] lands after redirects, if that is the real site. */
    private suspend fun probe(url: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.peekBody(512 * 1024).string()
                if (!body.contains("Anime-Sama", ignoreCase = true) || !body.contains("/catalogue")) return@use null
                val landed = response.request.url
                "${landed.scheme}://${landed.host}"
            }
        }.getOrNull()
    }

    private fun save(url: String) {
        baseUrl = url
        prefs.edit().putString(KEY_BASE_URL, url).apply()
    }

    private companion object {
        const val KEY_BASE_URL = "base_url"
        const val DEFAULT_BASE_URL = "https://anime-sama.to"
        const val STATUS_PAGE = "https://anime-sama.pw/"
        /** `{ name: 'anime-sama.si' }` entries of the status page's domain table. */
        val STATUS_DOMAIN = Regex("""name:\s*['"]([a-z0-9.-]*anime-sama[a-z0-9.-]*)['"]""")
        val KNOWN_DOMAINS = listOf(
            "https://anime-sama.si",
            "https://anime-sama.to",
            "https://anime-sama.tv",
            "https://anime-sama.org",
            "https://anime-sama.fr",
            "https://anime-sama.eu",
        )
    }
}
