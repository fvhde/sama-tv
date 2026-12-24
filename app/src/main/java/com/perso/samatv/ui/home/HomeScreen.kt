package com.perso.samatv.ui.home

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.perso.samatv.Services
import com.perso.samatv.data.AnimeSamaRepository
import com.perso.samatv.data.FavoriteEntry
import com.perso.samatv.data.HeroSlide
import com.perso.samatv.data.HomeData
import com.perso.samatv.data.WatchEntry
import com.perso.samatv.data.continueWatching
import com.perso.samatv.data.seasonLabel
import com.perso.samatv.player.PlayRequest
import com.perso.samatv.player.formatTime
import com.perso.samatv.player.toPlayRequest
import com.perso.samatv.ui.components.DownloadIcon
import com.perso.samatv.data.ReadEntry
import com.perso.samatv.ui.reader.ReadRequest
import com.perso.samatv.ui.reader.toReadRequest
import com.perso.samatv.ui.components.isNarrow
import com.perso.samatv.ui.components.ActionSheet
import com.perso.samatv.ui.components.CenterMessage
import com.perso.samatv.ui.components.ContentRow
import com.perso.samatv.ui.components.FocusColorMotion
import com.perso.samatv.ui.components.Load
import com.perso.samatv.ui.components.LoadingScreen
import com.perso.samatv.ui.components.Logo
import com.perso.samatv.ui.components.MediaCard
import com.perso.samatv.ui.components.PillButton
import com.perso.samatv.ui.components.SamaIcon
import com.perso.samatv.ui.components.SheetAction
import com.perso.samatv.ui.components.ScreenPadding
import com.perso.samatv.ui.components.cardWidth
import com.perso.samatv.ui.theme.Accent
import com.perso.samatv.update.AppRelease
import com.perso.samatv.update.AppUpdater
import com.perso.samatv.ui.theme.Background
import com.perso.samatv.ui.theme.TextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class HomeViewModel(private val repo: AnimeSamaRepository) : ViewModel() {
    private val _state = MutableStateFlow<Load<HomeData>>(Load.Loading)
    val state: StateFlow<Load<HomeData>> = _state.asStateFlow()

    /** Focus goes to the billboard once per launch; coming back from a page keeps the scroll position. */
    var initialFocusDone = false

    init {
        refresh()
    }

    fun refresh() {
        _state.value = Load.Loading
        viewModelScope.launch {
            _state.value = try {
                Load.Ready(repo.home())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Load.Failed("Impossible de joindre Anime-Sama (${Services.site.host}).\n${e.message.orEmpty()}")
            }
        }
    }
}

@Composable
fun HomeScreen(
    onOpenDetails: (slug: String, seasonPath: String?) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSync: () -> Unit,
    onOpenDownloads: () -> Unit,
    onPlay: (PlayRequest) -> Unit,
    onRead: (ReadRequest) -> Unit,
) {
    val vm: HomeViewModel = viewModel { HomeViewModel(Services.repo) }
    val state by vm.state.collectAsStateWithLifecycle()
    val history by Services.library.episodes.collectAsStateWithLifecycle()
    val reading by Services.reading.entries.collectAsStateWithLifecycle()
    val favorites by Services.library.favorites.collectAsStateWithLifecycle()
    val hidden by Services.library.resumeHidden.collectAsStateWithLifecycle()
    val resume = remember(history, reading, hidden) { resumeItems(history, reading, hidden) }

    when (val s = state) {
        Load.Loading -> LoadingScreen("Connexion à Anime-Sama…")
        // No connection: downloaded episodes still play.
        is Load.Failed -> CenterMessage(
            s.message, "Réessayer", vm::refresh,
            secondaryLabel = "Mes téléchargements".takeIf {
                !Services.isTv && (Services.downloads.items.value.isNotEmpty() || Services.scanDownloads.items.value.isNotEmpty())
            },
            onSecondary = onOpenDownloads,
        )
        is Load.Ready -> HomeContent(
            s.value, resume, favorites, onOpenDetails, onOpenSearch, onOpenSync, onOpenDownloads, onPlay, onRead,
            focusBillboard = !vm.initialFocusDone.also { vm.initialFocusDone = true },
        )
    }
}

