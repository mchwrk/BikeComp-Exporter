package de.mchwrk.bikecompexporter.ui

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.content.IntentFilter
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.mchwrk.bikecompexporter.ble.Bsc300Link
import de.mchwrk.bikecompexporter.ble.LinkException
import de.mchwrk.bikecompexporter.ble.LinkTimeoutException
import de.mchwrk.bikecompexporter.data.ExportStore
import de.mchwrk.bikecompexporter.data.FitFiles
import de.mchwrk.bikecompexporter.protocol.Frame
import de.mchwrk.bikecompexporter.protocol.RideFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.zip.CRC32

data class Ride(val ts: Long, val size: Long)

data class Candidate(val name: String, val address: String, val bonded: Boolean)

enum class Busy { NONE, CONNECTING, SCANNING, LISTING, EXPORTING }

data class Progress(val index: Int, val total: Int, val received: Int, val expected: Int?, val ride: Long)

data class UiState(
    val link: Bsc300Link.State = Bsc300Link.State.Disconnected,
    val busy: Busy = Busy.NONE,
    val rides: List<Ride> = emptyList(),
    val selected: Set<Long> = emptySet(),
    val exported: Set<Long> = emptySet(),
    val totalOnDevice: Int? = null,
    val moreAvailable: Boolean = false,
    val progress: Progress? = null,
    val folderLabel: String? = null,
    val candidates: List<Candidate>? = null,
    val error: String? = null,
)

sealed interface UiEvent {
    data class Info(val text: String) : UiEvent
    data class Share(val intent: Intent) : UiEvent
}

@SuppressLint("MissingPermission")
class ExporterViewModel(app: Application) : AndroidViewModel(app) {

