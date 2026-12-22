package com.perso.samatv.ui.sync

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.perso.samatv.Services
import com.perso.samatv.data.sync.Peer
import com.perso.samatv.ui.components.Logo
import com.perso.samatv.ui.components.isNarrow
import com.perso.samatv.ui.components.PillButton
import com.perso.samatv.ui.components.ScreenPadding
import com.perso.samatv.ui.components.leaveWithDpad
import com.perso.samatv.ui.components.isCompactHeight
import com.perso.samatv.ui.components.Spinner
import com.perso.samatv.ui.theme.Accent
import com.perso.samatv.ui.theme.CardSurface
import com.perso.samatv.ui.theme.TextSecondary
import kotlinx.coroutines.launch

private val Green = Color(0xFF4CD07D)

/** Wi-Fi sync: this device's code, pairing with another device, and the devices seen on the network. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SyncScreen() {
    val state by Services.sync.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    fun run(action: suspend () -> Pair<Boolean, String>) {
        if (busy) return
        busy = true
        result = null
        scope.launch {
            result = action()
            busy = false
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = ScreenPadding, vertical = 24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!isNarrow()) {
                Logo()
                Spacer(Modifier.width(24.dp))
            }
            Text("Synchronisation Wi-Fi", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            if (state.syncing) Spinner(size = 26.dp)
        }
        Text(
            state.address?.let { "Cet appareil : $it · « ${Services.sync.deviceName} »" }
                ?: "Pas de Wi-Fi : connectez-vous au même Wi-Fi que l'autre appareil.",
            style = MaterialTheme.typography.bodyMedium,
            color = if (state.address == null) Accent else TextSecondary,
        )
        Spacer(Modifier.height(20.dp))

        // Side by side, or one under the other on a phone upright.
        FlowRow(
            maxItemsInEachRow = if (isNarrow()) 1 else 2,
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Card(Modifier.weight(1f)) {
                Text("CODE DE CET APPAREIL", style = MaterialTheme.typography.labelLarge, color = Accent, letterSpacing = 2.sp)
                Spacer(Modifier.height(10.dp))
                Text(
                    state.code.chunked(4).joinToString("-"),
                    style = if (isCompactHeight()) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.displaySmall,
                    letterSpacing = 4.sp,
                    maxLines = 1,
                    softWrap = false,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    "Sur l'autre appareil (même Wi-Fi), entrez ce code : ils partageront « Reprendre la lecture », Ma liste et la qualité vidéo, dès que les deux applis sont ouvertes.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary,
                )
            }
            Card(Modifier.weight(1f)) {
                Text("ASSOCIER À UN AUTRE APPAREIL", style = MaterialTheme.typography.labelLarge, color = Accent, letterSpacing = 2.sp)
                Spacer(Modifier.height(12.dp))
                Field(
                    value = code,
                    placeholder = "ABCD-EFGH",
                    onValueChange = { code = it.uppercase().take(9) },
                    keyboardType = KeyboardType.Ascii,
                    onDone = { run { Services.sync.join(code) } },
                    textStyle = MaterialTheme.typography.headlineSmall.copy(letterSpacing = 4.sp),
                )
                Spacer(Modifier.height(14.dp))
                PillButton(if (busy) "Association…" else "Associer", onClick = { run { Services.sync.join(code) } }, primary = true)
            }
        }
        result?.let { (ok, message) ->
            Spacer(Modifier.height(14.dp))
            Text(message, style = MaterialTheme.typography.bodyMedium, color = if (ok) Green else Accent)
        }

        Spacer(Modifier.height(24.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Appareils SamaTV sur le Wi-Fi", style = MaterialTheme.typography.titleLarge, modifier = Modifier.align(Alignment.CenterVertically))
            PillButton("Synchroniser maintenant", onClick = { Services.sync.flush() })
        }
        Spacer(Modifier.height(10.dp))
        if (state.peers.isEmpty()) {
            Text(
                "Aucun pour l'instant. Ouvrez SamaTV sur l'autre appareil, connecté au même Wi-Fi.",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
            )
        }
        state.peers.forEach { PeerRow(it) }

        Spacer(Modifier.height(24.dp))
        Text("Appareil introuvable ?", style = MaterialTheme.typography.titleMedium)
        Text(
            "Certaines box bloquent la détection automatique : entrez l'adresse affichée en haut de cet écran sur l'autre appareil.",
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary,
        )
        Spacer(Modifier.height(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Field(
                value = address,
                placeholder = "192.168.1.42",
                onValueChange = { address = it.take(21) },
                keyboardType = KeyboardType.Uri,
                onDone = { run { Services.sync.addByAddress(address) } },
                modifier = Modifier.width(280.dp),
            )
            PillButton("Ajouter", onClick = { run { Services.sync.addByAddress(address) } })
        }
    }
}

@Composable
private fun Card(modifier: Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .background(CardSurface, RoundedCornerShape(14.dp))
            .padding(24.dp)
    ) { content() }
}

@Composable
private fun PeerRow(peer: Peer) {
    val (color, status) = when {
        !peer.reachable -> TextSecondary to "Hors ligne (appli fermée ou autre Wi-Fi)"
        peer.otherCode -> Accent to "Pas associé : entrez son code ci-dessus"
        peer.lastSync > 0 -> Green to "Synchronisé " + if (System.currentTimeMillis() - peer.lastSync < 60_000) "à l'instant"
            else DateUtils.getRelativeTimeSpanString(peer.lastSync).toString().replaceFirstChar { it.lowercase() }
        else -> TextSecondary to "Connexion…"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .background(CardSurface, RoundedCornerShape(10.dp))
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).background(color, CircleShape))
        Spacer(Modifier.width(12.dp))
        Text(peer.name ?: "SamaTV", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.width(12.dp))
        Text(peer.host, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        Spacer(Modifier.weight(1f))
        Text(status, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

@Composable
private fun Field(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = MaterialTheme.typography.titleMedium,
) {
    var focused by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val shape = RoundedCornerShape(10.dp)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = textStyle.copy(color = Color.White),
        cursorBrush = SolidColor(Accent),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            keyboardType = keyboardType,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = {
            keyboard?.hide()
            onDone()
        }),
        modifier = modifier
            .leaveWithDpad()
            .onFocusChanged { focused = it.isFocused }
            .background(Color.White.copy(alpha = if (focused) 0.16f else 0.08f), shape)
            .border(2.dp, if (focused) Accent else Color.Transparent, shape)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Text(placeholder, style = textStyle, color = TextSecondary)
                inner()
            }
        },
    )
}
