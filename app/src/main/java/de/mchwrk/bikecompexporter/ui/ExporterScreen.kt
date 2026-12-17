package de.mchwrk.bikecompexporter.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.mchwrk.bikecompexporter.ble.Bsc300Link
import de.mchwrk.bikecompexporter.data.FitFiles
import de.mchwrk.bikecompexporter.design.Mchwrk
import de.mchwrk.bikecompexporter.design.MonoFamily
import de.mchwrk.bikecompexporter.protocol.RideFormat

@Composable
fun ExporterScreen(
    state: UiState,
    snackbarHost: SnackbarHostState,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onPickCandidate: (String) -> Unit,
    onDismissCandidates: () -> Unit,
    onToggle: (Long) -> Unit,
    onSelectNew: () -> Unit,
    onSelectAll: () -> Unit,
    onSelectNone: () -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onPickFolder: () -> Unit,
    onClearFolder: () -> Unit,
    onExport: () -> Unit,
    onCancel: () -> Unit,
    onDismissError: () -> Unit,
    onForgetExported: () -> Unit,
) {
    val ready = state.link is Bsc300Link.State.Ready
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHost) },
        bottomBar = {
            if (ready) ExportBar(state, onExport, onCancel)
        },
    ) { inner ->
        LazyColumn(
            modifier = Modifier.fillMaxWidth().padding(inner),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Header(state.folderLabel, onPickFolder, onClearFolder) }
            item { DeviceCard(state, onConnect, onDisconnect) }
            state.error?.let { msg -> item { ErrorCard(msg, onDismissError) } }
            state.candidates?.let { c -> item { CandidatesCard(c, state.busy == Busy.SCANNING, onPickCandidate, onDismissCandidates) } }
            if (ready) {
                item { RidesHeader(state, onSelectNew, onSelectAll, onSelectNone, onRefresh) }
                if (state.rides.isEmpty() && state.busy != Busy.LISTING) {
                    item { Muted("Keine Fahrten auf dem Gerät gefunden.") }
                }
                items(state.rides, key = { it.ts }) { ride ->
                    RideRow(ride, ride.ts in state.selected, ride.ts in state.exported,
                        enabled = state.busy == Busy.NONE) { onToggle(ride.ts) }
                }
                if (state.busy == Busy.LISTING) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (state.moreAvailable && state.busy == Busy.NONE) {
                    item { OutlinedButton(onClick = onLoadMore, modifier = Modifier.fillMaxWidth()) { Text("Weitere Fahrten laden") } }
                }
                if (state.exported.isNotEmpty()) {
                    item { TextButton(onClick = onForgetExported) { Text("Exportiert-Markierungen zurücksetzen") } }
                }
            }
            item { Footer() }
        }
    }
}

// ---------------------------------------------------------------- Bausteine

@Composable
private fun Header(folderLabel: String?, onPickFolder: () -> Unit, onClearFolder: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<MenuDialog?>(null) }
    Column(Modifier.padding(top = 8.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Text("BikeComp Exporter", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.Menu, "Menü") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("Zielordner") },
                        leadingIcon = { Icon(Icons.Rounded.FolderOpen, null) },
                        onClick = { menu = false; dialog = MenuDialog.FOLDER },
                    )
                    DropdownMenuItem(
                        text = { Text("Version & Hinweise") },
                        leadingIcon = { Icon(Icons.Rounded.Info, null) },
                        onClick = { menu = false; dialog = MenuDialog.VERSION },
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "Fahrten vom iGPSPORT BSC300 als FIT-Dateien sichern.",
            style = MaterialTheme.typography.bodyMedium,
            color = Mchwrk.colors.muted,
        )
    }
    when (dialog) {
        MenuDialog.FOLDER -> FolderDialog(folderLabel, onPickFolder, onClearFolder) { dialog = null }
        MenuDialog.VERSION -> VersionDialog { dialog = null }
        null -> {}
    }
}

private enum class MenuDialog { FOLDER, VERSION }

