package com.perso.samatv.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.perso.samatv.data.AnimeDetails
import com.perso.samatv.data.AnimeSamaRepository
import com.perso.samatv.data.EpisodeArt
import com.perso.samatv.data.EpisodeArtRepository
import com.perso.samatv.data.LANG_VF
import com.perso.samatv.data.LANG_VOSTFR
import com.perso.samatv.data.LibraryStore
import com.perso.samatv.data.ReadEntry
import com.perso.samatv.data.ScanChapters
import com.perso.samatv.data.Season
import com.perso.samatv.data.SeasonEpisodes
import com.perso.samatv.data.WatchEntry
import com.perso.samatv.data.episodeNumber
import com.perso.samatv.download.DownloadInfo
import com.perso.samatv.download.DownloadItem
import com.perso.samatv.download.DownloadState
import com.perso.samatv.download.ScanChapterDownload
import com.perso.samatv.player.PlayRequest
import com.perso.samatv.player.formatTime
import com.perso.samatv.player.toPlayRequest
import com.perso.samatv.ui.components.CenterMessage
import com.perso.samatv.ui.components.DownloadIcon
import com.perso.samatv.ui.components.ActionSheet
import com.perso.samatv.ui.components.EpisodeCard
import com.perso.samatv.ui.components.EpisodeListItem
import com.perso.samatv.ui.components.Load
import com.perso.samatv.ui.components.LoadingScreen
import com.perso.samatv.ui.components.PillButton
import com.perso.samatv.ui.components.ScreenPadding
import com.perso.samatv.ui.components.cardWidth
import com.perso.samatv.ui.components.isCompactHeight
import com.perso.samatv.ui.components.isPortrait
import com.perso.samatv.ui.components.SelectPill
import com.perso.samatv.ui.components.SheetAction
import com.perso.samatv.ui.components.SmoothRowScroll
import com.perso.samatv.ui.components.Spinner
import com.perso.samatv.ui.downloads.badgeText
import com.perso.samatv.ui.downloads.rememberDownloadRequester
import com.perso.samatv.ui.downloads.rememberScanDownloadRequester
import com.perso.samatv.ui.reader.ReadRequest
import com.perso.samatv.ui.reader.toReadRequest
import com.perso.samatv.ui.theme.Accent
import com.perso.samatv.ui.theme.Background
import com.perso.samatv.ui.theme.TextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
        /** A scan panel is selected instead of an anime season ("scan/vf"). */
        val scanPath: String? = null,
        val chapters: Load<ScanChapters?> = Load.Loading,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val cache = mutableMapOf<String, SeasonEpisodes?>()
    private val artCache = mutableMapOf<String, Map<Int, EpisodeArt>>()
    private var episodesJob: Job? = null
    private var artJob: Job? = null
    private val chapterCache = mutableMapOf<String, ScanChapters?>()
    private var chaptersJob: Job? = null

    init {
        loadDetails()
    }

    fun loadDetails() {
        _state.update { it.copy(details = Load.Loading) }
        viewModelScope.launch {
            try {
                val details = repo.details(slug)
                // Open on the season (or scans) the user came from, else what they last watched or read.
                val lastWatched = library.lastWatched(slug)
                val lastRead = Services.reading.entries.value.filter { it.slug == slug }.maxByOrNull { it.updatedAt }
                    ?.takeIf { it.updatedAt > (lastWatched?.updatedAt ?: 0L) }
                val openOn = initialSeason ?: lastRead?.scanPath
                val fromScans = openOn?.trim('/')?.takeIf { path -> details.scans.any { it.path == path } }
                val preferred = initialSeason?.takeIf { fromScans == null } ?: lastWatched?.seasonPath
                val index = preferred
                    ?.let { path -> details.seasons.indexOfFirst { it.base == Season("", path).base } }
                    ?.takeIf { it >= 0 } ?: 0
                val lang = preferred?.let { Season("", it).lang } ?: details.seasons.getOrNull(index)?.lang ?: LANG_VOSTFR
                // Scans: when coming from a scan card, when read last, or for a work that has nothing else.
                val scan = fromScans ?: details.scans.firstOrNull()?.path?.takeIf { details.seasons.isEmpty() }
                _state.update { it.copy(details = Load.Ready(details), seasonIndex = index, lang = lang, scanPath = scan) }
                if (scan != null) loadChapters() else loadEpisodes()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(details = Load.Failed(e.message ?: "Erreur réseau")) }
            }
        }
    }

    fun selectSeason(index: Int) {
        if (index == _state.value.seasonIndex && _state.value.scanPath == null) return
        _state.update { it.copy(seasonIndex = index, scanPath = null) }
        loadEpisodes()
    }

    fun selectScan(path: String) {
        if (path == _state.value.scanPath) return
        _state.update { it.copy(scanPath = path) }
        loadChapters()
    }

    private fun loadChapters() {
        chaptersJob?.cancel()
        val path = _state.value.scanPath ?: return
        if (chapterCache.containsKey(path)) {
            _state.update { it.copy(chapters = Load.Ready(chapterCache[path])) }
            return
        }
        _state.update { it.copy(chapters = Load.Loading) }
        chaptersJob = viewModelScope.launch {
            val offline = Services.scanDownloads.offlineChapters(slug, path)
            try {
                val chapters = repo.scanChapters(slug, path) ?: offline
                chapterCache[path] = chapters
                _state.update { it.copy(chapters = Load.Ready(chapters)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(chapters = if (offline != null) Load.Ready(offline) else Load.Failed(e.message ?: "Erreur réseau")) }
            }
        }
    }

    fun selectLang(lang: String) {
        if (lang == _state.value.lang && _state.value.scanPath == null) return
        _state.update { it.copy(lang = lang, scanPath = null) }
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
fun DetailsScreen(
    slug: String,
    initialSeason: String?,
    onPlay: (PlayRequest) -> Unit,
    onRead: (ReadRequest) -> Unit,
    onOpenDownloads: (slug: String) -> Unit,
) {
    val vm: DetailsViewModel = viewModel(key = "details:$slug") {
        DetailsViewModel(slug, initialSeason, Services.repo, Services.library, Services.episodeArt)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val history by Services.library.episodes.collectAsStateWithLifecycle()
    val favorites by Services.library.favorites.collectAsStateWithLifecycle()
    // Only this show's downloads: the others' progress (every second) must not redraw the page.
    val downloads by remember(slug) {
        Services.downloads.items.map { list -> list.filter { it.info.slug == slug } }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(emptyList())
    val scanDownloads by remember(slug) {
        Services.scanDownloads.items.map { list -> list.filter { it.slug == slug } }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(emptyList())
    val reading by remember(slug) {
        Services.reading.entries.map { list -> list.filter { it.slug == slug } }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(emptyList())

    when (val details = state.details) {
        Load.Loading -> LoadingScreen()
        is Load.Failed -> CenterMessage(details.message, "Réessayer", vm::loadDetails)
        is Load.Ready -> DetailsContent(
            details = details.value,
            state = state,
            history = history,
            isFavorite = favorites.any { it.slug == slug },
            downloads = downloads,
            scanDownloads = scanDownloads,
            reading = reading,
            vm = vm,
            onPlay = onPlay,
            onRead = onRead,
            onOpenDownloads = onOpenDownloads,
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
private fun DetailsContent(
    details: AnimeDetails,
    state: DetailsViewModel.UiState,
    history: List<WatchEntry>,
    isFavorite: Boolean,
    downloads: List<DownloadItem>,
    scanDownloads: List<ScanChapterDownload>,
    reading: List<ReadEntry>,
    vm: DetailsViewModel,
    onPlay: (PlayRequest) -> Unit,
    onRead: (ReadRequest) -> Unit,
    onOpenDownloads: (slug: String) -> Unit,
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

    val episodes = (state.episodes as? Load.Ready)?.value
    val downloadByEpisode = remember(downloads, seasonPath) {
        downloads.filter { it.info.slug == details.slug && it.info.seasonPath == seasonPath }.associateBy { it.info.episodeIndex }
    }
    val requestDownloads = rememberDownloadRequester()
    fun download(indices: List<Int>) {
        val eps = episodes ?: return
        val path = seasonPath ?: return
        requestDownloads(
            indices.filter { it in eps.labels.indices }.map { i ->
                DownloadInfo(details.slug, details.title, image, seasonName, path, i, eps.labels[i], labels = eps.labels, players = eps.players)
            }
        )
    }
    var downloadSheet by remember { mutableStateOf(false) }
    var episodePicker by remember { mutableStateOf(false) }
    // Next episode to watch in this season, as for the "Reprendre" button.
    val nextEpisode = last?.takeIf { it.seasonPath == seasonPath }?.let { if (it.finished) it.episodeIndex + 1 else it.episodeIndex } ?: 0
    if (episodePicker && episodes != null) {
        DownloadPicker(
            title = "Choisir les épisodes",
            subtitle = seasonName,
            items = episodes.labels.mapIndexed { i, label ->
                val name = episodeArt(state.art, label)?.title
                val item = downloadByEpisode[i]
                PickerItem(
                    title = name ?: label,
                    subtitle = listOfNotNull(label.takeIf { name != null }, "Vu".takeIf { progressByEpisode[i]?.finished == true })
                        .joinToString(" · ").ifEmpty { null },
                    number = episodeNumber(label)?.toString() ?: "${i + 1}",
                    download = item?.let(::badgeText),
                    selectable = item == null || item.state == DownloadState.FAILED,
                )
            },
            startIndex = nextEpisode,
            onConfirm = ::download,
            onDismiss = { episodePicker = false },
        )
    }
    if (downloadSheet && episodes != null) {
        val count = episodes.labels.size
        val next = nextEpisode
        fun range(n: Int): List<Int> = (next until minOf(count, next + n)).toList()
        fun number(i: Int) = episodeNumber(episodes.labels[i])?.toString() ?: "${i + 1}"
        fun rangeLabel(r: List<Int>) = "Les ${r.size} prochains · ép. ${number(r.first())} à ${number(r.last())}"
        ActionSheet(
            title = "Télécharger",
            subtitle = "$seasonName · pour regarder sans connexion",
            actions = listOfNotNull(
                SheetAction("Choisir les épisodes…", Icons.Filled.Check) { episodePicker = true },
                range(5).takeIf { it.size > 1 }?.let { r -> SheetAction(rangeLabel(r), DownloadIcon) { download(r) } },
                range(10).takeIf { it.size > 5 }?.let { r -> SheetAction(rangeLabel(r), DownloadIcon) { download(r) } },
                if (count <= MAX_SEASON_DOWNLOAD) SheetAction("Toute la saison · $count épisodes", DownloadIcon) { download((0 until count).toList()) } else null,
                (downloads.count { it.info.slug == details.slug } + scanDownloads.count { it.slug == details.slug }).takeIf { it > 0 }?.let { n ->
                    SheetAction("Voir mes téléchargements ($n)", Icons.Filled.PlayArrow) { onOpenDownloads(details.slug) }
                },
            ),
            onDismiss = { downloadSheet = false },
        )
    }

    // Scans: the selected panel, its chapters, where reading stopped.
    val scanPath = state.scanPath
    val scan = details.scans.find { it.path == scanPath }
    val chapters = (state.chapters as? Load.Ready)?.value
    val readByChapter = remember(reading, scanPath) {
        reading.filter { it.slug == details.slug && it.scanPath == scanPath }.associateBy { it.chapterIndex }
    }
    val lastRead = remember(readByChapter) { readByChapter.values.maxByOrNull { it.updatedAt } }
    val downloadByChapter = remember(scanDownloads, scanPath) {
        scanDownloads.filter { it.slug == details.slug && it.scanPath == scanPath }.associateBy { it.chapterIndex }
    }
    fun read(index: Int, page: Int) {
        if (scan == null) return
        onRead(ReadRequest(details.slug, details.title, image, scan.name, scan.path, index, page))
    }
    val requestChapters = rememberScanDownloadRequester()
    fun downloadChapters(indices: List<Int>) {
        val list = chapters ?: return
        if (scan == null) return
        requestChapters(
            indices.filter { it in list.labels.indices }.map { i ->
                ScanChapterDownload(details.slug, details.title, image, scan.name, scan.path, i, list.labels[i])
            },
            list,
        )
    }
    var chaptersSheet by remember { mutableStateOf(false) }
    var chapterPicker by remember { mutableStateOf(false) }
    val nextChapter = lastRead?.let { if (it.finished) it.chapterIndex + 1 else it.chapterIndex } ?: 0
    if (chapterPicker && chapters != null && scan != null) {
        DownloadPicker(
            title = "Choisir les chapitres",
            subtitle = scan.name,
            items = chapters.labels.mapIndexed { i, label ->
                val item = downloadByChapter[i]
                PickerItem(
                    title = label,
                    subtitle = listOfNotNull("${chapters.pageCount(i)} pages", "Lu".takeIf { readByChapter[i]?.finished == true }).joinToString(" · "),
                    number = chapterNumber(chapters.labels, i),
                    download = item?.let(::scanBadge),
                    selectable = item == null || item.state == DownloadState.FAILED,
                )
            },
            startIndex = nextChapter,
            onConfirm = ::downloadChapters,
            onDismiss = { chapterPicker = false },
        )
    }
    if (chaptersSheet && chapters != null && scan != null) {
        val count = chapters.labels.size
        val next = nextChapter
        fun range(n: Int): List<Int> = (next until minOf(count, next + n)).toList()
        fun number(i: Int) = chapters.labels[i].removePrefix("Chapitre ")
        fun rangeLabel(r: List<Int>) = "Les ${r.size} prochains · ch. ${number(r.first())} à ${number(r.last())}"
        val downloaded = scanDownloads.count { it.slug == details.slug } + downloads.count { it.info.slug == details.slug }
        ActionSheet(
            title = "Télécharger",
            subtitle = "${scan.name} · pour lire sans connexion",
            actions = listOfNotNull(
                SheetAction("Choisir les chapitres…", Icons.Filled.Check) { chapterPicker = true },
                range(5).takeIf { it.size > 1 }?.let { r -> SheetAction(rangeLabel(r), DownloadIcon) { downloadChapters(r) } },
                range(10).takeIf { it.size > 5 }?.let { r -> SheetAction(rangeLabel(r), DownloadIcon) { downloadChapters(r) } },
                range(25).takeIf { it.size > 10 }?.let { r -> SheetAction(rangeLabel(r), DownloadIcon) { downloadChapters(r) } },
                if (count <= MAX_SCAN_DOWNLOAD) SheetAction("Tous les chapitres · $count", DownloadIcon) { downloadChapters((0 until count).toList()) } else null,
                downloaded.takeIf { it > 0 }?.let { n -> SheetAction("Voir mes téléchargements ($n)", Icons.Filled.PlayArrow) { onOpenDownloads(details.slug) } },
            ),
            onDismiss = { chaptersSheet = false },
        )
    }

    val compact = isCompactHeight()
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { playFocus.requestFocus() } }

    val portrait = isPortrait()

    // Pieces shared by both layouts.
    /**
     * [short] on a phone: just "Reprendre" / "Suivant" (the list opens on that episode, with its
     * remaining time), so the button never gets cut.
     */
    val primaryButton: @Composable (Modifier, Boolean) -> Unit = { modifier, short ->
        if (scan != null) {
            PillButton(
                text = lastRead?.let {
                    when {
                        it.finished -> if (short) "Suivant" else "Chapitre suivant"
                        short -> "Reprendre"
                        else -> "Reprendre · ${it.chapterLabel}"
                    }
                } ?: "Lire",
                onClick = { lastRead?.let { onRead(it.toReadRequest(chapters?.labels?.size)) } ?: read(0, 0) },
                icon = Icons.Filled.PlayArrow,
                primary = true,
                modifier = modifier.focusRequester(playFocus),
            )
        } else {
            PillButton(
                text = when {
                    last == null -> "Regarder"
                    last.finished -> if (short) "Suivant" else "Épisode suivant"
                    short -> "Reprendre"
                    else -> "Reprendre · ${last.episodeLabel}"
                },
                onClick = { if (last != null) onPlay(last.toPlayRequest()) else play(0, 0.0) },
                icon = Icons.Filled.PlayArrow,
                primary = true,
                modifier = modifier.focusRequester(playFocus),
            )
        }
    }
    /** "Ma liste" and "Télécharger"; [iconsOnly] on a phone, where they share the line with the main button. */
    val otherButtons: @Composable (iconsOnly: Boolean) -> Unit = { iconsOnly ->
        PillButton(
            text = if (iconsOnly) "" else "Ma liste",
            onClick = { Services.library.toggleFavorite(details.slug, details.title, image) },
            icon = if (isFavorite) Icons.Filled.Check else Icons.Filled.Add,
        )
        val downloadText = if (iconsOnly) "" else "Télécharger"
        if (Services.isTv) {
            // No offline downloads on a TV.
        } else if (scan != null) {
            if (chapters != null) PillButton(text = downloadText, onClick = { chaptersSheet = true }, icon = DownloadIcon)
        } else if (episodes != null) {
            PillButton(text = downloadText, onClick = { downloadSheet = true }, icon = DownloadIcon)
        }
    }
    val buttons: @Composable () -> Unit = {
        primaryButton(Modifier, false)
        otherButtons(false)
    }
    val noSeasons = details.seasons.isEmpty() && details.scans.isEmpty()
    val seasonPills: @Composable () -> Unit = {
        // Language switch, then the seasons, then the scans, on one row.
        SmoothRowScroll { LazyRow(
            contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.focusRestorer(),
        ) {
            if (details.seasons.isNotEmpty()) {
                items(listOf(LANG_VOSTFR to "VOSTFR", LANG_VF to "VF")) { (lang, label) ->
                    SelectPill(label, selected = scan == null && state.lang == lang, onClick = { vm.selectLang(lang) })
                }
                item {
                    Box(Modifier.padding(horizontal = 6.dp).width(1.dp).height(26.dp).background(Color.White.copy(alpha = 0.3f)))
                }
                itemsIndexed(details.seasons) { i, s ->
                    SelectPill(s.name, selected = scan == null && i == state.seasonIndex, onClick = { vm.selectSeason(i) })
                }
            }
            if (details.scans.isNotEmpty() && details.seasons.isNotEmpty()) {
                item {
                    Box(Modifier.padding(horizontal = 6.dp).width(1.dp).height(26.dp).background(Color.White.copy(alpha = 0.3f)))
                }
            }
            items(details.scans) { s ->
                SelectPill(s.name, selected = scan?.path == s.path, onClick = { vm.selectScan(s.path) })
            }
        } }
    }
    val sectionTitle: @Composable (small: Boolean) -> Unit = { small ->
        val count = (state.episodes as? Load.Ready)?.value?.labels?.size
        Text(
            if (scan != null) listOfNotNull(scan.name, chapters?.labels?.size?.let { "$it chapitres" }).joinToString(" · ")
            else listOfNotNull(seasonName.ifEmpty { null }, count?.let { "$it épisodes" }).joinToString(" · "),
            style = if (small) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = ScreenPadding),
        )
    }
    val list: @Composable (vertical: Boolean) -> Unit = { vertical ->
        if (scan != null) {
            key(scan.path) {
                ChaptersRow(
                    chapters = state.chapters,
                    imageUrl = details.backdropUrl,
                    readByChapter = readByChapter,
                    downloads = downloadByChapter,
                    startIndex = lastRead?.chapterIndex ?: 0,
                    onRead = ::read,
                    onDownload = { downloadChapters(listOf(it)) },
                    vertical = vertical,
                    entryFor = { index ->
                        readByChapter[index] ?: ReadEntry(
                            details.slug, details.title, image, scan.name, scan.path, index,
                            chapters?.labels?.getOrNull(index).orEmpty(), page = 0,
                            pageCount = chapters?.pageCount(index) ?: 1, updatedAt = 0L,
                        )
                    },
                )
            }
        } else {
            // Re-created per season so it starts at the right position.
            key(seasonPath) {
                EpisodesRow(
                    episodes = state.episodes,
                    lang = state.lang,
                    imageUrl = details.backdropUrl,
                    art = state.art,
                    progressByEpisode = progressByEpisode,
                    downloads = downloadByEpisode,
                    startIndex = last?.takeIf { it.seasonPath == seasonPath }?.episodeIndex ?: 0,
                    onPlay = ::play,
                    onDownload = { download(listOf(it)) },
                    vertical = vertical,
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

    if (portrait) {
        // Upright: a compact presentation above the episodes (or chapters). Only the list scrolls;
        // scrolling it slides the presentation away, the season pills staying on top, and back at
        // the top of the list it comes back.
        val config = LocalConfiguration.current
        val narrow = config.screenWidthDp < 600
        val bannerHeight = minOf(config.screenWidthDp * 0.42f, config.screenHeightDp * 0.22f).dp
        var collapsed by remember { mutableFloatStateOf(0f) }
        var collapsible by remember { mutableIntStateOf(0) }
        val collapse = remember {
            object : NestedScrollConnection {
                // The list moves up: hide the presentation first.
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (available.y >= 0f) return Offset.Zero
                    val next = (collapsed - available.y).coerceAtMost(collapsible.toFloat())
                    val used = next - collapsed
                    collapsed = next
                    return Offset(0f, -used)
                }

                // The list is back at its top and still pulled down: show it again.
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (available.y <= 0f) return Offset.Zero
                    val next = (collapsed - available.y).coerceAtLeast(0f)
                    val used = collapsed - next
                    collapsed = next
                    return Offset(0f, used)
                }
            }
        }
        // Another season, language or scan panel: show the presentation again.
        LaunchedEffect(scanPath, seasonPath) { collapsed = 0f }
        Column(Modifier.fillMaxSize().nestedScroll(collapse)) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                        collapsible = placeable.height
                        val offset = collapsed.roundToInt().coerceIn(0, placeable.height)
                        layout(placeable.width, placeable.height - offset) { placeable.place(0, -offset) }
                    }
            ) {
                Column {
                    Box(Modifier.fillMaxWidth().height(bannerHeight)) {
                        AsyncImage(
                            model = details.backdropUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.25f to Color.Transparent, 1f to Background)))
                        Text(
                            details.title,
                            style = if (narrow) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = ScreenPadding),
                        )
                    }
                    Column(Modifier.padding(horizontal = ScreenPadding)) {
                        if (details.meta.isNotBlank()) {
                            Text(details.meta, style = MaterialTheme.typography.labelMedium, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.height(6.dp))
                        // A couple of lines, the rest with a tap.
                        var expanded by remember { mutableStateOf(false) }
                        Text(
                            details.synopsis,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.85f),
                            maxLines = if (expanded) 14 else if (narrow) 2 else 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable(interactionSource = null, indication = null) { expanded = !expanded },
                        )
                        Spacer(Modifier.height(10.dp))
                        if (narrow) {
                            // One line on a phone: the main button, then icons.
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                primaryButton(Modifier.weight(1f), true)
                                otherButtons(true)
                            }
                        } else {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { buttons() }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
            if (noSeasons) {
                Text("Aucune saison disponible.", color = TextSecondary, modifier = Modifier.padding(horizontal = ScreenPadding))
            } else {
                seasonPills()
                sectionTitle(narrow)
                Spacer(Modifier.height(6.dp))
                Box(Modifier.weight(1f).fillMaxWidth()) { list(true) }
            }
        }
        return
    }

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
                    // The text keeps to the left of the picture; the buttons may use the full width.
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.wrapContentWidth(Alignment.Start, unbounded = true),
                    ) { buttons() }
                }
            }
            if (noSeasons) {
                item {
                    Text("Aucune saison disponible.", color = TextSecondary, modifier = Modifier.padding(horizontal = ScreenPadding))
                }
            } else {
                item { seasonPills() }
                item { sectionTitle(false) }
                item { list(false) }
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
    downloads: Map<Int, DownloadItem>,
    startIndex: Int,
    onPlay: (index: Int, startSec: Double) -> Unit,
    onDownload: (index: Int) -> Unit,
    entryFor: (index: Int, label: String) -> WatchEntry,
    vertical: Boolean = false,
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
                val download = downloads[index]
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
                        if ((0 until index).any { progressByEpisode[it]?.finished != true }) {
                            SheetAction("Marquer comme vu jusqu'ici", Icons.Filled.Check) {
                                Services.library.markWatchedUpTo((0..index).map { entryFor(it, eps.labels[it]) })
                            }
                        } else null,
                        if (Services.isTv) null else when (download?.state) {
                            null -> SheetAction("Télécharger", DownloadIcon) { onDownload(index) }
                            DownloadState.DONE -> SheetAction("Supprimer le téléchargement", Icons.Filled.Delete) { Services.downloads.remove(download.id) }
                            DownloadState.FAILED -> SheetAction("Réessayer le téléchargement", Icons.Filled.Refresh) { Services.downloads.retry(download.id) }
                            else -> SheetAction("Annuler le téléchargement", Icons.Filled.Close) { Services.downloads.remove(download.id) }
                        },
                    ),
                    onDismiss = { sheetFor = null },
                )
            }

            // Upright (phone, tablet): the list scrolls on its own under the fixed presentation.
            if (vertical) {
                val ranges = remember(eps.labels) { eps.labels.indices.chunked(RANGE_SIZE) }
                val current by remember { derivedStateOf { listState.firstVisibleItemIndex / RANGE_SIZE } }
                Column(Modifier.fillMaxSize()) {
                    if (eps.labels.size > RANGE_THRESHOLD) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            itemsIndexed(ranges) { r, indices ->
                                val first = episodeNumber(eps.labels[indices.first()]) ?: (indices.first() + 1)
                                val last = episodeNumber(eps.labels[indices.last()]) ?: (indices.last() + 1)
                                SelectPill("$first–$last", selected = r == current, onClick = { scope.launch { listState.scrollToItem(indices.first()) } })
                            }
                        }
                    }
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(start = ScreenPadding - 6.dp, end = ScreenPadding - 6.dp, top = 6.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(eps.labels) { i, label ->
                            val progress = progressByEpisode[i]
                            val remaining = progress?.let { (it.durationSec - it.positionSec).coerceAtLeast(0.0) }
                            val episodeArt = episodeArt(art, label)
                            EpisodeListItem(
                                number = label.removePrefix("Episode ").takeIf { it.length <= 5 } ?: "${i + 1}",
                                title = episodeArt?.title ?: label,
                                subtitle = listOfNotNull(label.takeIf { episodeArt?.title != null }, episodeArt?.details).joinToString(" · ").ifEmpty { null },
                                imageUrl = episodeArt?.imageUrl ?: imageUrl,
                                dimmed = episodeArt?.imageUrl == null,
                                status = when {
                                    progress == null -> null
                                    progress.finished -> "Vu"
                                    else -> "${formatTime(remaining ?: 0.0)} restantes"
                                },
                                progress = progress?.progress,
                                watched = progress?.finished == true,
                                download = downloads[i]?.let(::badgeText),
                                description = episodeArt?.overview,
                                onClick = { onPlay(i, if (progress != null && !progress.finished) progress.positionSec else 0.0) },
                                onLongClick = { sheetFor = i },
                            )
                        }
                    }
                }
                return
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
                        download = downloads[i]?.let(::badgeText),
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
/** "Toute la saison" is offered up to this many episodes (a 200-episode saga would fill the device). */
private const val MAX_SEASON_DOWNLOAD = 50
/** "Tous les chapitres" is offered up to this many chapters. */
private const val MAX_SCAN_DOWNLOAD = 150
