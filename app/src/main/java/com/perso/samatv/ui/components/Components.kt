package com.perso.samatv.ui.components

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.perso.samatv.ui.theme.Accent
import com.perso.samatv.ui.theme.CardSurface
import com.perso.samatv.ui.theme.TextSecondary

/** Loading / failure state shared by the screens. */
sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Ready<T>(val value: T) : Load<T>
    data class Failed(val message: String) : Load<Nothing>
}

/** Side margin of the screens: tighter on a phone held upright. */
val ScreenPadding: Dp
    @Composable @ReadOnlyComposable get() = if (LocalConfiguration.current.screenWidthDp < 600) 20.dp else 40.dp

/** A phone or a tablet held upright. */
@Composable
@ReadOnlyComposable
fun isPortrait(): Boolean = LocalConfiguration.current.let { it.screenHeightDp > it.screenWidthDp }

/** Phone-wide screen (a phone upright): fewer things side by side. */
@Composable
@ReadOnlyComposable
fun isNarrow(): Boolean = LocalConfiguration.current.screenWidthDp < 600

/** Card width so that about [perRow] cards fit across the screen (fewer, bigger ones upright). */
@Composable
fun cardWidth(perRow: Float): Dp {
    val config = LocalConfiguration.current
    val perScreen = if (config.screenHeightDp > config.screenWidthDp) (perRow / 1.8f).coerceAtLeast(1.6f) else perRow
    return (config.screenWidthDp / perScreen).dp
}

/** Phones in landscape are much shorter than a TV screen. */
@Composable
fun isCompactHeight(): Boolean = LocalConfiguration.current.screenHeightDp < 500
private val CardShape = RoundedCornerShape(8.dp)

/*
 * Every control below is built on foundation's clickable(): it takes D-pad focus and OK on a TV,
 * and taps on a phone. Focus shows as a zoom plus a white outline (cards) or an orange fill (buttons).
 */

/** Zoom factor for a focused / pressed element. */
@Composable
internal fun focusScale(focused: Boolean, pressed: Boolean, focusedScale: Float): Float {
    val scale by animateFloatAsState(
        targetValue = when {
            pressed -> 0.96f
            focused -> focusedScale
            else -> 1f
        },
        animationSpec = FocusZoomMotion,
        label = "focusScale",
    )
    return scale
}

/**
 * Click, plus long press for [onLongClick]: a long tap on a phone, or OK held on the remote.
 * Compose 1.7 has no long press for keys, so OK is handled here: click on release, menu when held.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.cardClick(interaction: MutableInteractionSource, onClick: () -> Unit, onLongClick: (() -> Unit)?): Modifier {
    if (onLongClick == null) return clickable(interactionSource = interaction, indication = null, onClick = onClick)
    val key = remember { KeyPress() }
    return this
        .onPreviewKeyEvent { event ->
            if (event.key != Key.DirectionCenter && event.key != Key.Enter && event.key != Key.NumPadEnter) {
                return@onPreviewKeyEvent false
            }
            when (event.type) {
                KeyEventType.KeyDown -> {
                    if (event.nativeKeyEvent.repeatCount == 0) {
                        key.down = true
                        key.long = false
                    } else if (key.down && !key.long) {
                        key.long = true
                        onLongClick()
                    }
                }
                KeyEventType.KeyUp -> {
                    if (key.down && !key.long) onClick()
                    key.down = false
                }
            }
            true
        }
        .combinedClickable(interactionSource = interaction, indication = null, onLongClick = onLongClick, onClick = onClick)
}

private class KeyPress {
    var down = false
    var long = false
}

/** White outline and soft shadow fading in around focused artwork. */
@Composable
private fun Modifier.focusFrame(focused: Boolean, scale: Float): Modifier {
    val outline by animateFloatAsState(if (focused) 1f else 0f, FocusFadeMotion, label = "outline")
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .shadow(elevation = (18 * outline).dp, shape = CardShape, clip = false)
        .clip(CardShape)
        .background(CardSurface)
        .border(3.dp, Color.White.copy(alpha = outline), CardShape)
}