@Composable
private fun HomeContent(
    data: HomeData,
    resume: List<ResumeItem>,
    favorites: List<FavoriteEntry>,
    onOpenDetails: (String, String?) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSync: () -> Unit,
    onOpenDownloads: () -> Unit,
    onPlay: (PlayRequest) -> Unit,
    onRead: (ReadRequest) -> Unit,
    focusBillboard: Boolean,
) {
    // 80% of a TV screen; the whole screen on a phone in landscape, which is too short for less.
    val screenHeight = LocalConfiguration.current.screenHeightDp
    val screenWidth = LocalConfiguration.current.screenWidthDp
    val compact = screenHeight < 500
    val portrait = screenHeight > screenWidth
    val heroHeight = when {
        // Upright: a tall billboard, but the first row still shows below it.
        portrait -> minOf(screenWidth * 1.05f, screenHeight * 0.62f).dp
        // Less the status bar, when it is shown.
        compact -> screenHeight.dp - WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        else -> (screenHeight * 0.8f).dp
    }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Long press on a card: its menu.
    var sheet by remember { mutableStateOf<CardMenu?>(null) }
    sheet?.let { menu -> ActionSheet(menu.title, menu.subtitle, menu.actions, onDismiss = { sheet = null }) }
    val library = Services.library
    val update by Services.updater.state.collectAsStateWithLifecycle()
    fun showUpdate() {
        val updater = Services.updater
        sheet = when (val state = update) {
            is AppUpdater.State.NeedsPermission -> CardMenu(
                "Autoriser les mises à jour",
                "Android demande une fois d'autoriser SamaTV à installer des applis.",
                listOf(
                    SheetAction("Ouvrir les réglages", Icons.Filled.Settings) { updater.openInstallPermission() },
                    SheetAction("Réessayer", Icons.Filled.Refresh) { Services.appScope.launch { updater.install(state.release) } },
                ),
            )
            is AppUpdater.State.Available -> updateMenu(state.release, updater)
            is AppUpdater.State.Failed -> updateMenu(state.release, updater, state.message)
            else -> null
        }
    }
    fun showSettings() {
        val display = Services.display
        val shown = display.statusBar.value
        sheet = CardMenu(
            "Réglages",
            null,
            listOf(
                SheetAction(if (shown) "Masquer la barre d'état" else "Afficher la barre d'état", if (shown) Icons.Filled.Close else Icons.Filled.Check) {
                    display.setStatusBar(!shown)
                },
                SheetAction("Synchronisation Wi-Fi", Icons.Filled.Refresh) { onOpenSync() },
            ),
        )
    }
    fun favoriteAction(slug: String, title: String, image: String): SheetAction {
        val isFavorite = favorites.any { it.slug == slug }
        return SheetAction(if (isFavorite) "Retirer de Ma liste" else "Ajouter à Ma liste", if (isFavorite) Icons.Filled.Check else Icons.Filled.Add) {
            library.toggleFavorite(slug, title, image)
        }
    }
    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            // Back on the billboard or the top bar: show the whole billboard again.
            Box(Modifier.onFocusChanged { if (it.hasFocus) scope.launch { listState.animateScrollToItem(0) } }) {
                if (data.hero.isNotEmpty()) {
                    Billboard(
                        slides = data.hero,
                        height = heroHeight,
                        compact = compact,
                        portrait = portrait,
                        requestFocus = focusBillboard,
                        onPlay = { slide ->
                            val last = Services.library.lastWatched(slide.slug)
                            val path = slide.seasonPath
                            when {
                                last != null -> onPlay(last.toPlayRequest())
                                path != null -> onPlay(PlayRequest(slide.slug, slide.title, slide.imageUrl, seasonLabel(path), path, 0))
                                else -> onOpenDetails(slide.slug, null)
                            }
                        },
                        onInfo = { onOpenDetails(it.slug, it.seasonPath) },
                    )
                } else {
                    Spacer(Modifier.height(90.dp))
                }
                TopBar(onOpenSearch, onOpenSync, onOpenDownloads, ::showSettings, update, ::showUpdate)
            }
        }
        if (resume.isNotEmpty()) {
            item {
                ContentRow("Reprendre la lecture", resume, cardWidth = cardWidth(3.4f)) { item, modifier ->
                    if (item is ResumeItem.Reading) {
                        val entry = item.entry
                        MediaCard(
                            title = entry.title,
                            imageUrl = entry.imageUrl,
                            subtitle = if (entry.finished) "${entry.scanName} · chapitre suivant"
                            else "${entry.scanName} · ${entry.chapterLabel} · page ${entry.page + 1} / ${entry.pageCount}",
                            progress = if (entry.finished) null else entry.progress,
                            badges = listOf("SCANS"),
                            // The show's page, on these scans: its main button carries on reading.
                            onClick = { onOpenDetails(entry.slug, entry.scanPath) },
                            onLongClick = {
                                sheet = CardMenu(
                                    entry.title,
                                    "${entry.scanName} · ${entry.chapterLabel}",
                                    listOfNotNull(
                                        SheetAction(if (entry.finished) "Chapitre suivant" else "Reprendre", Icons.Filled.PlayArrow) { onRead(entry.toReadRequest()) },
                                        if (entry.finished) null else SheetAction("Marquer comme lu", Icons.Filled.Check) { Services.reading.markRead(entry) },
                                        SheetAction("Retirer de « Reprendre la lecture »", Icons.Filled.Close) { library.hideFromResume(entry.slug) },
                                    ),
                                )
                            },
                            modifier = modifier,
                        )
                        return@ContentRow
                    }
                    val entry = (item as ResumeItem.Watching).entry
                    val remaining = (entry.durationSec - entry.positionSec).coerceAtLeast(0.0)
                    MediaCard(
                        title = entry.title,
                        imageUrl = entry.imageUrl,
                        subtitle = if (entry.finished) "${entry.seasonName} · épisode suivant"
                        else "${entry.seasonName} · ${entry.episodeLabel} · ${formatTime(remaining)} restantes",
                        progress = if (entry.finished) null else entry.progress,
                        onClick = { onOpenDetails(entry.slug, entry.seasonPath) },
                        onLongClick = {
                            sheet = CardMenu(
                                entry.title,
                                "${entry.seasonName} · ${entry.episodeLabel}",
                                listOfNotNull(
                                    SheetAction(if (entry.finished) "Épisode suivant" else "Reprendre", Icons.Filled.PlayArrow) { onPlay(entry.toPlayRequest()) },
                                    if (entry.finished) null else SheetAction("Marquer comme vu", Icons.Filled.Check) { library.markWatched(entry) },
                                    SheetAction("Retirer de « Reprendre la lecture »", Icons.Filled.Close) { library.hideFromResume(entry.slug) },
                                ),
                            )
                        },
                        modifier = modifier,
                    )
                }
            }
        }
        if (favorites.isNotEmpty()) {
            item {
                ContentRow("Ma liste", favorites) { fav, modifier ->
                    MediaCard(
                        fav.title,
                        fav.imageUrl,
                        onClick = { onOpenDetails(fav.slug, null) },
                        onLongClick = {
                            sheet = CardMenu(
                                fav.title,
                                null,
                                listOf(
                                    SheetAction("Voir la fiche", Icons.Filled.Info) { onOpenDetails(fav.slug, null) },
                                    favoriteAction(fav.slug, fav.title, fav.imageUrl),
                                ),
                            )
                        },
                        modifier = modifier,
                    )
                }
            }
        }
        items(data.sections) { section ->
            ContentRow(section.title, section.items) { card, modifier ->
                MediaCard(
                    title = card.title,
                    imageUrl = card.imageUrl,
                    subtitle = card.subtitle,
                    badges = card.langs,
                    onClick = { onOpenDetails(card.slug, card.seasonPath) },
                    onLongClick = {
                        sheet = CardMenu(
                            card.title,
                            card.subtitle,
                            listOf(
                                SheetAction("Voir la fiche", Icons.Filled.Info) { onOpenDetails(card.slug, card.seasonPath) },
                                favoriteAction(card.slug, card.title, card.imageUrl),
                            ),
                        )
                    },
                    modifier = modifier,
                )
            }
        }
    }
}

