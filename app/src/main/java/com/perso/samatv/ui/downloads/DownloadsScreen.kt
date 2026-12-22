package com.perso.samatv.ui.downloads

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.perso.samatv.Services
import com.perso.samatv.data.ScanChapters
import com.perso.samatv.data.WatchEntry
import com.perso.samatv.download.DownloadInfo
import com.perso.samatv.download.DownloadItem
import com.perso.samatv.download.DownloadState
import com.perso.samatv.download.Downloads
import com.perso.samatv.download.ScanChapterDownload
import com.perso.samatv.download.formatBytes
import com.perso.samatv.player.PlayRequest
import com.perso.samatv.ui.reader.ReadRequest
import com.perso.samatv.ui.components.ActionSheet
import com.perso.samatv.ui.components.CenterMessage
import com.perso.samatv.ui.components.DownloadIcon
import com.perso.samatv.ui.components.PillButton
import com.perso.samatv.ui.components.ProgressStrip
import com.perso.samatv.ui.components.SamaIcon
import com.perso.samatv.ui.components.ScreenPadding
import com.perso.samatv.ui.components.SelectPill
import com.perso.samatv.ui.components.SheetAction
import com.perso.samatv.ui.components.cardClick
import com.perso.samatv.ui.components.focusScale
import com.perso.samatv.ui.theme.Accent
import com.perso.samatv.ui.theme.CardSurface
import com.perso.samatv.ui.theme.TextSecondary

/*
 * Downloads, in two levels so that many shows stay easy to browse:
 *  - DownloadsScreen: one card per show (size, number of episodes, progress);
 *  - DownloadedShowScreen: that show's seasons and their episodes.
 * Both work without the network.
 */

/** One show's downloads: episodes and scan chapters. */
private class ShowDownloads(val slug: String, val title: String, val items: List<DownloadItem>, val chapters: List<ScanChapterDownload>) {
    val done = items.count { it.state == DownloadState.DONE }
    val chaptersDone = chapters.count { it.state == DownloadState.DONE }
    val active = items.filter { it.state != DownloadState.DONE && it.state != DownloadState.FAILED }
    val activeChapters = chapters.filter { it.isActive }
    val failed = items.count { it.state == DownloadState.FAILED } + chapters.count { it.state == DownloadState.FAILED }
    val bytes = items.sumOf { it.bytes } + chapters.sumOf { it.bytes }
    val seasons = items.map { it.info.seasonPath }.distinct().size
    val count = items.size + chapters.size
    val lastAdded = maxOf(items.maxOfOrNull { it.info.addedAt } ?: 0L, chapters.maxOfOrNull { it.addedAt } ?: 0L)
}

