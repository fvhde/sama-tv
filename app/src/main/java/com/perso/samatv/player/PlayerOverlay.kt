package com.perso.samatv.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.perso.samatv.ui.components.Spinner
import com.perso.samatv.ui.theme.Accent

class PlayerUiState {
    var title by mutableStateOf("")
    var subtitle by mutableStateOf("")
    /** Loading screen: the episode's picture (or the show's), "SAISON 1 · EPISODE 12", the episode title. */
    var backdropUrl by mutableStateOf<String?>(null)
    var episodeTag by mutableStateOf("")
    var episodeTitle by mutableStateOf<String?>(null)
    var players by mutableStateOf<List<String>>(emptyList())
    var playerIndex by mutableIntStateOf(0)
    var status by mutableStateOf<String?>("Chargement…")
    var error by mutableStateOf<String?>(null)
    /** Black screen over the WebView while the site page is loading behind it. */
    var hideBackground by mutableStateOf(true)
    var position by mutableDoubleStateOf(0.0)
    var duration by mutableDoubleStateOf(0.0)
    var paused by mutableStateOf(false)
    var controlsVisible by mutableStateOf(false)
    var menuOpen by mutableStateOf(false)
    var hasNext by mutableStateOf(false)
    var hasPrevious by mutableStateOf(false)
    /** True when the native player (ExoPlayer) plays the stream; false for the web player fallback. */
    var native by mutableStateOf(false)
    /** Available qualities, highest first, e.g. ["1080p", "720p"]. Native player only. */
    var qualities by mutableStateOf<List<String>>(emptyList())
    /** Index in [qualities], or -1 for automatic. */
    var qualityIndex by mutableIntStateOf(-1)
    /** Quality being played right now, e.g. "720p". */
    var currentQuality by mutableStateOf<String?>(null)
    /** "Passer l'intro" button text while the intro plays, else null. */
    var skipIntroLabel by mutableStateOf<String?>(null)
    var upNextLabel by mutableStateOf<String?>(null)
    var upNextIn by mutableStateOf<Int?>(null)
    var toast by mutableStateOf<String?>(null)
    /** In a picture-in-picture window: only the video, or a spinner while it loads. */
    var pip by mutableStateOf(false)
    var pipAvailable by mutableStateOf(false)
    /** Playing a downloaded episode, from the device. */
    var offline by mutableStateOf(false)
    /** The stream playing now can be downloaded. */
    var canDownload by mutableStateOf(false)
}

interface PlayerActions {
    fun togglePlayPause()
    fun seekBy(seconds: Double)
    fun seekTo(seconds: Double)
    fun toggleControls()
    fun openMenu()
    fun selectQuality(index: Int)
    fun selectPlayer(index: Int)
    fun useWebPlayer()
    fun nextEpisode()
    fun previousEpisode()
    fun skipIntro()
    fun playNextNow()
    fun cancelUpNext()
    fun reload()
    fun tapScreen()
    fun toggleBackground()
    fun quit()
    fun enterPip()
    fun download()
}

