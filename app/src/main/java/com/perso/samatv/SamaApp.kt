package com.perso.samatv

import android.app.Application
import android.content.pm.ApplicationInfo
import android.webkit.WebView
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.perso.samatv.adblock.AdBlocker
import com.perso.samatv.data.AnimeSamaRepository
import com.perso.samatv.data.Http
import com.perso.samatv.data.LibraryStore
import com.perso.samatv.data.SiteConfig
import com.perso.samatv.data.EpisodeArtRepository
import com.perso.samatv.data.MalIdResolver
import com.perso.samatv.data.SkipTimesRepository
import com.perso.samatv.data.sync.SyncManager
import com.perso.samatv.tv.WatchNextPublisher
import com.perso.samatv.update.AppUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class SamaApp : Application(), ImageLoaderFactory {

    private val appScope get() = Services.appScope

    override fun onCreate() {
        super.onCreate()
        Services.init(this)
        // Debug builds: inspect the playback WebView from chrome://inspect on the computer.
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) WebView.setWebContentsDebuggingEnabled(true)
        appScope.launch { Services.adBlocker.load(Http.client) }
        appScope.launch { Services.site.ensureResolved() }
        Services.sync.start()
        WatchNextPublisher(this, Services.library).start(appScope)
        appScope.launch { Services.updater.check() }
    }

    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .okHttpClient(Http.client)
            .crossfade(true)
            .build()
}

/** Tiny service locator: the app is small enough that a DI framework would be overkill. */
object Services {
    /** Work that outlives a screen (updates download, background sync…). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var site: SiteConfig
        private set
    lateinit var repo: AnimeSamaRepository
        private set
    lateinit var library: LibraryStore
        private set
    lateinit var adBlocker: AdBlocker
        private set
    lateinit var sync: SyncManager
        private set
    lateinit var skipTimes: SkipTimesRepository
        private set
    lateinit var episodeArt: EpisodeArtRepository
        private set
    lateinit var updater: AppUpdater
        private set

    fun init(app: Application) {
        site = SiteConfig(app, Http.client)
        repo = AnimeSamaRepository(Http.client, site)
        library = LibraryStore(app)
        adBlocker = AdBlocker(app)
        sync = SyncManager(app, library)
        val malIds = MalIdResolver(app, Http.client)
        skipTimes = SkipTimesRepository(Http.client, malIds)
        episodeArt = EpisodeArtRepository(Http.client, malIds)
        updater = AppUpdater(app, Http.client)
    }
}