@Composable
fun DownloadsScreen(onOpenShow: (slug: String) -> Unit) {
    val items by Services.downloads.items.collectAsStateWithLifecycle()
    val chapters by Services.scanDownloads.items.collectAsStateWithLifecycle()
    val maxHeight by Services.downloads.maxHeight.collectAsStateWithLifecycle()
    val waitingForNetwork by Services.downloads.waitingForNetwork.collectAsStateWithLifecycle()
    var sheetFor by remember { mutableStateOf<ShowDownloads?>(null) }

    if (items.isEmpty() && chapters.isEmpty()) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                CenterMessage("Aucun téléchargement pour l'instant.\nSur la page d'une série : « Télécharger », ou maintenez OK sur un épisode.")
            }
            QualityChoice(maxHeight, Modifier.padding(horizontal = ScreenPadding, vertical = 24.dp))
        }
        return
    }

    // Most recently added show first.
    val shows = remember(items, chapters) {
        val videosBySlug = items.groupBy { it.info.slug }
        val chaptersBySlug = chapters.groupBy { it.slug }
        (videosBySlug.keys + chaptersBySlug.keys).map { slug ->
            val videos = videosBySlug[slug].orEmpty()
            val scans = chaptersBySlug[slug].orEmpty()
            ShowDownloads(slug, videos.firstOrNull()?.info?.title ?: scans.first().title, videos, scans)
        }.sortedByDescending { it.lastAdded }
    }
    val done = items.count { it.state == DownloadState.DONE }
    val chaptersDone = chapters.count { it.state == DownloadState.DONE }
    val used = remember(items, chapters) { Services.downloads.usedBytes() + Services.scanDownloads.usedBytes() }
    val free = remember(items) { Services.downloads.freeBytes() }
    val active = items.filter { it.state != DownloadState.DONE && it.state != DownloadState.FAILED }
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 240.dp),
        contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Text("Téléchargements", style = MaterialTheme.typography.headlineMedium)
                Text(
                    listOfNotNull(
                        "${shows.size} série${if (shows.size > 1) "s" else ""}",
                        done.takeIf { it > 0 }?.let { "$it épisode${if (it > 1) "s" else ""}" },
                        chaptersDone.takeIf { it > 0 }?.let { "$it chapitre${if (it > 1) "s" else ""}" },
                        "${formatBytes(used)} utilisés",
                        "${formatBytes(free)} libres",
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                )
                if (active.isNotEmpty()) ActiveSummary(active, waitingForNetwork, Modifier.padding(top = 12.dp))
                Spacer(Modifier.height(14.dp))
                QualityChoice(maxHeight)
            }
        }
        items(shows, key = { it.slug }) { show ->
            ShowCard(
                show = show,
                onClick = { onOpenShow(show.slug) },
                onLongClick = { sheetFor = show },
                modifier = if (show === shows.first()) Modifier.focusRequester(firstFocus) else Modifier,
            )
        }
    }

    sheetFor?.let { show ->
        ActionSheet(
            title = show.title,
            subtitle = "${show.count} téléchargement${if (show.count > 1) "s" else ""} · ${formatBytes(show.bytes)}",
            actions = listOf(
                SheetAction("Voir les téléchargements", Icons.Filled.List) { onOpenShow(show.slug) },
                SheetAction("Tout supprimer", Icons.Filled.Delete) {
                    Services.downloads.removeAll { it.slug == show.slug }
                    Services.scanDownloads.removeAll { it.slug == show.slug }
                },
            ),
            onDismiss = { sheetFor = null },
        )
    }
}

