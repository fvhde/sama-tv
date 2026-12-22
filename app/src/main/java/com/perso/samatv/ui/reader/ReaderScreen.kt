package com.perso.samatv.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Dimension
import coil.size.Size
import com.perso.samatv.Services
import com.perso.samatv.data.ReadEntry
import com.perso.samatv.data.ScanChapters
import com.perso.samatv.ui.components.CenterMessage
import com.perso.samatv.ui.components.Load
import com.perso.samatv.ui.components.LoadingScreen
import com.perso.samatv.ui.components.PillButton
import com.perso.samatv.ui.components.Spinner
import com.perso.samatv.ui.theme.TextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** What to open in the reader. */
data class ReadRequest(
    val slug: String,
    val title: String,
    val imageUrl: String,
    val scanName: String,
    val scanPath: String,
    val chapterIndex: Int,
    val page: Int = 0,
)

/** Where a read entry resumes: its page, or the next chapter once finished. */
fun ReadEntry.toReadRequest(chapterCount: Int? = null): ReadRequest {
    val next = finished && (chapterCount == null || chapterIndex + 1 < chapterCount)
    return ReadRequest(slug, title, imageUrl, scanName, scanPath, if (next) chapterIndex + 1 else chapterIndex, if (next) 0 else page)
}

class ReaderViewModel(private val request: ReadRequest) : ViewModel() {

    data class State(val chapters: Load<ScanChapters> = Load.Loading, val chapter: Int, val startPage: Int)

    private val _state = MutableStateFlow(State(chapter = request.chapterIndex, startPage = request.page))
    val state: StateFlow<State> = _state.asStateFlow()

    private val downloads = Services.scanDownloads

    init {
        load()
    }

    fun load() {
        _state.update { it.copy(chapters = Load.Loading) }
        viewModelScope.launch {
            val offline = downloads.offlineChapters(request.slug, request.scanPath)
            // A downloaded chapter opens straight away, network or not.
            if (offline != null && downloads.isDone(request.slug, request.scanPath, request.chapterIndex)) {
                _state.update { it.copy(chapters = Load.Ready(offline)).inRange(offline) }
                runCatching { Services.repo.scanChapters(request.slug, request.scanPath) }.getOrNull()?.let { fresh ->
                    if (fresh.labels.size >= offline.labels.size) _state.update { it.copy(chapters = Load.Ready(fresh)) }
                }
                return@launch
            }
            val chapters = try {
                Services.repo.scanChapters(request.slug, request.scanPath)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                offline ?: run {
                    _state.update { it.copy(chapters = Load.Failed("Impossible de charger les chapitres.\n${e.message.orEmpty()}")) }
                    return@launch
                }
            }
            _state.update {
                if (chapters != null) it.copy(chapters = Load.Ready(chapters)).inRange(chapters) else it.copy(chapters = Load.Failed("Scans introuvables."))
            }
        }
    }

    /** "Chapitre suivant" after the last chapter online: stay on the last one. */
    private fun State.inRange(list: ScanChapters): State =
        if (chapter > list.labels.lastIndex) copy(chapter = list.labels.lastIndex.coerceAtLeast(0), startPage = 0) else this

    fun goTo(chapter: Int) {
        val list = (_state.value.chapters as? Load.Ready)?.value ?: return
        if (chapter !in list.labels.indices) return
        _state.update { it.copy(chapter = chapter, startPage = 0) }
    }

    /** Each page: its downloaded file, else its address on the site. */
    fun pages(list: ScanChapters, chapter: Int): List<Any> = (1..list.pageCount(chapter)).map { page ->
        downloads.pageFile(request.slug, request.scanPath, chapter, page)
            ?: Services.repo.scanPageUrl(list.workName, chapter, page)
    }

    fun saveProgress(list: ScanChapters, chapter: Int, page: Int, pageCount: Int) {
        if (pageCount == 0) return
        Services.reading.save(
            ReadEntry(
                slug = request.slug,
                title = request.title,
                imageUrl = request.imageUrl,
                scanName = request.scanName,
                scanPath = request.scanPath,
                chapterIndex = chapter,
                chapterLabel = list.labels[chapter],
                page = page.coerceIn(0, pageCount - 1),
                pageCount = pageCount,
                updatedAt = System.currentTimeMillis(),
            )
        )
    }
}