@Composable
private fun FolderDialog(label: String?, onPick: () -> Unit, onClear: () -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Zielordner") },
        text = {
            Column {
                Text(label ?: FitFiles.DEFAULT_LABEL, style = MaterialTheme.typography.titleSmall, fontFamily = MonoFamily)
                Spacer(Modifier.height(4.dp))
                Muted(if (label == null) "Standardordner im Download-Verzeichnis." else "Selbst gewählter Ordner.")
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onClose(); onPick() }) { Text("Anderen Ordner wählen") }
                    if (label != null) TextButton(onClick = { onClear(); onClose() }) { Text("Standard") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Fertig") } },
    )
}

@Composable
private fun VersionDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?" }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Version $version") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionLabel("Neu in dieser Version")
                Text("• Standardordner Download/BikeComp, frei änderbar im Menü", style = MaterialTheme.typography.bodyMedium)
                Text("• Bei Verbindungsfehler: Auswahl, wenn mehrere BSC300 gekoppelt sind", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(6.dp))
                SectionLabel("Hinweise")
                Muted("Getestet mit BSC300, Firmware V1.62. Das Gerät verbindet sich nur mit einer App gleichzeitig: iGPSPORT-App vorher beenden. Es werden keine Fahrten auf dem Gerät gelöscht.")
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Schließen") } },
    )
}

/** Fläche mit dünnem Rand statt Schatten, wie auf mchwrk.de. */
@Composable
private fun Panel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, Mchwrk.colors.line),
        content = content,
    )
}

@Composable
private fun SectionLabel(text: String) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelSmall, color = Mchwrk.colors.muted)
}

@Composable
private fun Muted(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = Mchwrk.colors.muted)
}

@Composable
private fun StatusDot(color: Color) {
    Box(Modifier.size(10.dp).clip(CircleShape).background(color))
}

@Composable
private fun DeviceCard(state: UiState, onConnect: () -> Unit, onDisconnect: () -> Unit) {
    val ready = state.link as? Bsc300Link.State.Ready
    val working = state.busy == Busy.CONNECTING || state.busy == Busy.SCANNING
    Panel {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(
                    when {
                        ready != null -> Mchwrk.colors.good
                        working -> Mchwrk.colors.warn
                        else -> Mchwrk.colors.line
                    }
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when {
                            ready != null -> ready.name
                            state.busy == Busy.SCANNING -> "Suche Gerät …"
                            state.busy == Busy.CONNECTING -> "Verbinde …"
                            else -> "Kein Gerät verbunden"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    val sub = ready?.let { listOfNotNull(it.address.takeIf { a -> a.isNotEmpty() }, it.firmware).joinToString(" · ") }
                    if (!sub.isNullOrEmpty()) {
                        Text(sub, style = MaterialTheme.typography.bodySmall, color = Mchwrk.colors.muted, fontFamily = MonoFamily)
                    } else if (ready == null && !working) {
                        Text("Gerät einschalten, iGPSPORT-App schließen.", style = MaterialTheme.typography.bodySmall, color = Mchwrk.colors.muted)
                    }
                }
            }
            if (working) {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(14.dp))
            if (ready == null) {
                Button(onClick = onConnect, enabled = !working, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Bluetooth, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Verbinden")
                }
            } else {
                OutlinedButton(onClick = onDisconnect, enabled = state.busy == Busy.NONE, modifier = Modifier.fillMaxWidth()) { Text("Trennen") }
            }
        }
    }
}

