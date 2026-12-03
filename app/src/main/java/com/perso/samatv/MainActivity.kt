package com.perso.samatv

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.perso.samatv.player.PlayRequest
import com.perso.samatv.ui.components.SmoothPageScroll
import com.perso.samatv.ui.details.DetailsScreen
import com.perso.samatv.ui.goImmersive
import com.perso.samatv.ui.home.HomeScreen
import com.perso.samatv.ui.search.SearchScreen
import com.perso.samatv.ui.sync.SyncScreen
import com.perso.samatv.ui.theme.Background
import com.perso.samatv.ui.theme.SamaTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        goImmersive()
        if (savedInstanceState == null) openPlayerIfAsked(intent)
        setContent {
            SamaTheme {
                Box(Modifier.fillMaxSize().background(Background)) {
                    SmoothPageScroll { AppNavigation() }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openPlayerIfAsked(intent)
    }

    /** "Continue watching" on the TV home screen opens the app this way, straight into the player. */
    private fun openPlayerIfAsked(intent: Intent?) {
        if (intent?.action != ACTION_PLAY) return
        PlayRequest.from(intent)?.let { startActivity(it.intent(this)) }
    }

    companion object {
        const val ACTION_PLAY = "com.perso.samatv.action.PLAY"
    }
}

private fun detailsRoute(slug: String, seasonPath: String?) =
    "details/${Uri.encode(slug)}" + (seasonPath?.let { "?season=${Uri.encode(it)}" } ?: "")

@Composable
private fun AppNavigation() {
    val nav = rememberNavController()
    val context = LocalContext.current
    val play: (PlayRequest) -> Unit = { context.startActivity(it.intent(context)) }

    NavHost(
        navController = nav,
        startDestination = "home",
        // Pages fade into each other; a new page also grows in slightly.
        enterTransition = { fadeIn(tween(280)) + scaleIn(tween(280), initialScale = 0.97f) },
        exitTransition = { fadeOut(tween(200)) },
        popEnterTransition = { fadeIn(tween(280)) },
        popExitTransition = { fadeOut(tween(200)) + scaleOut(tween(200), targetScale = 0.97f) },
    ) {
        composable("home") {
            HomeScreen(
                onOpenDetails = { slug, season -> nav.navigate(detailsRoute(slug, season)) },
                onOpenSearch = { nav.navigate("search") },
                onOpenSync = { nav.navigate("sync") },
                onPlay = play,
            )
        }
        composable("sync") { SyncScreen() }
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
            )
        }
    }
}