@Composable
fun PlayerOverlay(ui: PlayerUiState, actions: PlayerActions) {
    val busy = ui.status != null || ui.error != null
    if (ui.pip) {
        if (busy) {
            Box(Modifier.fillMaxSize().background(Color.Black).padding(10.dp), contentAlignment = Alignment.Center) {
                val error = ui.error
                if (error != null) {
                    Text(error, style = MaterialTheme.typography.bodySmall, color = Color.White, textAlign = TextAlign.Center)
                } else {
                    Spinner(size = 28.dp)
                }
            }
        }
        return
    }
    Box(Modifier.fillMaxSize()) {
        // Fades out over the video once it starts.
        AnimatedVisibility(
            visible = busy && ui.hideBackground,
            enter = fadeIn(tween(250)),
            exit = fadeOut(tween(600)),
        ) {
            LoadingScene(ui)
        }
        // Touch (phones): a tap shows/hides the controls, a double tap on either half seeks.
        // While the page behind is shown on purpose, touches go through to it instead.
        if (!ui.menuOpen && (!busy || ui.hideBackground)) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(busy) {
                        detectTapGestures(
                            onTap = { if (busy) actions.openMenu() else actions.toggleControls() },
                            onDoubleTap = { offset ->
                                if (!busy) actions.seekBy(if (offset.x < size.width / 2) -10.0 else 10.0)
                            },
                        )
                    }
            )
        }
        // "Afficher la page" (debugging a host): a small card over the page instead.
        if (busy && !ui.hideBackground) StatusCard(ui, Modifier.align(Alignment.Center))
        if (!busy && !ui.menuOpen && (ui.controlsVisible || ui.paused)) ControlsBar(ui, actions, Modifier.align(Alignment.BottomCenter))
        ui.toast?.let { Toast(it, Modifier.align(Alignment.TopCenter)) }
        if (ui.upNextIn != null && !ui.menuOpen) {
            UpNextCard(ui, actions, Modifier.align(Alignment.BottomEnd).padding(bottom = if (ui.controlsVisible) 150.dp else 0.dp))
        } else if (ui.skipIntroLabel != null && !ui.menuOpen && !busy) {
            SkipIntroButton(
                ui.skipIntroLabel.orEmpty(),
                actions::skipIntro,
                Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = if (ui.controlsVisible) 190.dp else 56.dp),
            )
        }
        if (ui.menuOpen) PlayerMenu(ui, actions, Modifier.align(Alignment.CenterEnd))
    }
}

/** Netflix-style loading screen: the episode's picture, darkened, with its number and title. */
@Composable
private fun LoadingScene(ui: PlayerUiState) {
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AsyncImage(
            model = ui.backdropUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = 0.55f,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.horizontalGradient(0f to Color.Black, 0.55f to Color.Black.copy(alpha = 0.6f), 1f to Color.Transparent))
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black)))
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .padding(start = 48.dp, bottom = 44.dp, end = 48.dp)
                .fillMaxWidth(0.6f),
        ) {
            Text(ui.title, style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.8f))
            Text(ui.episodeTag, style = MaterialTheme.typography.labelLarge, color = Accent, letterSpacing = 2.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                ui.episodeTitle ?: ui.subtitle.substringAfterLast(" · "),
                style = MaterialTheme.typography.displaySmall,
                color = Color.White,
                maxLines = 2,
            )
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (ui.error == null) {
                    Spinner(size = 22.dp)
                    Spacer(Modifier.width(12.dp))
                }
                Text(
                    ui.error ?: ui.status.orEmpty(),
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (ui.error != null) Accent else Color.White.copy(alpha = 0.75f),
                )
            }
            ui.players.getOrNull(ui.playerIndex)?.let {
                Text("Lecteur : $it · ▼ menu", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.4f))
            }
        }
    }
}

@Composable
private fun StatusCard(ui: PlayerUiState, modifier: Modifier) {
    Column(
        modifier
            .width(560.dp)
            .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(16.dp))
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(ui.title, style = MaterialTheme.typography.headlineSmall, color = Color.White, textAlign = TextAlign.Center)
        Text(ui.subtitle, style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = 0.7f))
        Spacer(Modifier.height(20.dp))
        Text(
            ui.error ?: ui.status.orEmpty(),
            style = MaterialTheme.typography.titleMedium,
            color = if (ui.error != null) Accent else Color.White,
            textAlign = TextAlign.Center,
        )
        ui.players.getOrNull(ui.playerIndex)?.let {
            Spacer(Modifier.height(8.dp))
            Text("Lecteur : $it", style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.6f))
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "▼ menu (changer de lecteur) · OK = cliquer au centre",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.45f),
        )
    }
}