    private val link = Bsc300Link(app)
    private val store = ExportStore(app)
    private val files = FitFiles(app)
    private val btAdapter: BluetoothAdapter? =
        (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    private val _ui = MutableStateFlow(UiState(exported = store.exported(), folderLabel = folderLabelOrNull()))
    val ui: StateFlow<UiState> = _ui

    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private var job: Job? = null

    init {
        viewModelScope.launch { link.state.collect { s -> _ui.update { it.copy(link = s) } } }
    }

    private fun folderLabelOrNull(): String? =
        store.folderUri?.takeIf { files.folderUsable(it) }?.let(files::folderLabel)

    // ------------------------------------------------------------------ Verbinden

    fun connectOrScan() {
        if (_ui.value.busy != Busy.NONE) return
        val ad = btAdapter
        if (ad == null || !ad.isEnabled) { fail("Bluetooth ist ausgeschaltet."); return }
        _ui.update { it.copy(error = null) }
        val bonded = ad.bondedDevices.filter { isSupportedName(it.name) }
        val last = store.lastAddress
        val target = bonded.firstOrNull { it.address == last } ?: bonded.singleOrNull()
        when {
            target != null -> connectTo(target)
            bonded.size > 1 -> _ui.update {
                it.copy(candidates = bonded.map { d -> Candidate(d.name ?: d.address, d.address, true) })
            }
            else -> scan()
        }
    }

    private fun isSupportedName(name: String?) = name?.contains("BSC", ignoreCase = true) == true

    fun connectTo(address: String) {
        val d = btAdapter?.getRemoteDevice(address) ?: return
        val bonded = d.bondState == BluetoothDevice.BOND_BONDED
        _ui.update { it.copy(candidates = null) }
        if (bonded) connectTo(d) else pairThenConnect(d)
    }

    fun dismissCandidates() = _ui.update { it.copy(candidates = null, busy = Busy.NONE) }

    private fun scan() {
        val scanner = btAdapter?.bluetoothLeScanner ?: run { fail("Kein Bluetooth-Scanner verfügbar."); return }
        val found = LinkedHashMap<String, Candidate>()
        _ui.update { it.copy(busy = Busy.SCANNING, candidates = emptyList()) }
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, r: ScanResult) {
                val name = r.scanRecord?.deviceName ?: r.device.name ?: return
                if (!isSupportedName(name)) return
                found[r.device.address] = Candidate(name, r.device.address, r.device.bondState == BluetoothDevice.BOND_BONDED)
                _ui.update { it.copy(candidates = found.values.toList()) }
            }
            override fun onScanFailed(errorCode: Int) { fail("Suche fehlgeschlagen ($errorCode).") }
        }
        scanner.startScan(cb)
        viewModelScope.launch {
            delay(12_000)
            runCatching { scanner.stopScan(cb) }
            _ui.update { s ->
                if (s.busy == Busy.SCANNING) s.copy(busy = Busy.NONE,
                    error = if (found.isEmpty()) "Kein BSC-Gerät gefunden. Gerät einschalten, in der Nähe halten und die iGPSPORT-App schließen." else null,
                    candidates = found.values.toList().takeIf { it.isNotEmpty() }) else s
            }
        }
    }

    private fun pairThenConnect(d: BluetoothDevice) {
        job = viewModelScope.launch {
            _ui.update { it.copy(busy = Busy.CONNECTING) }
            val bonded = CompletableDeferred<Boolean>()
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    val dev = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    if (dev?.address != d.address) return
                    when (i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)) {
                        BluetoothDevice.BOND_BONDED -> bonded.complete(true)
                        BluetoothDevice.BOND_NONE -> bonded.complete(false)
                    }
                }
            }
            val ctx = getApplication<Application>()
            ctx.registerReceiver(receiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED))
            try {
                if (!d.createBond()) { fail("Kopplung konnte nicht gestartet werden."); return@launch }
                val ok = withTimeoutOrNull(60_000) { bonded.await() } ?: false
                if (!ok) { fail("Kopplung nicht abgeschlossen. Bitte einmal mit der iGPSPORT-App koppeln."); return@launch }
            } finally { runCatching { ctx.unregisterReceiver(receiver) } }
            _ui.update { it.copy(busy = Busy.NONE) }
            connectTo(d)
        }
    }

    private fun connectTo(d: BluetoothDevice) {
        job = viewModelScope.launch {
            _ui.update { it.copy(busy = Busy.CONNECTING, error = null) }
            try {
                link.connect(d)
                store.lastAddress = d.address
                loadList()
            } catch (e: LinkException) {
                fail(e.message ?: "Verbindung fehlgeschlagen.")
                offerOtherDevices(d)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail("Verbindung fehlgeschlagen: ${e.message}")
                offerOtherDevices(d)
            }
        }
    }

    /** Ist ein anderes gekoppeltes BSC-Gerät da, kann es sein, dass das falsche gewählt wurde: Auswahl anbieten. */
    private fun offerOtherDevices(failed: BluetoothDevice) {
        val others = btAdapter?.bondedDevices.orEmpty()
            .filter { isSupportedName(it.name) && it.address != failed.address }
        if (others.isEmpty()) return
        _ui.update {
            it.copy(candidates = (listOf(failed) + others).map { d -> Candidate(d.name ?: d.address, d.address, true) })
        }
    }

    fun disconnect() {
        job?.cancel()
        link.disconnect()
        _ui.update { it.copy(busy = Busy.NONE, rides = emptyList(), selected = emptySet(), progress = null,
            totalOnDevice = null, moreAvailable = false) }
    }

    // ------------------------------------------------------------------ Liste

    fun refresh() {
        if (_ui.value.busy != Busy.NONE || link.state.value !is Bsc300Link.State.Ready) return
        job = viewModelScope.launch {
            try { loadList() } catch (e: LinkException) { fail(e.message ?: "Fehler") }
        }
    }

    private suspend fun loadList() {
        _ui.update { it.copy(busy = Busy.LISTING, rides = emptyList(), selected = emptySet(), error = null) }
        val count = runCatching {
            val m = link.request(Frame.listNumGet(), Frame.SERVICE_CYCLING_DATA, Frame.OP_LIST_NUM_GET)
            Frame.parseListNum(m.payload)?.first
        }.getOrNull()
        Log.d(TAG, "LIST_NUM_GET -> $count")
        val first = fetchRange(0, PAGE - 1)
        val done = store.exported()
        _ui.update {
            it.copy(busy = Busy.NONE, rides = first, exported = done, totalOnDevice = count,
                selected = first.map { r -> r.ts }.filter { ts -> ts !in done }.toSet(),
                moreAvailable = first.size >= PAGE && (count == null || first.size < count))
        }
    }

    fun loadMore() {
        val s = _ui.value
        if (s.busy != Busy.NONE || !s.moreAvailable) return
        job = viewModelScope.launch {
            _ui.update { it.copy(busy = Busy.LISTING) }
            try {
                val start = s.rides.size
                val known = s.rides.map { it.ts }.toSet()
                var endReached = false
                val total = s.totalOnDevice
                val end = if (total != null) minOf(start + PAGE - 1, total - 1) else start + PAGE - 1
                val page = try {
                    fetchRange(start, end)
                } catch (e: LinkTimeoutException) {
                    // Das BSC300 schweigt bei Indizes hinter dem Listenende (gemessen: ab Index 120).
                    // Probe mit Überlappung: liefert sie nur Bekanntes, ist das Ende erreicht.
                    Log.d(TAG, "keine Antwort ab Index $start - Probe mit Ueberlappung")
                    endReached = true
                    try { fetchRange(maxOf(0, start - PAGE / 2), start + PAGE / 2 - 1) } catch (e2: LinkTimeoutException) { emptyList() }
                }
                val more = page.filter { it.ts !in known }
                Log.d(TAG, "loadMore: ${page.size} Eintraege, davon ${more.size} neu, Ende=${endReached || more.size < PAGE}")
                val done = endReached || more.isEmpty() || (total != null && s.rides.size + more.size >= total) ||
                    (total == null && more.size < PAGE)
                _ui.update {
                    it.copy(busy = Busy.NONE, rides = it.rides + more, moreAvailable = !done,
                        selected = it.selected + more.map { r -> r.ts }.filter { ts -> ts !in it.exported })
                }
                if (done) _events.send(UiEvent.Info("Ende der Liste: ${s.rides.size + more.size} Fahrten auf dem Gerät."))
            } catch (e: LinkException) { fail(e.message ?: "Fehler") }
        }
    }

    private suspend fun fetchRange(start: Int, end: Int): List<Ride> {
        val m = link.request(Frame.listGet(start, end), Frame.SERVICE_CYCLING_DATA, 2)
        val list = Frame.parseList(m.payload).filter { it.first > MIN_PLAUSIBLE_TS }.map { Ride(it.first, it.second) }
        Log.d(TAG, "LIST_GET $start..$end -> ${list.size} Eintraege, Payload ${m.payload.size} B, " +
            "erste=${list.firstOrNull()?.ts} letzte=${list.lastOrNull()?.ts}")
        return list
    }

    // ------------------------------------------------------------------ Auswahl

    fun toggle(ts: Long) = _ui.update { it.copy(selected = if (ts in it.selected) it.selected - ts else it.selected + ts) }

    fun selectNew() = _ui.update { s -> s.copy(selected = s.rides.map { it.ts }.filter { it !in s.exported }.toSet()) }

    fun selectAll() = _ui.update { s -> s.copy(selected = s.rides.map { it.ts }.toSet()) }

    fun selectNone() = _ui.update { it.copy(selected = emptySet()) }

    // ------------------------------------------------------------------ Ordner

    fun setFolder(uri: Uri?) {
        store.folderUri = uri
        _ui.update { it.copy(folderLabel = folderLabelOrNull()) }
    }

    // ------------------------------------------------------------------ Export

    fun export() {
        val s = _ui.value
        if (s.busy != Busy.NONE) return
        val todo = s.rides.filter { it.ts in s.selected }
        if (todo.isEmpty()) return
        val folder = store.folderUri?.takeIf { files.folderUsable(it) }
        job = viewModelScope.launch {
            _ui.update { it.copy(busy = Busy.EXPORTING, error = null) }
            var ok = 0
            try {
                for ((i, ride) in todo.withIndex()) {
                    _ui.update { it.copy(progress = Progress(i + 1, todo.size, 0, ride.size.toInt(), ride.ts)) }
                    link.onProgress = { got, exp ->
                        _ui.update { st -> st.copy(progress = st.progress?.copy(received = got, expected = exp ?: st.progress.expected)) }
                    }
                    val fit = download(ride.ts)
                    val name = RideFormat.fileName(ride.ts)
                    if (folder != null) files.saveToFolder(folder, name, fit) else files.saveToDownloads(name, fit)
                    store.markExported(ride.ts)
                    ok++
                    _ui.update { st -> st.copy(exported = st.exported + ride.ts, selected = st.selected - ride.ts) }
                    delay(300) // Gerät fertig ausstreamen lassen, bevor die nächste Anfrage kommt
                }
                _events.send(UiEvent.Info(
                    (if (ok == 1) "1 Fahrt" else "$ok Fahrten") + " nach ${_ui.value.folderLabel ?: FitFiles.DEFAULT_LABEL} exportiert."))
            } catch (e: CancellationException) {
                throw e
            } catch (e: LinkException) {
                fail((if (ok > 0) "$ok exportiert. " else "") + (e.message ?: "Fehler beim Export."))
            } catch (e: Exception) {
                fail("Export abgebrochen: ${e.message}")
            } finally {
                link.onProgress = null
                _ui.update { it.copy(busy = Busy.NONE, progress = null) }
            }
        }
    }

    fun cancelExport() {
        if (_ui.value.busy != Busy.EXPORTING) return
        job?.cancel()
        // Das Gerät streamt eine laufende Datei weiter; Verbindung trennen, damit nichts nachläuft.
        link.disconnect()
        _ui.update { it.copy(busy = Busy.NONE, progress = null, error = "Export abgebrochen. Zum Fortfahren erneut verbinden.") }
    }

    private suspend fun download(ts: Long): ByteArray {
        val m = link.request(Frame.fileGet(ts), Frame.SERVICE_CYCLING_DATA, 4, byte3 = 0x55, stallMs = 6_000, totalMs = 240_000)
        val (info, fit) = Frame.fileBody(m)
        if (fit.size.toLong() != info.size) throw LinkException("Datei unvollständig empfangen.")
        val crc = CRC32().also { it.update(fit) }.value
        if (crc != info.crc32) throw LinkException("Prüfsumme der Datei stimmt nicht.")
        Frame.checkFit(fit)?.let { throw LinkException("Ungültige FIT-Datei ($it).") }
        return fit
    }

    // ------------------------------------------------------------------ Sonstiges

    fun clearError() = _ui.update { it.copy(error = null) }

    fun forgetExported() {
        store.clearExported()
        _ui.update { s -> s.copy(exported = emptySet(), selected = s.rides.map { it.ts }.toSet()) }
    }

    private fun fail(text: String) = _ui.update { it.copy(busy = Busy.NONE, error = text, progress = null) }

    override fun onCleared() { link.disconnect() }

    private companion object { const val PAGE = 20; const val TAG = "BCE"; const val MIN_PLAUSIBLE_TS = 1_000_000_000L }
}