/** A card of "Reprendre la lecture": an episode in progress, or a scan chapter. */
sealed interface ResumeItem {
    val slug: String
    val updatedAt: Long

    class Watching(val entry: WatchEntry) : ResumeItem {
        override val slug get() = entry.slug
        override val updatedAt get() = entry.updatedAt
    }

    class Reading(val entry: ReadEntry) : ResumeItem {
        override val slug get() = entry.slug
        override val updatedAt get() = entry.updatedAt
    }
}

/**
 * Episodes in progress and scans being read, most recent first: per show, its latest episode and
 * its latest chapter. A show removed from the row ([hidden]) comes back once something newer happens.
 */
private fun resumeItems(history: List<WatchEntry>, reading: List<ReadEntry>, hidden: Map<String, Long>): List<ResumeItem> {
    val watching = history.continueWatching(hidden).map { ResumeItem.Watching(it) }
    val read = reading
        .sortedByDescending { it.updatedAt }
        .distinctBy { it.slug }
        .filter { it.updatedAt > (hidden[it.slug] ?: 0L) }
        .map { ResumeItem.Reading(it) }
    return (watching + read).sortedByDescending { it.updatedAt }.take(30)
}

/** What a long press on a card shows. */
private class CardMenu(val title: String, val subtitle: String?, val actions: List<SheetAction>)

