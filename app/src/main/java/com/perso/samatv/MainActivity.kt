package com.perso.samatv

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
        setContent {
            SamaTheme {
                Box(Modifier.fillMaxSize().background(Background)) {
                    AppNavigation()
                }
            }
        }
    }
}

private fun detailsRoute(slug: String, seasonPath: String?) =
    "details/${Uri.encode(slug)}" + (seasonPath?.let { "?season=${Uri.encode(it)}" } ?: "")

@Composable
private fun AppNavigation() {
    val nav = rememberNavController()
    val context = LocalContext.current
    val play: (PlayRequest) -> Unit = { context.startActivity(it.intent(context)) }

    NavHost(navController = nav, startDestination = "home") {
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
