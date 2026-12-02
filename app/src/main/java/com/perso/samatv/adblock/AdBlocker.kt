package com.perso.samatv.adblock

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Host-based blocker for the playback WebView, in the spirit of a hosts file:
 * a built-in list of ad / pop-under networks, plus the StevenBlack unified hosts list
 * (downloaded once a week and cached on disk).
 *
 * Popups and click-hijacking redirects are handled separately in PlayerActivity.
 */
class AdBlocker(context: Context) {

    private val cacheFile = File(context.filesDir, "adblock-hosts.txt")

    @Volatile private var remote: Set<String> = emptySet()

    suspend fun load(client: OkHttpClient) = withContext(Dispatchers.IO) {
        if (cacheFile.exists()) remote = cacheFile.useLines { parse(it) }
        val stale = !cacheFile.exists() || System.currentTimeMillis() - cacheFile.lastModified() > MAX_AGE_MS
        if (!stale) return@withContext
        runCatching {
            client.newCall(Request.Builder().url(HOSTS_URL).build()).execute().use { response ->
                if (!response.isSuccessful) return@use
                val text = response.body?.string() ?: return@use
                cacheFile.writeText(text)
                remote = parse(text.lineSequence())
            }
        }
    }

    /** Whether a sub-resource request from the WebView should be answered with an empty body. */
    fun shouldBlock(url: Uri, siteHost: String): Boolean {
        val host = url.host?.lowercase() ?: return false
        if (host == siteHost || host.endsWith(".$siteHost")) {
            // The site serves its own ad frames from /pub/.
            return url.path.orEmpty().startsWith("/pub/")
        }
        return isAdHost(host)
    }

    fun isAdHost(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        if (matches(h, ALLOWED)) return false
        val remote = remote
        return matches(h) { it in BUILT_IN || it in remote }
    }

    private fun matches(host: String, set: Set<String>) = matches(host) { it in set }

    /** Checks the host and each parent domain: a.b.example.com, b.example.com, example.com. */
    private inline fun matches(host: String, test: (String) -> Boolean): Boolean {
        var h = host
        while (true) {
            if (test(h)) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
        }
    }

    private fun parse(lines: Sequence<String>): Set<String> {
        val out = HashSet<String>(120_000)
        for (raw in lines) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val parts = line.split(WHITESPACE)
            if (parts.size < 2 || (parts[0] != "0.0.0.0" && parts[0] != "127.0.0.1")) continue
            val host = parts[1].lowercase()
            if ('.' in host && host != "0.0.0.0") out += host
        }
        return out
    }

    private companion object {
        const val HOSTS_URL = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"
        const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
        val WHITESPACE = Regex("\\s+")

        /** Video hosts used by Anime-Sama: never block these even if a list does. */
        val ALLOWED = setOf(
            "vidmoly.to", "vidmoly.net", "vidmoly.me", "sibnet.ru", "sendvid.com", "voe.sx",
            "uqload.vc", "uqload.to", "uqload.com", "embed4me.com", "ansembed.net", "oneupload.to",
            "oneupload.net", "smoothpre.com", "movearnpre.com", "lpayer.embed4me.com", "jsdelivr.net",
            "githubusercontent.com", "jquery.com", "cloudflare.com",
        )

        val BUILT_IN = setOf(
            // Ad exchanges and trackers
            "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com",
            "googletagmanager.com", "googletagservices.com", "adservice.google.com", "amazon-adsystem.com",
            "adnxs.com", "criteo.com", "criteo.net", "pubmatic.com", "rubiconproject.com", "openx.net",
            "taboola.com", "outbrain.com", "revcontent.com", "mgid.com", "adskeeper.com", "lijit.com",
            "scorecardresearch.com", "quantserve.com", "hotjar.com", "mc.yandex.ru", "histats.com",
            "dtscout.com", "dtscdn.com", "acint.net", "bidgear.com", "betteradsystem.com",
            // Pop-under / redirect networks common on streaming embeds
            "popads.net", "popcash.net", "propellerads.com", "propellerclick.com", "adsterra.com",
            "adsterratools.com", "exoclick.com", "exosrv.com", "exdynsrv.com", "juicyads.com",
            "trafficjunky.net", "trafficstars.com", "tsyndicate.com", "magsrv.com", "realsrv.com",
            "hilltopads.net", "hilltopads.com", "a-ads.com", "adcash.com", "admaven.com", "ad-maven.com",
            "clickadu.com", "clickadilla.com", "onclickads.net", "onclkds.com", "popmyads.com",
            "yllix.com", "richads.com", "galaksion.com", "monetag.com", "highperformanceformat.com",
            "profitabledisplaynetwork.com", "highcpmgate.com", "toprevenuegate.com", "effectiveratecpm.com",
            "wpadmngr.com", "pushame.com", "notix.io", "onesignal.com", "zeroredirect1.com",
            "adblockanalytics.com", "aclib.net", "acscdn.com", "displayvertising.com",
            // Pre-roll video ads (VAST)
            "imasdk.googleapis.com",
        )
    }
}
