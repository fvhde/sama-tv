package com.perso.samatv

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.perso.samatv.download.FinderWindow
import com.perso.samatv.player.PlayRequest
import com.perso.samatv.ui.components.SmoothPageScroll
import com.perso.samatv.ui.details.DetailsScreen
import com.perso.samatv.ui.downloads.DownloadedShowScreen
import com.perso.samatv.ui.downloads.DownloadsScreen
import com.perso.samatv.ui.goImmersive
import com.perso.samatv.ui.home.HomeScreen
import com.perso.samatv.ui.reader.ReadRequest
import com.perso.samatv.ui.reader.ReaderScreen
import com.perso.samatv.ui.search.SearchScreen
import com.perso.samatv.ui.sync.SyncScreen
import com.perso.samatv.ui.theme.Background
import com.perso.samatv.ui.theme.SamaTheme

class MainActivity : ComponentActivity() {
    /** A screen to open, asked from outside the app (the downloads notification). */
    private val openRoute = mutableStateOf<String?>(null)
    private lateinit var root: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        goImmersive(statusBar = keepStatusBar())
        if (savedInstanceState == null) handle(intent)
        val screens = ComposeView(this).apply {
            setContent {
                val statusBar by Services.display.statusBar.collectAsStateWithLifecycle()
                LaunchedEffect(statusBar) { goImmersive(statusBar = keepStatusBar()) }
                SamaTheme {
                    // With the status bar shown, every screen starts below it.
                    val below = if (keepStatusBar(statusBar)) Modifier.windowInsetsPadding(WindowInsets.statusBars) else Modifier
                    Box(Modifier.fillMaxSize().background(Background).then(below)) {
                        SmoothPageScroll { AppNavigation(openRoute) }
                    }
                }
            }
        }
        root = FrameLayout(this).apply { addView(screens, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
        setContentView(root)
        preferHighRefreshRate()
    }

    private fun keepStatusBar(setting: Boolean = Services.display.statusBar.value) = setting && !Services.isTv

    /**
     * Phones and tablets: run at the screen's highest refresh rate (90 / 120 Hz), for smoother
     * scrolling. Not on a TV, where switching the HDMI mode blanks the screen.
     */
    private fun preferHighRefreshRate() {
        if (Services.isTv) return
        @Suppress("DEPRECATION")
        val display = (if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) display else windowManager.defaultDisplay) ?: return
        val current = display.mode
        val best = display.supportedModes
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .maxByOrNull { it.refreshRate } ?: return
        if (best.modeId != current.modeId || window.attributes.preferredDisplayModeId != best.modeId) {
            window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
        }
    }

    override fun onStart() {
        super.onStart()
        // Downloads being prepared load the site's pages in a WebView: under these screens while shown.
        FinderWindow.attach(root)
        // Downloads left unfinished (app closed meanwhile) carry on; watched ones may go.
        Services.downloads.ensureService()
        Services.downloads.cleanupWatched()
    }

    override fun onStop() {
        FinderWindow.detach(root)
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        if (intent?.action == ACTION_DOWNLOADS) openRoute.value = "downloads" else openPlayerIfAsked(intent)
    }

    /** "Continue watching" on the TV home screen opens the app this way, straight into the player. */
    private fun openPlayerIfAsked(intent: Intent?) {
        if (intent?.action != ACTION_PLAY) return
        PlayRequest.from(intent)?.let { startActivity(it.intent(this)) }
    }

    companion object {
        const val ACTION_PLAY = "com.perso.samatv.action.PLAY"
        const val ACTION_DOWNLOADS = "com.perso.samatv.action.DOWNLOADS"
    }
}

private fun readerRoute(r: ReadRequest) =
    "reader/${Uri.encode(r.slug)}?path=${Uri.encode(r.scanPath)}&name=${Uri.encode(r.scanName)}" +
        "&title=${Uri.encode(r.title)}&image=${Uri.encode(r.imageUrl)}&chapter=${r.chapterIndex}&page=${r.page}"