/** What is downloading right now, in one line with its progress. */
@Composable
private fun ActiveSummary(active: List<DownloadItem>, waitingForNetwork: Boolean, modifier: Modifier = Modifier) {
    val current = active.firstOrNull { it.state == DownloadState.DOWNLOADING }
        ?: active.firstOrNull { it.state == DownloadState.PREPARING }
    val transferring = active.filter { it.state == DownloadState.DOWNLOADING || it.state == DownloadState.QUEUED }
    Column(modifier.fillMaxWidth(0.6f)) {
        Text(
            buildString {
                append("${active.size} en cours")
                if (waitingForNetwork) append(" · ${waitingText().lowercase()}")
                else if (current != null) append(" · ${current.info.title} · ${current.info.episodeLabel} · ${statusText(current, false).lowercase()}")
            },
            style = MaterialTheme.typography.bodyMedium,
            color = Accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (transferring.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            ProgressStrip(transferring.map { it.percent }.average().toFloat() / 100f, Modifier.fillMaxWidth(), height = 3.dp)
        }
    }
}

@Composable
private fun ShowCard(show: ShowDownloads, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale = focusScale(focused, pressed, 1.05f)
    val shape = RoundedCornerShape(8.dp)
    Column(modifier.cardClick(interaction, onClick, onLongClick)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(shape)
                .background(CardSurface)
                .border(3.dp, if (focused) Color.White else Color.Transparent, shape),
        ) {
            AsyncImage(
                model = showArtwork(show.slug),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f))))
            val transferring = show.active.filter { it.state == DownloadState.DOWNLOADING || it.state == DownloadState.QUEUED }.map { it.percent } +
                show.activeChapters.map { it.percent }
            if (transferring.isNotEmpty()) {
                ProgressStrip(
                    transferring.average().toFloat() / 100f,
                    Modifier.align(Alignment.BottomStart).fillMaxWidth(),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(show.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            listOfNotNull(
                if (show.seasons > 1) "${show.seasons} saisons" else null,
                show.done.takeIf { it > 0 }?.let { "$it épisode${if (it > 1) "s" else ""}" },
                show.chaptersDone.takeIf { it > 0 }?.let { "$it chapitre${if (it > 1) "s" else ""}" },
                formatBytes(show.bytes),
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
            maxLines = 1,
        )
        val inProgress = show.active.size + show.activeChapters.size
        val status = listOfNotNull(
            if (inProgress > 0) "$inProgress en cours" else null,
            if (show.failed > 0) "${show.failed} échec${if (show.failed > 1) "s" else ""}" else null,
        )
        if (status.isNotEmpty()) Text(status.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Accent, maxLines = 1)
    }
}

/** One show's downloaded episodes, season by season. */
@Composable
fun DownloadedShowScreen(slug: String, onPlay: (PlayRequest) -> Unit, onRead: (ReadRequest) -> Unit, onEmpty: () -> Unit) {
    val all by Services.downloads.items.collectAsStateWithLifecycle()
    val allChapters by Services.scanDownloads.items.collectAsStateWithLifecycle()
    val waitingForNetwork by Services.downloads.waitingForNetwork.collectAsStateWithLifecycle()
    val history by Services.library.episodes.collectAsStateWithLifecycle()
    val reading by Services.reading.entries.collectAsStateWithLifecycle()
    val items = remember(all, slug) { all.filter { it.info.slug == slug } }
    val chapters = remember(allChapters, slug) { allChapters.filter { it.slug == slug } }
    var sheetFor by remember { mutableStateOf<DownloadItem?>(null) }
    var chapterSheetFor by remember { mutableStateOf<ScanChapterDownload?>(null) }
    var deleteSeason by remember { mutableStateOf<List<DownloadItem>?>(null) }
    var deleteScan by remember { mutableStateOf<List<ScanChapterDownload>?>(null) }

    // Everything deleted: back to the list of shows.
    val empty = items.isEmpty() && chapters.isEmpty()
    LaunchedEffect(empty) { if (empty) onEmpty() }
    if (empty) return

    val title = items.firstOrNull()?.info?.title ?: chapters.first().title
    val scans = remember(chapters) { chapters.groupBy { it.scanPath }.toList().sortedBy { it.first } }
    fun read(chapter: ScanChapterDownload) {
        val entry = reading.find { it.slug == chapter.slug && it.scanPath == chapter.scanPath && it.chapterIndex == chapter.chapterIndex }
        onRead(
            ReadRequest(
                chapter.slug, chapter.title, chapter.imageUrl, chapter.scanName, chapter.scanPath, chapter.chapterIndex,
                page = entry?.takeIf { !it.finished }?.page ?: 0,
            )
        )
    }
    val seasons = remember(items) {
        items.groupBy { it.info.seasonPath }.toList().sortedWith(compareBy({ seasonOrder(it.first) }, { it.first }))
    }
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }

    fun play(item: DownloadItem) = onPlay(playRequest(item, history))

    LazyColumn(
        contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            Column {
                Text(title, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(
                        items.size.takeIf { it > 0 }?.let { "$it épisode${if (it > 1) "s" else ""}" },
                        chapters.size.takeIf { it > 0 }?.let { "$it chapitre${if (it > 1) "s" else ""}" },
                        formatBytes(items.sumOf { it.bytes } + chapters.sumOf { it.bytes }),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                )
            }
        }
        scans.forEachIndexed { s, (path, list) ->
            item(key = "scan:$path") {
                SectionHeader(
                    title = list.first().scanName,
                    subtitle = "${list.size} chapitre${if (list.size > 1) "s" else ""} · ${formatBytes(list.sumOf { it.bytes })}",
                    onDelete = { deleteScan = list },
                )
            }
            val sorted = list.sortedBy { it.chapterIndex }
            items(sorted, key = { it.id }) { chapter ->
                ChapterRow(
                    chapter = chapter,
                    onClick = { if (chapter.state == DownloadState.DONE) read(chapter) else chapterSheetFor = chapter },
                    onLongClick = { chapterSheetFor = chapter },
                    modifier = if (s == 0 && items.isEmpty() && chapter === sorted.first()) Modifier.focusRequester(firstFocus) else Modifier,
                )
            }
        }
        seasons.forEachIndexed { s, (path, episodes) ->
            item(key = "season:$path") {
                SectionHeader(
                    title = episodes.first().info.seasonName,
                    subtitle = "${episodes.size} épisode${if (episodes.size > 1) "s" else ""} · ${formatBytes(episodes.sumOf { it.bytes })}",
                    onDelete = { deleteSeason = episodes },
                )
            }
            val sorted = episodes.sortedBy { it.info.episodeIndex }
            items(sorted, key = { it.id }) { item ->
                DownloadRow(
                    item = item,
                    waitingForNetwork = waitingForNetwork,
                    onClick = { if (item.state == DownloadState.DONE) play(item) else sheetFor = item },
                    onLongClick = { sheetFor = item },
                    modifier = if (s == 0 && item === sorted.first()) Modifier.focusRequester(firstFocus) else Modifier,
                )
            }
        }
    }

    sheetFor?.let { item ->
        val downloads = Services.downloads
        ActionSheet(
            title = "${item.info.title} · ${item.info.episodeLabel}",
            subtitle = statusText(item, waitingForNetwork),
            actions = when (item.state) {
                DownloadState.DONE -> listOf(
                    SheetAction("Lire", Icons.Filled.PlayArrow) { play(item) },
                    SheetAction("Supprimer le téléchargement", Icons.Filled.Delete) { downloads.remove(item.id) },
                )
                DownloadState.FAILED -> listOf(
                    SheetAction("Réessayer", Icons.Filled.Refresh) { downloads.retry(item.id) },
                    SheetAction("Supprimer", Icons.Filled.Delete) { downloads.remove(item.id) },
                )
                else -> listOf(SheetAction("Annuler le téléchargement", Icons.Filled.Close) { downloads.remove(item.id) })
            },
            onDismiss = { sheetFor = null },
        )
    }
    chapterSheetFor?.let { chapter ->
        val scans = Services.scanDownloads
        ActionSheet(
            title = "${chapter.title} · ${chapter.chapterLabel}",
            subtitle = chapterStatus(chapter),
            actions = when (chapter.state) {
                DownloadState.DONE -> listOf(
                    SheetAction("Lire", Icons.Filled.PlayArrow) { read(chapter) },
                    SheetAction("Supprimer le téléchargement", Icons.Filled.Delete) { scans.remove(chapter.id) },
                )
                DownloadState.FAILED -> listOf(
                    SheetAction("Réessayer", Icons.Filled.Refresh) { scans.retry(chapter.id) },
                    SheetAction("Supprimer", Icons.Filled.Delete) { scans.remove(chapter.id) },
                )
                else -> listOf(SheetAction("Annuler le téléchargement", Icons.Filled.Close) { scans.remove(chapter.id) })
            },
            onDismiss = { chapterSheetFor = null },
        )
    }
    deleteScan?.let { list ->
        val first = list.first()
        ActionSheet(
            title = "Supprimer ${first.scanName} ?",
            subtitle = "${list.size} chapitre${if (list.size > 1) "s" else ""} · ${formatBytes(list.sumOf { it.bytes })}",
            actions = listOf(
                SheetAction("Supprimer", Icons.Filled.Delete) {
                    Services.scanDownloads.removeAll { it.slug == first.slug && it.scanPath == first.scanPath }
                },
                SheetAction("Annuler", Icons.Filled.Close) {},
            ),
            onDismiss = { deleteScan = null },
        )
    }
    deleteSeason?.let { episodes ->
        val info = episodes.first().info
        ActionSheet(
            title = "Supprimer ${info.seasonName} ?",
            subtitle = "${episodes.size} épisode${if (episodes.size > 1) "s" else ""} · ${formatBytes(episodes.sumOf { it.bytes })}",
            actions = listOf(
                SheetAction("Supprimer", Icons.Filled.Delete) {
                    Services.downloads.removeAll { it.slug == info.slug && it.seasonPath == info.seasonPath }
                },
                SheetAction("Annuler", Icons.Filled.Close) {},
            ),
            onDismiss = { deleteSeason = null },
        )
    }
}