@Composable
private fun ControlsBar(ui: PlayerUiState, actions: PlayerActions, modifier: Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.9f))))
            .padding(horizontal = 48.dp, vertical = 24.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Text(ui.title, style = MaterialTheme.typography.titleLarge, color = Color.White)
                Text(ui.subtitle, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.7f))
            }
            val quality = ui.currentQuality?.let { if (ui.qualityIndex < 0) "Auto · $it" else it }
            Text(
                listOfNotNull(quality, if (ui.native) null else "lecteur web").joinToString(" · "),
                style = MaterialTheme.typography.labelLarge,
                color = Color.White.copy(alpha = 0.7f),
            )
        }
        Spacer(Modifier.height(10.dp))
        SeekBar(ui.position, ui.duration, actions::seekTo, Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth()) {
            Text(formatTime(ui.position), color = Color.White, style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.weight(1f))
            Text(formatTime(ui.duration), color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.labelLarge)
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            TouchButton("⏪ 10 s") { actions.seekBy(-10.0) }
            TouchButton(if (ui.paused) "▶" else "❚❚", onClick = actions::togglePlayPause)
            TouchButton("10 s ⏩") { actions.seekBy(10.0) }
            if (ui.hasNext) TouchButton("Suivant ⏭", onClick = actions::nextEpisode)
            TouchButton("☰ Menu", onClick = actions::openMenu)
            Spacer(Modifier.weight(1f))
            Text(
                "◀ ▶ reculer / avancer · OK pause · ▼ menu & qualité",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.45f),
            )
        }
    }
}

/** Progress bar with a cursor; tap or drag it to jump (the remote uses ◀ ▶). */
@Composable
private fun SeekBar(position: Double, duration: Double, onSeek: (Double) -> Unit, modifier: Modifier) {
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val fraction = (dragFraction ?: if (duration > 0) (position / duration).toFloat() else 0f).coerceIn(0f, 1f)
    BoxWithConstraints(
        modifier
            .height(30.dp)
            .pointerInput(duration) {
                detectTapGestures { offset ->
                    if (duration > 0) onSeek(duration * (offset.x / size.width).coerceIn(0f, 1f))
                }
            }
            .pointerInput(duration) {
                detectHorizontalDragGestures(
                    onDragStart = { offset -> dragFraction = (offset.x / size.width).coerceIn(0f, 1f) },
                    onHorizontalDrag = { change, _ -> dragFraction = (change.position.x / size.width).coerceIn(0f, 1f) },
                    onDragEnd = {
                        dragFraction?.let { if (duration > 0) onSeek(duration * it) }
                        dragFraction = null
                    },
                    onDragCancel = { dragFraction = null },
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().height(5.dp).background(Color.White.copy(alpha = 0.25f), RoundedCornerShape(50))) {
            Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Accent, RoundedCornerShape(50)))
        }
        Box(
            Modifier
                .offset(x = maxWidth * fraction - 8.dp)
                .size(16.dp)
                .background(Color.White, CircleShape)
        )
        dragFraction?.let {
            Text(
                formatTime(duration * it),
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.offset(x = (maxWidth * it - 24.dp).coerceAtLeast(0.dp), y = (-26).dp),
            )
        }
    }
}

/** Netflix-style "Passer l'intro": already highlighted, OK on the remote presses it. */
@Composable
private fun SkipIntroButton(label: String, onClick: () -> Unit, modifier: Modifier) {
    Text(
        "$label  ⏭",
        style = MaterialTheme.typography.titleMedium,
        color = Color.Black,
        modifier = modifier
            .background(Color.White, RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 12.dp),
    )
}

/** "Épisode suivant" popup during the end credits, with a countdown bar. */
@Composable
private fun UpNextCard(ui: PlayerUiState, actions: PlayerActions, modifier: Modifier) {
    val countdown = ui.upNextIn ?: 0
    Column(
        modifier
            .padding(32.dp)
            .width(360.dp)
            .background(Color.Black.copy(alpha = 0.88f), RoundedCornerShape(14.dp))
            .padding(20.dp),
    ) {
        Text("ÉPISODE SUIVANT", style = MaterialTheme.typography.labelLarge, color = Accent)
        Text(ui.upNextLabel.orEmpty(), style = MaterialTheme.typography.titleLarge, color = Color.White, maxLines = 1)
        Spacer(Modifier.height(12.dp))
        // Fills up as the countdown runs out.
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(Color.White.copy(alpha = 0.25f))
                .clickable(onClick = actions::playNextNow)
        ) {
            Box(
                Modifier
                    .fillMaxWidth(1f - countdown / UP_NEXT_MAX.toFloat())
                    .height(44.dp)
                    .background(Color.White)
            )
            Text(
                "▶  Épisode suivant · $countdown s",
                style = MaterialTheme.typography.titleMedium,
                color = Color.Black,
                modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 16.dp, vertical = 11.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "Regarder le générique",
            style = MaterialTheme.typography.titleSmall,
            color = Color.White.copy(alpha = 0.8f),
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable(onClick = actions::cancelUpNext)
                .padding(vertical = 6.dp),
        )
        Text("OK : lancer · Retour : regarder le générique", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.45f))
    }
}