@Composable
private fun ErrorCard(text: String, onDismiss: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
            IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Schließen", tint = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun CandidatesCard(list: List<Candidate>, scanning: Boolean, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    Panel {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.BluetoothSearching, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (scanning) "Geräte in der Nähe" else "Gerät wählen", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Schließen") }
            }
            if (list.isEmpty()) Muted("Suche läuft …")
            list.forEachIndexed { i, c ->
                if (i > 0) HorizontalDivider(color = Mchwrk.colors.line)
                Row(
                    Modifier.fillMaxWidth().clickable { onPick(c.address) }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(c.name, style = MaterialTheme.typography.titleSmall)
                        Text(c.address, style = MaterialTheme.typography.bodySmall, color = Mchwrk.colors.muted, fontFamily = MonoFamily)
                    }
                    Text(if (c.bonded) "gekoppelt" else "koppeln", style = MaterialTheme.typography.labelMedium,
                        color = if (c.bonded) Mchwrk.colors.good else MaterialTheme.colorScheme.primary)
                }
            }
            if (list.any { !it.bonded }) {
                Spacer(Modifier.height(8.dp))
                Muted("Beim Koppeln fragt Android nach einer Bestätigung. Klappt es nicht, einmal mit der iGPSPORT-App koppeln.")
            }
        }
    }
}

@Composable
private fun RidesHeader(state: UiState, onNew: () -> Unit, onAll: () -> Unit, onNone: () -> Unit, onRefresh: () -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                SectionLabel("Fahrten")
                val total = state.totalOnDevice
                if (state.rides.isNotEmpty()) {
                    Text(
                        if (total != null && total > state.rides.size) "${state.rides.size} von $total geladen" else "${state.rides.size} auf dem Gerät",
                        style = MaterialTheme.typography.bodySmall, color = Mchwrk.colors.muted, fontFamily = MonoFamily,
                    )
                }
            }
            IconButton(onClick = onRefresh, enabled = state.busy == Busy.NONE) { Icon(Icons.Rounded.Refresh, "Aktualisieren") }
        }
        if (state.rides.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onNew, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Neue") }
                TextButton(onClick = onAll, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Alle") }
                TextButton(onClick = onNone, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Keine") }
            }
        }
    }
}

@Composable
private fun RideRow(ride: Ride, selected: Boolean, exported: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    Panel(Modifier.clip(MaterialTheme.shapes.medium).clickable(enabled = enabled, onClick = onToggle)) {
        Row(Modifier.padding(start = 6.dp, end = 16.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = selected, onCheckedChange = { onToggle() }, enabled = enabled,
                colors = CheckboxDefaults.colors(uncheckedColor = Mchwrk.colors.muted),
            )
            Column(Modifier.weight(1f)) {
                Text(RideFormat.dateTitle(ride.ts), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${RideFormat.time(ride.ts)} · ${RideFormat.size(ride.size)}",
                    style = MaterialTheme.typography.bodySmall, color = Mchwrk.colors.muted, fontFamily = MonoFamily,
                )
            }
            if (exported) {
                Icon(Icons.Rounded.CheckCircle, "bereits exportiert", tint = Mchwrk.colors.good, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@Composable
private fun ExportBar(state: UiState, onExport: () -> Unit, onCancel: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background, border = BorderStroke(1.dp, Mchwrk.colors.line)) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
            val p = state.progress
            if (state.busy == Busy.EXPORTING && p != null) {
                val frac = p.expected?.takeIf { it > 0 }?.let { (p.received.toFloat() / it).coerceIn(0f, 1f) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Fahrt ${p.index} von ${p.total}", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${RideFormat.dateTitle(p.ride)} · ${RideFormat.time(p.ride)}",
                            style = MaterialTheme.typography.bodySmall, color = Mchwrk.colors.muted, fontFamily = MonoFamily,
                        )
                    }
                    TextButton(onClick = onCancel) { Text("Abbrechen") }
                }
                Spacer(Modifier.height(8.dp))
                if (frac != null) LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                val n = state.selected.size
                Button(
                    onClick = onExport,
                    enabled = n > 0 && state.busy == Busy.NONE,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(),
                ) {
                    Icon(Icons.Rounded.SaveAlt, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when (n) { 0 -> "Fahrten auswählen"; 1 -> "1 Fahrt exportieren"; else -> "$n Fahrten exportieren" },
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun Footer() {
    Text(
        "mchwrk.de · getestet mit BSC300, Firmware V1.62",
        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = androidx.compose.ui.unit.TextUnit.Unspecified),
        color = Mchwrk.colors.muted,
        modifier = Modifier.padding(top = 12.dp),
    )
}
