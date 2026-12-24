package com.perso.samatv.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.perso.samatv.ui.components.DownloadBadge
import com.perso.samatv.ui.components.DownloadIcon
import com.perso.samatv.ui.components.PillButton
import com.perso.samatv.ui.components.SamaIcon
import com.perso.samatv.ui.components.SelectPill
import com.perso.samatv.ui.theme.Accent
import com.perso.samatv.ui.theme.CardSurface
import com.perso.samatv.ui.theme.TextSecondary
import kotlinx.coroutines.launch

/** An episode or a chapter offered by [DownloadPicker]. */
internal class PickerItem(
    val title: String,
    /** Under the title: "Episode 12", "Vu", "18 pages"… */
    val subtitle: String?,
    /** For the range buttons: "12". */
    val number: String,
    /** Its download's state when it already has one. */
    val download: String?,
    /** False when it is already downloaded, or on its way. */
    val selectable: Boolean,
)

/** Tick the episodes or chapters to download. Opens on [startIndex], the next one to watch or read. */
@Composable
internal fun DownloadPicker(
    title: String,
    subtitle: String,
    items: List<PickerItem>,
    startIndex: Int,
    onConfirm: (indices: List<Int>) -> Unit,
    onDismiss: () -> Unit,
) {
    var ticked by remember { mutableStateOf(emptySet<Int>()) }
    // One of them may have been queued from elsewhere meanwhile.
    val selection = ticked.filter { items.getOrNull(it)?.selectable == true }.sorted()
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = startIndex.coerceIn(0, maxOf(items.lastIndex, 0)))
    val scope = rememberCoroutineScope()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .padding(16.dp)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .background(CardSurface, RoundedCornerShape(16.dp))
                .padding(vertical = 18.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, modifier = Modifier.padding(horizontal = 20.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            Spacer(Modifier.height(8.dp))
            if (items.size > PICKER_RANGE_THRESHOLD) {
                val ranges = remember(items.size) { items.indices.chunked(PICKER_RANGE_SIZE) }
                val current by remember { derivedStateOf { listState.firstVisibleItemIndex / PICKER_RANGE_SIZE } }
                LazyRow(
                    state = rememberLazyListState(initialFirstVisibleItemIndex = current),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(ranges) { r, indices ->
                        SelectPill(
                            "${items[indices.first()].number}–${items[indices.last()].number}",
                            selected = r == current,
                            onClick = { scope.launch { listState.scrollToItem(indices.first()) } },
                        )
                    }
                }
            }
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                items(items.size) { i ->
                    PickerRow(items[i], checked = i in ticked) { ticked = if (i in ticked) ticked - i else ticked + i }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
            ) {
                PillButton("Annuler", onDismiss)
                if (selection.isNotEmpty()) {
                    PillButton(
                        "Télécharger (${selection.size})",
                        onClick = {
                            onDismiss()
                            onConfirm(selection)
                        },
                        icon = DownloadIcon,
                        primary = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun PickerRow(item: PickerItem, checked: Boolean, onToggle: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val on = checked && item.selectable
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = if (focused) 0.16f else if (on) 0.08f else 0f))
            .clickable(interactionSource = interaction, indication = null, enabled = item.selectable, onClick = onToggle)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val shape = RoundedCornerShape(5.dp)
        Box(
            Modifier
                .size(24.dp)
                .clip(shape)
                .background(if (on) Accent else Color.Transparent)
                .border(2.dp, if (on) Accent else Color.White.copy(alpha = if (item.selectable) 0.5f else 0.15f), shape),
            contentAlignment = Alignment.Center,
        ) {
            if (on) SamaIcon(Icons.Filled.Check, Color.White, size = 18.dp)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.title,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White.copy(alpha = if (item.selectable) 1f else 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.subtitle != null) Text(item.subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 1)
        }
        if (item.download != null) DownloadBadge(item.download)
    }
}

private const val PICKER_RANGE_THRESHOLD = 30
private const val PICKER_RANGE_SIZE = 25