private fun updateMenu(release: AppRelease, updater: AppUpdater, error: String? = null) = CardMenu(
    "SamaTV ${release.version}",
    error?.let { "Échec : $it" } ?: "Version installée : ${updater.installedVersion}",
    listOf(
        // The app's scope: the download goes on if the user leaves the home screen.
        SheetAction("Installer maintenant", Icons.Filled.Refresh) { Services.appScope.launch { updater.install(release) } },
        SheetAction("Plus tard", Icons.Filled.Close) {},
    ),
)

@Composable
private fun TopBar(
    onOpenSearch: () -> Unit,
    onOpenSync: () -> Unit,
    onOpenDownloads: () -> Unit,
    onSettings: () -> Unit,
    update: AppUpdater.State,
    onUpdate: () -> Unit,
) {
    val narrow = isNarrow()
    // On a phone or a tablet upright it would push the icons off the screen: under them.
    val updateBelow = LocalConfiguration.current.screenWidthDp < 900
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = ScreenPadding, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (narrow) 10.dp else 28.dp),
    ) {
        Logo()
        // On a phone upright there is no room for them: the search icon opens the catalogue.
        if (!narrow) {
            NavLink("Accueil", selected = true, onClick = {})
            NavLink("Catalogue", selected = false, onClick = onOpenSearch)
        }
        Spacer(Modifier.weight(1f))
        if (!updateBelow) UpdateStatus(update, onUpdate)
        NavIcon(Icons.Filled.Search, onClick = onOpenSearch)
        if (!Services.isTv) NavIcon(DownloadIcon, onClick = onOpenDownloads)
        // A TV has no status bar to set: straight to the sync.
        if (Services.isTv) NavIcon(Icons.Filled.Refresh, onClick = onOpenSync) else NavIcon(Icons.Filled.Settings, onClick = onSettings)
    }
    if (updateBelow && update != AppUpdater.State.UpToDate) {
        Box(Modifier.fillMaxWidth().padding(start = ScreenPadding, end = ScreenPadding, top = 72.dp), contentAlignment = Alignment.TopEnd) {
            UpdateStatus(update, onUpdate)
        }
    }
}

@Composable
private fun UpdateStatus(update: AppUpdater.State, onUpdate: () -> Unit) {
    when (update) {
        is AppUpdater.State.Available -> PillButton("Mise à jour ${update.release.version}", onUpdate, icon = Icons.Filled.Refresh, primary = true)
        is AppUpdater.State.Downloading -> Text("Téléchargement… ${update.percent} %", style = MaterialTheme.typography.titleSmall, color = Accent)
        is AppUpdater.State.NeedsPermission -> PillButton("Autoriser la mise à jour", onUpdate, icon = Icons.Filled.Settings, primary = true)
        is AppUpdater.State.Failed -> PillButton("Mise à jour : réessayer", onUpdate, icon = Icons.Filled.Refresh)
        AppUpdater.State.UpToDate -> Unit
    }
}

@Composable
private fun NavLink(text: String, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val background by animateColorAsState(if (focused) Color.White.copy(alpha = 0.2f) else Color.Transparent, FocusColorMotion, label = "nav")
    val textColor by animateColorAsState(if (selected || focused) Color.White else TextSecondary, FocusColorMotion, label = "navText")
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            color = textColor,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(background)
                .clickable(interactionSource = interaction, indication = null, onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )
        Box(
            Modifier
                .width(if (selected) 22.dp else 0.dp)
                .height(3.dp)
                .background(Accent, RoundedCornerShape(50))
        )
    }
}