/** Material's "download" arrow (not in the core icon set). */
val DownloadIcon: ImageVector by lazy {
    ImageVector.Builder("Download", 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes("M5,20h14v-2H5v2zM19,9h-4V3H9v6H5l7,7 7,-7z"), fill = SolidColor(Color.White))
        .build()
}

@Composable
fun SamaIcon(icon: ImageVector, tint: Color, modifier: Modifier = Modifier, size: Dp = 22.dp) {
    Image(
        painter = rememberVectorPainter(icon),
        contentDescription = null,
        colorFilter = ColorFilter.tint(tint),
        modifier = modifier.size(size),
    )
}

@Composable
fun Logo(modifier: Modifier = Modifier, fontSize: Int = 26) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text("SAMA", style = MaterialTheme.typography.headlineMedium, fontSize = fontSize.sp, color = Accent)
        Text("TV", style = MaterialTheme.typography.headlineMedium, fontSize = fontSize.sp, color = Color.White)
    }
}

/** Netflix-style button: white when primary, translucent otherwise, orange when focused. */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    primary: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val background by animateColorAsState(
        when {
            focused -> Accent
            primary -> Color.White
            else -> Color.White.copy(alpha = 0.2f)
        },
        FocusColorMotion,
        label = "buttonBackground",
    )
    val content by animateColorAsState(if (primary && !focused) Color.Black else Color.White, FocusColorMotion, label = "buttonContent")
    val scale = focusScale(focused, pressed, 1.06f)
    Row(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(6.dp))
            .background(background)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            // An icon-only button is narrower.
            .padding(horizontal = if (text.isEmpty()) 14.dp else 22.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) SamaIcon(icon, content)
        // Icon-only button when there is no text.
        if (text.isNotEmpty()) {
            if (icon != null) Spacer(Modifier.width(8.dp))
            Text(text, style = MaterialTheme.typography.titleMedium, color = content, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A tab / toggle: white when selected, outlined in orange when focused. */
@Composable
fun SelectPill(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val shape = RoundedCornerShape(50)
    val scale = focusScale(focused, pressed, 1.08f)
    val background by animateColorAsState(
        when {
            selected -> Color.White
            focused -> Color.White.copy(alpha = 0.3f)
            else -> Color.White.copy(alpha = 0.1f)
        },
        FocusColorMotion,
        label = "pillBackground",
    )
    val outline by animateFloatAsState(if (focused) 1f else 0f, FocusFadeMotion, label = "pillOutline")
    val textColor by animateColorAsState(if (selected) Color.Black else Color.White, FocusColorMotion, label = "pillText")
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = textColor,
        maxLines = 1,
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .background(background)
            .border(2.dp, Accent.copy(alpha = outline), shape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 9.dp),
    )
}

/** Small label on top of artwork: "VF", "VOSTFR", "NOUVEAU"… */
@Composable
fun Badge(text: String, modifier: Modifier = Modifier, color: Color = Color.Black.copy(alpha = 0.72f)) {
    Text(
        text,
        fontSize = 10.sp,
        style = MaterialTheme.typography.labelSmall,
        color = Color.White,
        modifier = modifier
            .background(color, RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/**
 * Landscape artwork with the title underneath (Crunchyroll), zooming with a white outline when
 * focused (Netflix). Optional progress bar for "Reprendre".
 */
@Composable
fun MediaCard(
    title: String,
    imageUrl: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    progress: Float? = null,
    badges: List<String> = emptyList(),
    onLongClick: (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale = focusScale(focused, pressed, 1.08f)
    Column(modifier.cardClick(interaction, onClick, onLongClick)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .focusFrame(focused, scale)
        ) {
            AsyncImage(
                model = imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (badges.isNotEmpty()) {
                Row(Modifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    badges.forEach { Badge(it) }
                }
            }
            if (progress != null) {
                if (focused) PlayCircle(Modifier.align(Alignment.Center))
                ProgressStrip(progress, Modifier.align(Alignment.BottomStart).fillMaxWidth())
            }
        }
        Spacer(Modifier.height(8.dp))
        val titleColor by animateColorAsState(if (focused) Color.White else Color.White.copy(alpha = 0.75f), FocusColorMotion, label = "title")
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = titleColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Episode thumbnail with its number, progress and "watched" state. */
@Composable
fun EpisodeCard(
    number: String,
    label: String,
    imageUrl: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    status: String? = null,
    progress: Float? = null,
    watched: Boolean = false,
    /** Darken the picture: when it is the show's backdrop rather than the episode's own. */
    dimmed: Boolean = true,
    /** Download state, top left: "Téléchargé", "45 %"… */
    download: String? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale = focusScale(focused, pressed, 1.08f)
    Column(modifier.cardClick(interaction, onClick, onLongClick)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .focusFrame(focused, scale)
        ) {
            AsyncImage(
                model = imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = when {
                    watched -> if (dimmed) 0.25f else 0.5f
                    else -> if (dimmed) 0.45f else 1f
                },
                modifier = Modifier.fillMaxSize(),
            )
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.7f))))
            Text(
                number,
                style = MaterialTheme.typography.headlineLarge,
                color = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 6.dp),
            )
            if (watched) Badge("VU", Modifier.align(Alignment.TopEnd).padding(6.dp), color = Accent)
            if (download != null) DownloadBadge(download, Modifier.align(Alignment.TopStart).padding(6.dp))
            if (focused) PlayCircle(Modifier.align(Alignment.Center))
            if (progress != null && progress > 0f && !watched) {
                ProgressStrip(progress, Modifier.align(Alignment.BottomStart).fillMaxWidth())
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (status != null) Text(status, style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 1)
    }
}

/** An episode as a list row (phones and tablets upright): picture on the left, title and state on the right. */
@Composable
fun EpisodeListItem(
    number: String,
    title: String,
    subtitle: String?,
    imageUrl: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    status: String? = null,
    progress: Float? = null,
    watched: Boolean = false,
    dimmed: Boolean = true,
    download: String? = null,
    /** The episode's summary, under the title. */
    description: String? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) Color.White.copy(alpha = 0.12f) else Color.Transparent)
            .cardClick(interaction, onClick, onLongClick)
            .padding(6.dp),
        verticalAlignment = if (description != null) Alignment.Top else Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .fillMaxWidth(0.42f)
                .aspectRatio(16f / 9f)
                .clip(CardShape)
                .background(CardSurface)
        ) {
            AsyncImage(
                model = imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = when {
                    watched -> if (dimmed) 0.25f else 0.5f
                    else -> if (dimmed) 0.45f else 1f
                },
                modifier = Modifier.fillMaxSize(),
            )
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.7f))))
            Text(
                number,
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 4.dp),
            )
            if (watched) Badge("VU", Modifier.align(Alignment.TopEnd).padding(5.dp), color = Accent)
            if (download != null) DownloadBadge(download, Modifier.align(Alignment.TopStart).padding(5.dp))
            if (progress != null && progress > 0f && !watched) {
                ProgressStrip(progress, Modifier.align(Alignment.BottomStart).fillMaxWidth())
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 1)
            if (status != null) Text(status, style = MaterialTheme.typography.bodySmall, color = Accent, maxLines = 1)
            if (description != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.75f),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** A scan chapter as a list row: its number in a tile, its name and where reading stopped. */