private fun detailsRoute(slug: String, seasonPath: String?) =
    "details/${Uri.encode(slug)}" + (seasonPath?.let { "?season=${Uri.encode(it)}" } ?: "")

@Composable
private fun AppNavigation(openRoute: MutableState<String?>) {
    val nav = rememberNavController()
    val context = LocalContext.current
    val play: (PlayRequest) -> Unit = { context.startActivity(it.intent(context)) }
    val read: (ReadRequest) -> Unit = { nav.navigate(readerRoute(it)) }
    LaunchedEffect(openRoute.value) {
        val route = openRoute.value ?: return@LaunchedEffect
        openRoute.value = null
        if (nav.currentDestination?.route != route) nav.navigate(route)
    }

    NavHost(
        navController = nav,
        startDestination = "home",
        // Pages fade into each other; a new page also grows in slightly.
        // "Fade through": the old page fades out quickly, then the new one fades in, so two full
        // pages (and their pictures) are never blended together: smoother, and lighter on a TV.
        enterTransition = { fadeIn(tween(220, delayMillis = 90)) + scaleIn(tween(220, delayMillis = 90), initialScale = 0.98f) },
        exitTransition = { fadeOut(tween(90)) },
        popEnterTransition = { fadeIn(tween(220, delayMillis = 90)) },
        popExitTransition = { fadeOut(tween(90)) },
    ) {
        composable("home") {
            HomeScreen(
                onOpenDetails = { slug, season -> nav.navigate(detailsRoute(slug, season)) },
                onOpenSearch = { nav.navigate("search") },
                onOpenSync = { nav.navigate("sync") },
                onOpenDownloads = { nav.navigate("downloads") },
                onPlay = play,
                onRead = read,
            )
        }
        composable("sync") { SyncScreen() }
        composable("downloads") { DownloadsScreen(onOpenShow = { nav.navigate("downloads/${Uri.encode(it)}") }) }
        composable("downloads/{slug}", arguments = listOf(navArgument("slug") { type = NavType.StringType })) { entry ->
            DownloadedShowScreen(
                slug = entry.arguments?.getString("slug").orEmpty(),
                onPlay = play,
                onRead = read,
                onEmpty = { nav.popBackStack() },
            )
        }
        composable(
            route = "reader/{slug}?path={path}&name={name}&title={title}&image={image}&chapter={chapter}&page={page}",
            arguments = listOf(
                navArgument("slug") { type = NavType.StringType },
                navArgument("path") { type = NavType.StringType; defaultValue = "" },
                navArgument("name") { type = NavType.StringType; defaultValue = "" },
                navArgument("title") { type = NavType.StringType; defaultValue = "" },
                navArgument("image") { type = NavType.StringType; defaultValue = "" },
                navArgument("chapter") { type = NavType.IntType; defaultValue = 0 },
                navArgument("page") { type = NavType.IntType; defaultValue = 0 },
            ),
        ) { entry ->
            val args = entry.arguments
            ReaderScreen(
                request = ReadRequest(
                    slug = args?.getString("slug").orEmpty(),
                    title = args?.getString("title").orEmpty(),
                    imageUrl = args?.getString("image").orEmpty(),
                    scanName = args?.getString("name").orEmpty(),
                    scanPath = args?.getString("path").orEmpty(),
                    chapterIndex = args?.getInt("chapter") ?: 0,
                    page = args?.getInt("page") ?: 0,
                ),
                onBack = { nav.popBackStack() },
            )
        }
        composable("search") {
            SearchScreen(onOpenDetails = { nav.navigate(detailsRoute(it, null)) })
        }
        composable(
            route = "details/{slug}?season={season}",
            arguments = listOf(
                navArgument("slug") { type = NavType.StringType },
                navArgument("season") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { entry ->
            DetailsScreen(
                slug = entry.arguments?.getString("slug").orEmpty(),
                initialSeason = entry.arguments?.getString("season"),
                onPlay = play,
                onRead = read,
                onOpenDownloads = { nav.navigate("downloads/${Uri.encode(it)}") },
            )
        }
    }
}