/** A season's or a scan panel's title, its size and its delete button. */
@Composable
private fun SectionHeader(title: String, subtitle: String, onDelete: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        }
        PillButton("Supprimer", onClick = onDelete, icon = Icons.Filled.Delete)
    }
}

@Composable
private fun ChapterRow(chapter: ScanChapterDownload, onClick: () -> Unit, onLongClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val background by animateColorAsState(if (focused) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.05f), label = "chapter")
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(background)
            .border(2.dp, if (focused) Color.White else Color.Transparent, shape)
            .cardClick(interaction, onClick, onLongClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SamaIcon(if (chapter.state == DownloadState.DONE) Icons.Filled.PlayArrow else DownloadIcon, Color.White, size = 22.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(chapter.chapterLabel, style = MaterialTheme.typography.titleMedium, maxLines = 1)
            Text(
                chapterStatus(chapter),
                style = MaterialTheme.typography.bodySmall,
                color = if (chapter.state == DownloadState.FAILED) Accent else TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (chapter.state == DownloadState.DOWNLOADING) {
                Spacer(Modifier.height(6.dp))
                ProgressStrip(chapter.percent / 100f, Modifier.fillMaxWidth(0.6f), height = 3.dp)
            }
        }
    }
}

private fun chapterStatus(chapter: ScanChapterDownload): String = when (chapter.state) {
    DownloadState.DONE -> "Téléchargé · ${chapter.pageCount} pages · ${formatBytes(chapter.bytes)}"
    DownloadState.DOWNLOADING -> "Téléchargement · page ${chapter.pagesDone} / ${chapter.pageCount}"
    DownloadState.FAILED -> "Échec : ${chapter.error ?: "erreur inconnue"}"
    else -> "En attente"
}