@Composable
fun ChapterListItem(
    number: String,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    status: String? = null,
    progress: Float? = null,
    read: Boolean = false,
    download: String? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.04f))
            .cardClick(interaction, onClick, onLongClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(if (read) Accent.copy(alpha = 0.35f) else CardSurface),
            contentAlignment = Alignment.Center,
        ) {
            Text(number, style = MaterialTheme.typography.titleSmall, color = Color.White, maxLines = 1)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (status != null) Text(status, style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 1)
            if (progress != null && progress > 0f && !read) {
                Spacer(Modifier.height(6.dp))
                ProgressStrip(progress, Modifier.fillMaxWidth(0.5f), height = 3.dp)
            }
        }
        if (download != null) DownloadBadge(download)
    }
}

@Composable
fun DownloadBadge(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SamaIcon(DownloadIcon, Color.White, size = 12.dp)
        Spacer(Modifier.width(3.dp))
        Text(text, fontSize = 10.sp, style = MaterialTheme.typography.labelSmall, color = Color.White)
    }
}

@Composable
private fun PlayCircle(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(44.dp)
            .background(Color.Black.copy(alpha = 0.6f), CircleShape)
            .border(2.dp, Color.White, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        SamaIcon(Icons.Filled.PlayArrow, Color.White, size = 26.dp)
    }
}