@Composable
private fun NavIcon(icon: ImageVector, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val background by animateColorAsState(if (focused) Accent else Color.White.copy(alpha = 0.12f), FocusColorMotion, label = "navIcon")
    Box(
        Modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(background)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        SamaIcon(icon, Color.White)
    }
}

/**
 * Netflix-style billboard: full-width artwork faded into the page, title, genres, synopsis and
 * two buttons. Rotates every 8 s unless focused; swipe on a phone, ◀ ▶ from the buttons on a TV.
 */
@Composable
private fun Billboard(
    slides: List<HeroSlide>,
    height: androidx.compose.ui.unit.Dp,
    compact: Boolean,
    portrait: Boolean,
    requestFocus: Boolean,
    onPlay: (HeroSlide) -> Unit,
    onInfo: (HeroSlide) -> Unit,
) {
    val pager = rememberPagerState { slides.size }
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (requestFocus) runCatching { playFocus.requestFocus() } }
    val scope = rememberCoroutineScope()
    var focusedInside by remember { mutableStateOf(false) }
    LaunchedEffect(focusedInside) {
        while (!focusedInside) {
            delay(8_000)
            pager.animateScrollToPage((pager.currentPage + 1) % slides.size)
        }
    }
    fun go(delta: Int) {
        scope.launch { pager.animateScrollToPage((pager.currentPage + delta + slides.size) % slides.size) }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .height(height)
            .onFocusChanged { focusedInside = it.hasFocus }
    ) {
        HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
            AsyncImage(
                model = slides[page].imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (portrait) {
            // Upright, the text sits under the picture's middle: fade the whole bottom.
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(0.3f to Color.Transparent, 0.7f to Background.copy(alpha = 0.75f), 1f to Background))
            )
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.horizontalGradient(0f to Background, 0.4f to Background.copy(alpha = 0.75f), 0.75f to Color.Transparent))
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Background))
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(110.dp)
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent)))
        )

        val slide = slides[pager.currentPage]
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .padding(start = ScreenPadding, end = if (portrait) ScreenPadding else 0.dp, bottom = if (compact) 16.dp else 28.dp)
                .fillMaxWidth(if (portrait) 1f else 0.5f),
        ) {
            Crossfade(targetState = slide, animationSpec = tween(450), label = "billboard") { s ->
                Column(Modifier.animateContentSize()) {
                    Text(
                        "À L'AFFICHE",
                        style = MaterialTheme.typography.labelLarge,
                        color = Accent,
                        letterSpacing = 3.sp,
                    )
                    Text(
                        s.title,
                        style = MaterialTheme.typography.displaySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (s.genres.isNotEmpty()) {
                        Text(
                            s.genres.take(4).joinToString("  •  "),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White.copy(alpha = 0.85f),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        s.synopsis,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.8f),
                        maxLines = if (compact || portrait) 2 else 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(if (compact) 12.dp else 18.dp))
            // Kept out of the Crossfade so the focused button survives a slide change.
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PillButton(
                    "Regarder",
                    onClick = { onPlay(slide) },
                    icon = Icons.Filled.PlayArrow,
                    primary = true,
                    modifier = Modifier.focusRequester(playFocus).onPreviewKeyEvent {
                        if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionLeft) {
                            go(-1)
                            true
                        } else false
                    },
                )
                PillButton(
                    "Plus d'infos",
                    onClick = { onInfo(slide) },
                    icon = Icons.Filled.Info,
                    modifier = Modifier.onPreviewKeyEvent {
                        if (it.type == KeyEventType.KeyDown && it.key == Key.DirectionRight) {
                            go(1)
                            true
                        } else false
                    },
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                slides.indices.forEach { i ->
                    Box(
                        Modifier
                            .height(4.dp)
                            .width(if (i == pager.currentPage) 22.dp else 8.dp)
                            .background(if (i == pager.currentPage) Accent else Color.White.copy(alpha = 0.35f), RoundedCornerShape(50))
                    )
                }
            }
        }
    }
}