/** Resume where it was left, unless it was finished. */
private fun playRequest(item: DownloadItem, history: List<WatchEntry>): PlayRequest {
    val info = item.info
    val progress = history.find { it.slug == info.slug && it.seasonPath == info.seasonPath && it.episodeIndex == info.episodeIndex }
    val resumeAt = progress?.takeIf { it.watched && !it.finished }?.positionSec ?: 0.0
    return PlayRequest(info.slug, info.title, info.imageUrl, info.seasonName, info.seasonPath, info.episodeIndex, resumeAt)
}

/** The show's large artwork (as on the player's loading screen). */
private fun showArtwork(slug: String) = "https://raw.githubusercontent.com/Anime-Sama/IMG/img/contenu/$slug.jpg"

/** Seasons in order: "saison1" < "saison2" < … < films, OAV and the rest; VOSTFR before VF. */
private fun seasonOrder(path: String): Int {
    val base = path.substringBefore('/')
    val number = Regex("""saison(\d+)""").matchEntire(base)?.groupValues?.get(1)?.toIntOrNull()
    val vf = if (path.endsWith("/vf")) 1 else 0
    return (number ?: 10_000) * 2 + vf
}

@Composable
private fun DownloadRow(
    item: DownloadItem,
    waitingForNetwork: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val background by animateColorAsState(if (focused) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.05f), label = "row")
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(background)
            .border(2.dp, if (focused) Color.White else Color.Transparent, shape)
            .cardClick(interaction, onClick, onLongClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(140.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(6.dp))
                .background(CardSurface),
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = item.info.imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = if (item.state == DownloadState.DONE) 1f else 0.45f,
                modifier = Modifier.fillMaxSize(),
            )
            if (item.state == DownloadState.DONE) SamaIcon(Icons.Filled.PlayArrow, Color.White, size = 30.dp)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(item.info.episodeLabel, style = MaterialTheme.typography.titleMedium, maxLines = 1)
            Text(
                statusText(item, waitingForNetwork),
                style = MaterialTheme.typography.bodySmall,
                color = if (item.state == DownloadState.FAILED) Accent else TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.state == DownloadState.DOWNLOADING || item.state == DownloadState.QUEUED) {
                Spacer(Modifier.height(8.dp))
                ProgressStrip(item.percent / 100f, Modifier.fillMaxWidth(0.6f), height = 3.dp)
            }
        }
    }
}

