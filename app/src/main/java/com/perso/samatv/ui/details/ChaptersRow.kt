package com.perso.samatv.ui.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import com.perso.samatv.Services
import com.perso.samatv.data.ReadEntry
import com.perso.samatv.data.ScanChapters
import com.perso.samatv.download.DownloadState
import com.perso.samatv.download.ScanChapterDownload
import com.perso.samatv.ui.components.ActionSheet
import com.perso.samatv.ui.components.DownloadIcon
import com.perso.samatv.ui.components.ChapterListItem
import com.perso.samatv.ui.components.EpisodeCard
import com.perso.samatv.ui.components.Load
import com.perso.samatv.ui.components.ScreenPadding
import com.perso.samatv.ui.components.SelectPill
import com.perso.samatv.ui.components.SheetAction
import com.perso.samatv.ui.components.SmoothRowScroll
import com.perso.samatv.ui.components.Spinner
import com.perso.samatv.ui.components.cardWidth
import com.perso.samatv.ui.theme.Accent
import com.perso.samatv.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A scan panel's chapters, as cards (like the episodes), with range buttons for long series. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ChaptersRow(
    chapters: Load<ScanChapters?>,
    imageUrl: String,
    readByChapter: Map<Int, ReadEntry>,
    downloads: Map<Int, ScanChapterDownload>,
    startIndex: Int,
    onRead: (index: Int, page: Int) -> Unit,
    onDownload: (index: Int) -> Unit,
    entryFor: (index: Int) -> ReadEntry,
    vertical: Boolean = false,
) {
    val padding = Modifier.padding(horizontal = ScreenPadding)
    var sheetFor by remember { mutableStateOf<Int?>(null) }
    when (chapters) {
        Load.Loading -> Spinner(padding)
        is Load.Failed -> Text(chapters.message, modifier = padding, color = Accent)
        is Load.Ready -> {
            val list = chapters.value
            if (list == null || list.labels.isEmpty()) {
                Text("Aucun chapitre en ligne.", modifier = padding, color = TextSecondary)
                return
            }
            val labels = list.labels
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = startIndex.coerceIn(0, labels.lastIndex))
            val scope = rememberCoroutineScope()
            val cardFocus = remember(list) { mutableMapOf<Int, FocusRequester>() }
            fun focusOf(index: Int) = cardFocus.getOrPut(index) { FocusRequester() }

            sheetFor?.let { index ->
                val entry = readByChapter[index]
                val inProgress = entry != null && !entry.finished
                val download = downloads[index]
                ActionSheet(
                    title = labels[index],
                    subtitle = "${list.pageCount(index)} pages",
                    actions = listOfNotNull(
                        SheetAction(if (inProgress) "Reprendre" else "Lire", Icons.Filled.PlayArrow) {
                            onRead(index, if (inProgress) entry!!.page else 0)
                        },
                        if (inProgress) SheetAction("Lire depuis le début", Icons.Filled.Refresh) { onRead(index, 0) } else null,
                        if (entry?.finished == true) SheetAction("Marquer comme non lu", Icons.Filled.Close) { Services.reading.markUnread(entry) }
                        else SheetAction("Marquer comme lu", Icons.Filled.Check) { Services.reading.markRead(entryFor(index)) },
                        if ((0 until index).any { readByChapter[it]?.finished != true }) {
                            SheetAction("Marquer comme lu jusqu'ici", Icons.Filled.Check) {
                                Services.reading.markReadUpTo((0..index).map(entryFor))
                            }
                        } else null,
                        if (Services.isTv) null else when (download?.state) {
                            null -> SheetAction("Télécharger", DownloadIcon) { onDownload(index) }
                            DownloadState.DONE -> SheetAction("Supprimer le téléchargement", Icons.Filled.Delete) { Services.scanDownloads.remove(download.id) }
                            DownloadState.FAILED -> SheetAction("Réessayer le téléchargement", Icons.Filled.Refresh) { Services.scanDownloads.retry(download.id) }
                            else -> SheetAction("Annuler le téléchargement", Icons.Filled.Close) { Services.scanDownloads.remove(download.id) }
                        },
                    ),
                    onDismiss = { sheetFor = null },
                )
            }

            // Upright (phone, tablet): the list scrolls on its own under the fixed presentation.
            if (vertical) {
                val ranges = remember(labels) { labels.indices.chunked(RANGE_SIZE) }
                val current by remember { derivedStateOf { listState.firstVisibleItemIndex / RANGE_SIZE } }
                Column(Modifier.fillMaxSize()) {
                    if (labels.size > RANGE_THRESHOLD) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            itemsIndexed(ranges) { r, indices ->
                                SelectPill(
                                    "${chapterNumber(labels, indices.first())}–${chapterNumber(labels, indices.last())}",
                                    selected = r == current,
                                    onClick = { scope.launch { listState.scrollToItem(indices.first()) } },
                                )
                            }
                        }
                    }
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(start = ScreenPadding, end = ScreenPadding, top = 6.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        itemsIndexed(labels) { i, label ->
                            val entry = readByChapter[i]
                            ChapterListItem(
                                number = chapterNumber(labels, i),
                                title = label,
                                status = when {
                                    entry == null -> "${list.pageCount(i)} pages"
                                    entry.finished -> "Lu"
                                    else -> "Page ${entry.page + 1} / ${entry.pageCount}"
                                },
                                progress = entry?.progress,
                                read = entry?.finished == true,
                                download = downloads[i]?.let(::scanBadge),
                                onClick = { onRead(i, if (entry != null && !entry.finished) entry.page else 0) },
                                onLongClick = { sheetFor = i },
                            )
                        }
                    }
                }
                return
            }

            if (labels.size > RANGE_THRESHOLD) {
                val ranges = remember(labels) { labels.indices.chunked(RANGE_SIZE) }
                val current by remember { derivedStateOf { (listState.firstVisibleItemIndex + 1) / RANGE_SIZE } }
                SmoothRowScroll {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.focusRestorer(),
                    ) {
                        itemsIndexed(ranges) { r, indices ->
                            SelectPill(
                                "${chapterNumber(labels, indices.first())}–${chapterNumber(labels, indices.last())}",
                                selected = r == current,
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

            SmoothRowScroll {
                LazyRow(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    itemsIndexed(labels) { i, label ->
                        val entry = readByChapter[i]
                        EpisodeCard(
                            number = chapterNumber(labels, i),
                            label = label,
                            imageUrl = imageUrl,
                            dimmed = true,
                            status = when {
                                entry == null -> null
                                entry.finished -> "Lu"
                                else -> "Page ${entry.page + 1} / ${entry.pageCount}"
                            },
                            progress = entry?.progress,
                            watched = entry?.finished == true,
                            download = downloads[i]?.let(::scanBadge),
                            onClick = { onRead(i, if (entry != null && !entry.finished) entry.page else 0) },
                            onLongClick = { sheetFor = i },
                            modifier = Modifier.width(cardWidth(5.5f)).focusRequester(focusOf(i)),
                        )
                    }
                }
            }
        }
    }
}

/** "12" for "Chapitre 12"; the position for a named special. */
internal fun chapterNumber(labels: List<String>, index: Int): String =
    labels[index].removePrefix("Chapitre ").takeIf { it.length <= 5 } ?: "${index + 1}"

internal fun scanBadge(item: ScanChapterDownload): String = when (item.state) {
    DownloadState.DONE -> "Téléchargé"
    DownloadState.DOWNLOADING -> "${item.percent.toInt()} %"
    DownloadState.FAILED -> "Échec"
    else -> "En attente"
}

private const val RANGE_THRESHOLD = 60
private const val RANGE_SIZE = 50
