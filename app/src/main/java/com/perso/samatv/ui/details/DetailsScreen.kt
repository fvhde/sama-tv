package com.perso.samatv.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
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
import com.perso.samatv.data.AnimeDetails
import com.perso.samatv.data.AnimeSamaRepository
import com.perso.samatv.data.EpisodeArt
import com.perso.samatv.data.EpisodeArtRepository
import com.perso.samatv.data.LANG_VF
import com.perso.samatv.data.LANG_VOSTFR
import com.perso.samatv.data.LibraryStore
import com.perso.samatv.data.Season
import com.perso.samatv.data.SeasonEpisodes
import com.perso.samatv.data.WatchEntry
import com.perso.samatv.data.episodeNumber
import com.perso.samatv.player.PlayRequest
import com.perso.samatv.player.formatTime
import com.perso.samatv.player.toPlayRequest
import com.perso.samatv.ui.components.CenterMessage
import com.perso.samatv.ui.components.ActionSheet
import com.perso.samatv.ui.components.EpisodeCard
import com.perso.samatv.ui.components.Load
import com.perso.samatv.ui.components.LoadingScreen
import com.perso.samatv.ui.components.PillButton
import com.perso.samatv.ui.components.ScreenPadding
import com.perso.samatv.ui.components.cardWidth
import com.perso.samatv.ui.components.isCompactHeight
import com.perso.samatv.ui.components.SelectPill
import com.perso.samatv.ui.components.SheetAction
import com.perso.samatv.ui.components.SmoothRowScroll
import com.perso.samatv.ui.components.Spinner
import com.perso.samatv.ui.theme.Accent
import com.perso.samatv.ui.theme.Background
import com.perso.samatv.ui.theme.TextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class DetailsViewModel(
    private val slug: String,
    private val initialSeason: String?,
    private val repo: AnimeSamaRepository,
    private val library: LibraryStore,
    private val artRepo: EpisodeArtRepository,
) : ViewModel() {

    data class UiState(
        val details: Load<AnimeDetails> = Load.Loading,
        val seasonIndex: Int = 0,
        val lang: String = LANG_VOSTFR,
        val episodes: Load<SeasonEpisodes?> = Load.Loading,
        /** Pictures and titles of the season's episodes, by episode number. */
        val art: Map<Int, EpisodeArt> = emptyMap(),
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val cache = mutableMapOf<String, SeasonEpisodes?>()
    private val artCache = mutableMapOf<String, Map<Int, EpisodeArt>>()
    private var episodesJob: Job? = null
    private var artJob: Job? = null

    init {
        loadDetails()
    }

    fun loadDetails() {
        _state.update { it.copy(details = Load.Loading) }
        viewModelScope.launch {
            try {
                val details = repo.details(slug)
                // Open on the season the user came from, else the one they last watched.
                val preferred = initialSeason ?: library.lastWatched(slug)?.seasonPath
                val index = preferred
                    ?.let { path -> details.seasons.indexOfFirst { it.base == Season("", path).base } }
                    ?.takeIf { it >= 0 } ?: 0
                val lang = preferred?.let { Season("", it).lang } ?: details.seasons.getOrNull(index)?.lang ?: LANG_VOSTFR
                _state.update { it.copy(details = Load.Ready(details), seasonIndex = index, lang = lang) }
                loadEpisodes()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(details = Load.Failed(e.message ?: "Erreur réseau")) }
            }
        }
    }

    fun selectSeason(index: Int) {
        if (index == _state.value.seasonIndex) return
        _state.update { it.copy(seasonIndex = index) }
        loadEpisodes()
    }

    fun selectLang(lang: String) {
        if (lang == _state.value.lang) return
        _state.update { it.copy(lang = lang) }
        loadEpisodes()
    }

    private fun loadEpisodes() {
        episodesJob?.cancel()
        val path = seasonPath(_state.value)
        if (path == null) {
            _state.update { it.copy(episodes = Load.Ready(null)) }
            return
        }
        if (cache.containsKey(path)) {
            _state.update { it.copy(episodes = Load.Ready(cache[path])) }
            loadArt(path, cache[path])
            return
        }
        _state.update { it.copy(episodes = Load.Loading) }
        episodesJob = viewModelScope.launch {
            try {
                val episodes = repo.episodes(slug, path)
                cache[path] = episodes
                _state.update { it.copy(episodes = Load.Ready(episodes)) }
                loadArt(path, episodes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(episodes = Load.Failed(e.message ?: "Erreur réseau")) }
            }
        }
    }

    /** Episode pictures arrive after the list: the cards update when they do. */
    private fun loadArt(path: String, episodes: SeasonEpisodes?) {
        artJob?.cancel()
        val details = (_state.value.details as? Load.Ready)?.value
        val known = artCache[path]
        _state.update { it.copy(art = known.orEmpty()) }
        if (episodes == null || details == null || known != null) return
        artJob = viewModelScope.launch {
            val art = runCatching { artRepo.find(details.title, slug, path, episodes.labels) }.getOrDefault(emptyMap())
            artCache[path] = art
            if (seasonPath(_state.value) == path) _state.update { it.copy(art = art) }
        }
    }

    companion object {
        fun season(state: UiState): Season? =
            (state.details as? Load.Ready)?.value?.seasons?.getOrNull(state.seasonIndex)

        fun seasonPath(state: UiState): String? = season(state)?.let { "${it.base}/${state.lang}" }
    }
}