/** Settings of the next downloads: quality, Wi-Fi only, deleting what has been watched. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QualityChoice(maxHeight: Int, modifier: Modifier = Modifier) {
    val wifiOnly by Services.downloads.wifiOnly.collectAsStateWithLifecycle()
    val deleteWatched by Services.downloads.deleteWatched.collectAsStateWithLifecycle()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Qualité",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            Downloads.QUALITIES.forEach { height ->
                val size = when (height) {
                    1080 -> "~1 Go"
                    720 -> "~500 Mo"
                    else -> "~200 Mo"
                }
                SelectPill("${height}p · $size", selected = maxHeight == height, onClick = { Services.downloads.setMaxHeight(height) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectPill(
                (if (wifiOnly) "✓ " else "") + "Wi-Fi uniquement",
                selected = wifiOnly,
                onClick = { Services.downloads.setWifiOnly(!wifiOnly) },
            )
            SelectPill(
                (if (deleteWatched) "✓ " else "") + "Supprimer après visionnage",
                selected = deleteWatched,
                onClick = { Services.downloads.setDeleteWatched(!deleteWatched) },
            )
        }
        if (maxHeight == 720) {
            Text(
                "720p quand l'hébergeur le propose, sinon 480p (beaucoup ne proposent que 1080p et 480p).",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
            )
        }
    }
}

/** "En attente du Wi-Fi" or "En attente du réseau", depending on the setting. */
private fun waitingText(): String = if (Services.downloads.wifiOnly.value) "En attente du Wi-Fi" else "En attente du réseau"

private fun statusText(item: DownloadItem, waitingForNetwork: Boolean): String = when (item.state) {
    DownloadState.PREPARING -> "Recherche de la vidéo…"
    DownloadState.WAITING -> if (waitingForNetwork) waitingText() else "En attente"
    DownloadState.QUEUED -> if (waitingForNetwork) waitingText() else "En file d'attente"
    DownloadState.DOWNLOADING -> "Téléchargement · ${item.percent.toInt()} % · ${formatBytes(item.bytes)}"
    DownloadState.DONE -> listOfNotNull("Téléchargé", item.info.height?.let { "${it}p" }, formatBytes(item.bytes)).joinToString(" · ")
    DownloadState.FAILED -> "Échec : ${item.error ?: "erreur inconnue"}"
}

/** Short state for an episode card: "Téléchargé", "45 %"… */
fun badgeText(item: DownloadItem): String = when (item.state) {
    DownloadState.DONE -> "Téléchargé"
    DownloadState.DOWNLOADING -> "${item.percent.toInt()} %"
    DownloadState.FAILED -> "Échec"
    else -> "En attente"
}

/** Asks once for the notification permission (Android 13+), so downloads show their progress while the app is closed. */
@Composable
private fun rememberNotificationAsk(): () -> Unit {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    return remember(permission) {
        {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                runCatching { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }
            }
        }
    }
}

/** Queues episode downloads. */
@Composable
fun rememberDownloadRequester(): (List<DownloadInfo>) -> Unit {
    val context = LocalContext.current
    val ask = rememberNotificationAsk()
    return remember(ask) {
        { infos ->
            ask()
            Services.downloads.request(infos)
            val message = if (infos.size == 1) "Téléchargement ajouté" else "${infos.size} téléchargements ajoutés"
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
}

/** Queues scan chapter downloads ([list]: the panel's chapters, kept for reading offline). */
@Composable
fun rememberScanDownloadRequester(): (List<ScanChapterDownload>, ScanChapters) -> Unit {
    val context = LocalContext.current
    val ask = rememberNotificationAsk()
    return remember(ask) {
        { chapters, list ->
            ask()
            Services.scanDownloads.request(chapters, list)
            val message = if (chapters.size == 1) "Chapitre ajouté aux téléchargements" else "${chapters.size} chapitres ajoutés aux téléchargements"
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
}