/** Length of the "next episode" countdown, in seconds. */
const val UP_NEXT_MAX = 10

@Composable
private fun Toast(text: String, modifier: Modifier) {
    Text(
        text,
        color = Color.White,
        style = MaterialTheme.typography.titleMedium,
        modifier = modifier
            .padding(top = 28.dp)
            .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(50))
            .padding(horizontal = 22.dp, vertical = 10.dp),
    )
}

/** Touch-only control: the remote drives the player through PlayerActivity.dispatchKeyEvent. */
@Composable
private fun TouchButton(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = Color.White,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier
            .background(Color.White.copy(alpha = 0.14f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** A menu row: a section title when [onClick] is null. */
private class MenuEntry(val label: String, val onClick: (() -> Unit)? = null)

@Composable
private fun PlayerMenu(ui: PlayerUiState, actions: PlayerActions, modifier: Modifier) {
    val entries = buildList {
        if (ui.native && ui.qualities.isNotEmpty()) {
            add(MenuEntry("Qualité"))
            val auto = "Auto" + (ui.currentQuality?.takeIf { ui.qualityIndex < 0 }?.let { " ($it)" } ?: "")
            add(MenuEntry((if (ui.qualityIndex < 0) "● " else "○ ") + auto) { actions.selectQuality(-1) })
            ui.qualities.forEachIndexed { i, q ->
                add(MenuEntry((if (i == ui.qualityIndex) "● " else "○ ") + q) { actions.selectQuality(i) })
            }
        }
        if (!ui.offline) {
            add(MenuEntry("Lecteurs"))
            ui.players.forEachIndexed { i, name ->
                add(MenuEntry((if (i == ui.playerIndex) "● " else "○ ") + name) { actions.selectPlayer(i) })
            }
        }
        add(MenuEntry(if (ui.offline) "Lecture · épisode téléchargé" else "Lecture"))
        if (ui.hasNext) add(MenuEntry("Épisode suivant", actions::nextEpisode))
        if (ui.hasPrevious) add(MenuEntry("Épisode précédent", actions::previousEpisode))
        if (ui.pipAvailable) add(MenuEntry("Image dans l'image", actions::enterPip))
        if (ui.canDownload) add(MenuEntry("Télécharger l'épisode", actions::download))
        add(MenuEntry("Recharger", actions::reload))
        if (ui.offline) {
            // Nothing to switch to: the video is on the device.
        } else if (ui.native) {
            add(MenuEntry("Lecteur web (secours)", actions::useWebPlayer))
        } else {
            add(MenuEntry("Cliquer au centre", actions::tapScreen))
            add(MenuEntry(if (ui.hideBackground) "Afficher la page" else "Masquer la page", actions::toggleBackground))
        }
        add(MenuEntry("Quitter", actions::quit))
    }
    val firstAction = entries.indexOfFirst { it.onClick != null }
    val firstItem = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstItem.requestFocus() } }

    LazyColumn(
        modifier
            .fillMaxHeight()
            .width(380.dp)
            .background(Color(0xF00E0E12))
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Spacer(Modifier.height(16.dp)) }
        itemsIndexed(entries) { i, entry ->
            val onClick = entry.onClick
            if (onClick == null) {
                Text(
                    entry.label,
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White.copy(alpha = 0.6f),
                    modifier = Modifier.padding(top = 10.dp),
                )
            } else {
                MenuItem(
                    entry.label,
                    onClick = onClick,
                    modifier = if (i == firstAction) Modifier.focusRequester(firstItem) else Modifier,
                )
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun MenuItem(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Text(
        label,
        style = MaterialTheme.typography.titleMedium,
        color = if (focused) Color.White else Color.White.copy(alpha = 0.85f),
        maxLines = 1,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (focused) Accent else Color.White.copy(alpha = 0.08f))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

internal fun formatTime(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