@Composable
fun ReaderScreen(request: ReadRequest, onBack: () -> Unit) {
    val vm: ReaderViewModel = viewModel(key = "reader:${request.slug}/${request.scanPath}") { ReaderViewModel(request) }
    val state by vm.state.collectAsStateWithLifecycle()

    // The screen stays on while reading.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    when (val chapters = state.chapters) {
        Load.Loading -> LoadingScreen("Chargement des chapitres…")
        is Load.Failed -> CenterMessage(chapters.message, "Réessayer", vm::load)
        is Load.Ready -> key(state.chapter) {
            ChapterReader(request, chapters.value, state.chapter, state.startPage, vm, onBack)
        }
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun ChapterReader(
    request: ReadRequest,
    list: ScanChapters,
    chapter: Int,
    startPage: Int,
    vm: ReaderViewModel,
    onBack: () -> Unit,
) {
    val pages = remember(list, chapter) { vm.pages(list, chapter) }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = startPage.coerceIn(0, maxOf(0, pages.size)))
    val scope = rememberCoroutineScope()
    var bars by remember { mutableStateOf(true) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val hasNext = chapter + 1 < list.labels.size
    val hasPrevious = chapter > 0

    // The page reached: the first one on screen, or the last once the end of the chapter shows.
    LaunchedEffect(listState, pages) {
        snapshotFlow {
            val atEnd = listState.layoutInfo.visibleItemsInfo.any { it.index >= pages.size }
            if (atEnd) pages.lastIndex else listState.firstVisibleItemIndex
        }
            .distinctUntilChanged()
            .debounce(500)
            .collect { page -> vm.saveProgress(list, chapter, page, pages.size) }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .focusable()
            // TV remote: ▲▼ scroll, ◀▶ change chapter, OK shows or hides the bars.
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionDown -> scope.launch { listState.scrollPage(0.8f) }.let { true }
                    Key.DirectionUp -> scope.launch { listState.scrollPage(-0.8f) }.let { true }
                    Key.DirectionRight -> { if (hasNext) vm.goTo(chapter + 1); true }
                    Key.DirectionLeft -> { if (hasPrevious) vm.goTo(chapter - 1); true }
                    Key.DirectionCenter, Key.Enter -> { bars = !bars; true }
                    else -> false
                }
            },
    ) {
        val offlineMissing = remember(pages) { pages.isNotEmpty() && pages.none { it is File } && !Services.isOnline() }
        if (pages.isEmpty()) {
            CenterMessage("Ce chapitre n'est pas encore en ligne.", if (hasNext) "Chapitre suivant" else null, { vm.goTo(chapter + 1) })
        } else if (offlineMissing) {
            CenterMessage("Pas de connexion, et ce chapitre n'est pas téléchargé.", "Retour", onBack)
        } else {
            LazyColumn(
                state = listState,
                horizontalAlignment = Alignment.CenterHorizontally,
                contentPadding = PaddingValues(bottom = 24.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures(onTap = { bars = !bars }) },
            ) {
                items(pages.size) { i ->
                    Page(pages[i], Modifier.widthIn(max = MAX_PAGE_WIDTH).fillMaxWidth())
                }
                item {
                    ChapterEnd(
                        label = list.labels[chapter],
                        nextLabel = list.labels.getOrNull(chapter + 1),
                        onNext = { vm.goTo(chapter + 1) },
                        onBack = onBack,
                    )
                }
            }
        }
        AnimatedVisibility(visible = bars, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            val page = (listState.firstVisibleItemIndex + 1).coerceAtMost(pages.size)
            TopBar(
                title = request.title,
                subtitle = "${list.labels[chapter]} · page $page / ${pages.size}",
                hasPrevious = hasPrevious,
                hasNext = hasNext,
                onBack = onBack,
                onPrevious = { vm.goTo(chapter - 1) },
                onNext = { vm.goTo(chapter + 1) },
            )
        }
    }
}

private suspend fun LazyListState.scrollPage(fraction: Float) {
    animateScrollBy(layoutInfo.viewportSize.height * fraction)
}

/** One page, as wide as the screen allows, its height following the picture. */
@Composable
private fun Page(model: Any, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var loaded by remember(model) { mutableStateOf(false) }
    var failed by remember(model) { mutableStateOf(false) }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val width = constraints.maxWidth
        // Decoded at the screen's width: tall webtoon strips would not fit in memory otherwise.
        val request = remember(model, width) {
            ImageRequest.Builder(context).data(model).size(Size(Dimension(width), Dimension.Undefined)).build()
        }
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.FillWidth,
            onSuccess = { loaded = true },
            onError = { failed = true },
            modifier = Modifier
                .fillMaxWidth()
                .then(if (loaded) Modifier else Modifier.heightIn(min = maxWidth * 1.4f)),
        )
        when {
            failed -> Text("Page indisponible", color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
            !loaded -> Spinner()
        }
    }
}

@Composable
private fun ChapterEnd(label: String, nextLabel: String?, onNext: () -> Unit, onBack: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Fin du ${label.replaceFirstChar { it.lowercase() }}", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        if (nextLabel != null) {
            PillButton("Suivant : $nextLabel", onNext, icon = Icons.Filled.KeyboardArrowRight, primary = true)
        } else {
            Text("C'est le dernier chapitre en ligne.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        PillButton("Retour", onBack, icon = Icons.Filled.ArrowBack)
    }
}

@Composable
private fun TopBar(
    title: String,
    subtitle: String,
    hasPrevious: Boolean,
    hasNext: Boolean,
    onBack: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.9f), Color.Transparent)))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PillButton("", onBack, icon = Icons.Filled.ArrowBack)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 1)
        }
        if (hasPrevious) PillButton("", onPrevious, icon = Icons.Filled.KeyboardArrowLeft)
        if (hasNext) PillButton("", onNext, icon = Icons.Filled.KeyboardArrowRight)
    }
    Spacer(Modifier.height(1.dp))
}

private val MAX_PAGE_WIDTH = 900.dp