@Composable
fun DetailsScreen(slug: String, initialSeason: String?, onPlay: (PlayRequest) -> Unit) {
    val vm: DetailsViewModel = viewModel(key = "details:$slug") {
        DetailsViewModel(slug, initialSeason, Services.repo, Services.library, Services.episodeArt)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val history by Services.library.episodes.collectAsStateWithLifecycle()
    val favorites by Services.library.favorites.collectAsStateWithLifecycle()

    when (val details = state.details) {
        Load.Loading -> LoadingScreen()
        is Load.Failed -> CenterMessage(details.message, "Réessayer", vm::loadDetails)
        is Load.Ready -> DetailsContent(
            details = details.value,
            state = state,
            history = history,
            isFavorite = favorites.any { it.slug == slug },
            vm = vm,
            onPlay = onPlay,
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun DetailsContent(
    details: AnimeDetails,
    state: DetailsViewModel.UiState,
    history: List<WatchEntry>,
    isFavorite: Boolean,
    vm: DetailsViewModel,
    onPlay: (PlayRequest) -> Unit,
) {
    val season = DetailsViewModel.season(state)
    val seasonPath = DetailsViewModel.seasonPath(state)
    val seasonName = season?.let { if (state.lang == LANG_VF) "${it.name} (VF)" else it.name }.orEmpty()
    val image = details.thumbUrl.ifEmpty { details.backdropUrl }
    val last = remember(history) { history.filter { it.slug == details.slug && it.watched }.maxByOrNull { it.updatedAt } }
    val progressByEpisode = remember(history, seasonPath) {
        history.filter { it.slug == details.slug && it.seasonPath == seasonPath && it.watched }.associateBy { it.episodeIndex }
    }

    fun play(index: Int, startSec: Double) {
        if (seasonPath == null) return
        onPlay(PlayRequest(details.slug, details.title, image, seasonName, seasonPath, index, startSec))
    }

    val compact = isCompactHeight()
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { playFocus.requestFocus() } }

    Box(Modifier.fillMaxSize()) {
        AsyncImage(
            model = details.backdropUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth(0.72f)
                .fillMaxSize()
                .align(Alignment.TopEnd),
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.horizontalGradient(0.2f to Background, 0.5f to Background.copy(alpha = 0.82f), 1f to Background.copy(alpha = 0.1f)))
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(0.45f to Color.Transparent, 0.85f to Background))
        )
        LazyColumn(
            contentPadding = PaddingValues(top = 36.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Column(
                    Modifier
                        .padding(horizontal = ScreenPadding)
                        .fillMaxWidth(0.6f)
                ) {
                    Text("SÉRIE", style = MaterialTheme.typography.labelLarge, color = Accent, letterSpacing = 3.sp)
                    Text(
                        details.title,
                        style = if (compact) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.displaySmall,
                        maxLines = if (compact) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (details.meta.isNotBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(details.meta, style = MaterialTheme.typography.labelLarge, color = TextSecondary)
                    }
                    if (details.genres.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            details.genres.take(5).forEach { GenreTag(it) }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        details.synopsis,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.85f),
                        maxLines = if (compact) 3 else 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(if (compact) 14.dp else 20.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        PillButton(
                            text = if (last != null) {
                                if (last.finished) "Épisode suivant" else "Reprendre · ${last.episodeLabel}"
                            } else "Regarder",
                            onClick = { if (last != null) onPlay(last.toPlayRequest()) else play(0, 0.0) },
                            icon = Icons.Filled.PlayArrow,
                            primary = true,
                            modifier = Modifier.focusRequester(playFocus),
                        )
                        PillButton(
                            text = "Ma liste",
                            onClick = { Services.library.toggleFavorite(details.slug, details.title, image) },
                            icon = if (isFavorite) Icons.Filled.Check else Icons.Filled.Add,
                        )
                    }
                }
            }

            if (details.seasons.isEmpty()) {
                item {
                    Text(
                        "Aucune saison disponible.",
                        color = TextSecondary,
                        modifier = Modifier.padding(horizontal = ScreenPadding),
                    )
                }
            } else {
                item {
                    // Language switch, then the seasons, on one row.
                    SmoothRowScroll { LazyRow(
                        contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.focusRestorer(),
                    ) {
                        items(listOf(LANG_VOSTFR to "VOSTFR", LANG_VF to "VF")) { (lang, label) ->
                            SelectPill(label, selected = state.lang == lang, onClick = { vm.selectLang(lang) })
                        }
                        item {
                            Box(Modifier.padding(horizontal = 6.dp).width(1.dp).height(26.dp).background(Color.White.copy(alpha = 0.3f)))
                        }
                        itemsIndexed(details.seasons) { i, s ->
                            SelectPill(s.name, selected = i == state.seasonIndex, onClick = { vm.selectSeason(i) })
                        }
                    } }
                }
                item {
                    val count = (state.episodes as? Load.Ready)?.value?.labels?.size
                    Text(
                        listOfNotNull(seasonName.ifEmpty { null }, count?.let { "$it épisodes" }).joinToString(" · "),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(horizontal = ScreenPadding),
                    )
                }
                item {
                    // Re-create the row per season so it starts at the right position.
                    key(seasonPath) {
                        EpisodesRow(
                            episodes = state.episodes,
                            lang = state.lang,
                            imageUrl = details.backdropUrl,
                            art = state.art,
                            progressByEpisode = progressByEpisode,
                            startIndex = last?.takeIf { it.seasonPath == seasonPath }?.episodeIndex ?: 0,
                            onPlay = ::play,
                            // What "Marquer comme vu / non vu" records for episode [index].
                            entryFor = { index, label ->
                                progressByEpisode[index] ?: WatchEntry(
                                    details.slug, details.title, image, seasonName, seasonPath.orEmpty(),
                                    index, label, positionSec = 0.0, durationSec = 0.0, updatedAt = 0L,
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GenreTag(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = Color.White.copy(alpha = 0.9f),
        modifier = Modifier
            .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun EpisodesRow(
    episodes: Load<SeasonEpisodes?>,
    lang: String,
    imageUrl: String,
    art: Map<Int, EpisodeArt>,
    progressByEpisode: Map<Int, WatchEntry>,
    startIndex: Int,
    onPlay: (index: Int, startSec: Double) -> Unit,
    entryFor: (index: Int, label: String) -> WatchEntry,
) {
    val padding = Modifier.padding(horizontal = ScreenPadding)
    var sheetFor by remember { mutableStateOf<Int?>(null) }
    when (episodes) {
        Load.Loading -> Spinner(padding)
        is Load.Failed -> Text(episodes.message, modifier = padding, color = Accent)
        is Load.Ready -> {
            val eps = episodes.value
            if (eps == null) {
                Text(
                    if (lang == LANG_VF) "Pas de VF pour cette saison." else "Épisodes indisponibles.",
                    modifier = padding,
                    color = TextSecondary,
                )
                return
            }
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = startIndex.coerceAtMost(eps.labels.lastIndex).coerceAtLeast(0))
            val scope = rememberCoroutineScope()
            val cardFocus = remember(eps) { mutableMapOf<Int, FocusRequester>() }
            fun focusOf(index: Int) = cardFocus.getOrPut(index) { FocusRequester() }

            sheetFor?.let { index ->
                val label = eps.labels[index]
                val entry = entryFor(index, label)
                val inProgress = entry.watched && !entry.finished
                ActionSheet(
                    title = episodeArt(art, label)?.title ?: label,
                    subtitle = label,
                    actions = listOfNotNull(
                        SheetAction(if (inProgress) "Reprendre" else "Lire", Icons.Filled.PlayArrow) {
                            onPlay(index, if (inProgress) entry.positionSec else 0.0)
                        },
                        if (inProgress) SheetAction("Lire depuis le début", Icons.Filled.Refresh) { onPlay(index, 0.0) } else null,
                        if (entry.finished) SheetAction("Marquer comme non vu", Icons.Filled.Close) { Services.library.markUnwatched(entry) }
                        else SheetAction("Marquer comme vu", Icons.Filled.Check) { Services.library.markWatched(entry) },
                    ),
                    onDismiss = { sheetFor = null },
                )
            }

            // Long seasons: jump straight to a range of episodes.
            if (eps.labels.size > RANGE_THRESHOLD) {
                val ranges = remember(eps.labels) { eps.labels.indices.chunked(RANGE_SIZE) }
                val current by remember { derivedStateOf { (listState.firstVisibleItemIndex + 1) / RANGE_SIZE } }
                SmoothRowScroll {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.focusRestorer(),
                    ) {
                        itemsIndexed(ranges) { r, indices ->
                            val first = episodeNumber(eps.labels[indices.first()]) ?: (indices.first() + 1)
                            val last = episodeNumber(eps.labels[indices.last()]) ?: (indices.last() + 1)
                            SelectPill(
                                "$first–$last",
                                selected = r == current,
                                // Jump there and move the focus onto the range's first episode.
                                onClick = {
                                    scope.launch {
                                        listState.animateScrollToItem(indices.first())
                                        delay(50)
                                        runCatching { focusOf(indices.first()).requestFocus() }
                                    }
                                },
                            )
                        }
                    }
                }
            }

            // No focusRestorer here: it would pull the focus back from a range jump. The row already
            // opens on the last watched episode, and ▼ lands on the nearest visible one.
            SmoothRowScroll { LazyRow(
                state = listState,
                contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                itemsIndexed(eps.labels) { i, label ->
                    val progress = progressByEpisode[i]
                    val remaining = progress?.let { (it.durationSec - it.positionSec).coerceAtLeast(0.0) }
                    val episodeArt = episodeArt(art, label)
                    EpisodeCard(
                        number = label.removePrefix("Episode ").takeIf { it.length <= 5 } ?: "${i + 1}",
                        label = episodeArt?.title ?: label,
                        imageUrl = episodeArt?.imageUrl ?: imageUrl,
                        dimmed = episodeArt?.imageUrl == null,
                        status = when {
                            progress == null -> null
                            progress.finished -> "Vu"
                            else -> "${formatTime(remaining ?: 0.0)} restantes"
                        },
                        progress = progress?.progress,
                        watched = progress?.finished == true,
                        onClick = { onPlay(i, if (progress != null && !progress.finished) progress.positionSec else 0.0) },
                        onLongClick = { sheetFor = i },
                        modifier = Modifier.width(cardWidth(4.6f)).focusRequester(focusOf(i)),
                    )
                }
            } }
        }
    }
}

private fun episodeArt(art: Map<Int, EpisodeArt>, label: String): EpisodeArt? = episodeNumber(label)?.let(art::get)

/** Seasons longer than this get episode range buttons, [RANGE_SIZE] episodes each. */
private const val RANGE_THRESHOLD = 30
private const val RANGE_SIZE = 25