@Composable
fun ProgressStrip(fraction: Float, modifier: Modifier = Modifier, height: Dp = 4.dp) {
    Box(modifier.height(height).background(Color.White.copy(alpha = 0.3f))) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .background(Accent)
        )
    }
}

/** A titled, horizontally scrolling row of cards. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun <T> ContentRow(
    title: String,
    items: List<T>,
    modifier: Modifier = Modifier,
    cardWidth: Dp = cardWidth(4.3f),
    card: @Composable (item: T, modifier: Modifier) -> Unit,
) {
    Column(modifier) {
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(start = ScreenPadding, bottom = 4.dp),
        )
        SmoothRowScroll {
            LazyRow(
                contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.focusRestorer(),
            ) {
                items(items) { card(it, Modifier.width(cardWidth)) }
            }
        }
    }
}

@Composable
fun Spinner(modifier: Modifier = Modifier, size: Dp = 42.dp) {
    val transition = rememberInfiniteTransition(label = "spinner")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
        label = "angle",
    )
    Canvas(modifier.size(size).graphicsLayer { rotationZ = angle }) {
        drawArc(
            color = Accent,
            startAngle = 0f,
            sweepAngle = 270f,
            useCenter = false,
            style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

@Composable
fun LoadingScreen(message: String? = null) {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Logo(fontSize = 40)
        Spacer(Modifier.height(28.dp))
        Spinner()
        if (message != null) {
            Spacer(Modifier.height(16.dp))
            Text(message, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
    }
}

@Composable
fun CenterMessage(
    text: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxSize().padding(ScreenPadding),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Logo(fontSize = 32)
        Spacer(Modifier.height(20.dp))
        Text(text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, color = TextSecondary)
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (actionLabel != null && onAction != null) PillButton(actionLabel, onAction, primary = true)
            if (secondaryLabel != null && onSecondary != null) PillButton(secondaryLabel, onSecondary, icon = DownloadIcon)
        }
    }
}

/** One action of an [ActionSheet]. */
class SheetAction(val label: String, val icon: ImageVector? = null, val run: () -> Unit)

/**
 * Small menu over the screen (long press on a card). Back closes it.
 *
 * It opens while OK is still held: the rest of that press (its repeats, then its release) arrives
 * here and would click the first action, so a key press older than the sheet is ignored.
 */
@Composable
fun ActionSheet(title: String, subtitle: String?, actions: List<SheetAction>, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        val first = remember { FocusRequester() }
        val openedAt = remember { SystemClock.uptimeMillis() }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        Column(
            Modifier
                .onPreviewKeyEvent { it.nativeKeyEvent.downTime <= openedAt }
                .width(440.dp)
                .background(CardSurface, RoundedCornerShape(16.dp))
                // A phone in landscape is too short for the longest menus.
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = TextSecondary, maxLines = 1)
            Spacer(Modifier.height(6.dp))
            actions.forEachIndexed { i, action ->
                ActionRow(
                    action,
                    onClick = {
                        onDismiss()
                        action.run()
                    },
                    modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                )
            }
        }
    }
}

@Composable
private fun ActionRow(action: SheetAction, onClick: () -> Unit, modifier: Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val background by animateColorAsState(if (focused) Accent else Color.White.copy(alpha = 0.07f), FocusColorMotion, label = "action")
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (action.icon != null) {
            SamaIcon(action.icon, Color.White, size = 20.dp)
            Spacer(Modifier.width(12.dp))
        }
        Text(action.label, style = MaterialTheme.typography.titleMedium, color = Color.White)
    }
}
