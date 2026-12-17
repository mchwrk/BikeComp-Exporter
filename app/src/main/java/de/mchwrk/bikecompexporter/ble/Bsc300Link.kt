package de.mchwrk.bikecompexporter.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import de.mchwrk.bikecompexporter.protocol.Frame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** Fehler der BLE-Verbindung mit einem für Nutzer lesbaren Text. */
open class LinkException(message: String) : Exception(message)

/** Das Gerät hat auf eine Anfrage nicht (mehr) geantwortet. */
class LinkTimeoutException(message: String) : LinkException(message)

/**
 * Verbindung zu einem iGPSPORT-Fahrradcomputer (verifiziert am BSC300, Firmware V1.62).
 *
 * Alle Fahrten-Befehle laufen auf dem UART-Kanal a7e (`6e400002/3-b5a3-f393-e0a9-e50e24dcca7e`).
 * Das Gerät muss bereits mit dem Telefon gekoppelt sein (Verschlüsselung).
 */
@SuppressLint("MissingPermission")
class Bsc300Link(context: Context) {

    sealed interface State {
        data object Disconnected : State
        data object Connecting : State
        data class Ready(val name: String, val address: String, val firmware: String?) : State
    }

    private sealed interface Event {
        data object Activity : Event
        data class Msg(val message: Frame.Message) : Event
        data object Lost : Event
    }

    private val appContext = context.applicationContext
    private val _state = MutableStateFlow<State>(State.Disconnected)
    val state: StateFlow<State> = _state

    /** Fortschritt eines laufenden Dateiempfangs: (empfangene Bytes, erwartete Gesamtbytes oder null). */
    @Volatile var onProgress: ((Int, Int?) -> Unit)? = null

    private var gatt: BluetoothGatt? = null
    private var rx: BluetoothGattCharacteristic? = null
    private val assembler = Frame.Assembler()
    private val events = Channel<Event>(Channel.UNLIMITED)
    private val requestLock = Mutex()

    private var connectResult: CompletableDeferred<Result<State.Ready>>? = null
    private var writeResult: CompletableDeferred<Int>? = null
    private val setup = ArrayDeque<() -> Boolean>()
    private var firmware: String? = null
    private var deviceName: String = ""
    private var retriedOnce = false

    // ------------------------------------------------------------------ Verbinden

    suspend fun connect(device: BluetoothDevice) {
        disconnect()
        _state.value = State.Connecting
        retriedOnce = false
        val ready = openOnce(device)
        _state.value = ready
    }

    private suspend fun openOnce(device: BluetoothDevice): State.Ready {
        val result = CompletableDeferred<Result<State.Ready>>()
        connectResult = result
        deviceName = device.name ?: "iGPSPORT"
        firmware = null
        drainEvents()
        gatt = device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
        val r = try {
            withTimeout(25_000) { result.await() }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            closeGatt()
            _state.value = State.Disconnected
            throw LinkException("Keine Verbindung zum Gerät. Ist es eingeschaltet und in Reichweite?")
        }
        return r.getOrElse {
            closeGatt()
            if (!retriedOnce && it is RetryableLinkException) {
                retriedOnce = true
                return openOnce(device)
            }
            _state.value = State.Disconnected
            throw it
        }
    }

    fun disconnect() {
        closeGatt()
        _state.value = State.Disconnected
        events.trySend(Event.Lost)
    }

    private fun closeGatt() {
        gatt?.let { runCatching { it.disconnect() }; runCatching { it.close() } }
        gatt = null; rx = null
        setup.clear()
        assembler.reset()
    }

    private fun drainEvents() { while (events.tryReceive().isSuccess) { /* verwerfen */ } }

    private class RetryableLinkException(m: String) : Exception(m)

    // ------------------------------------------------------------------ Anfragen

    /** Sendet einen Befehl und wartet auf die erste passende Antwort (Service/Befehl/Byte 3). */
    suspend fun request(
        frame: ByteArray,
        service: Int,
        command: Int,
        byte3: Int = 0xFF,
        stallMs: Long = 4_000,
        totalMs: Long = 20_000,
    ): Frame.Message = requestLock.withLock {
        val g = gatt; val ch = rx
        if (g == null || ch == null || _state.value !is State.Ready) throw LinkException("Nicht verbunden")
        drainEvents()
        assembler.reset()
        write(g, ch, frame)
        val deadline = System.currentTimeMillis() + totalMs
        while (true) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw LinkTimeoutException("Zeitüberschreitung beim Empfang")
            val ev = withTimeoutOrNull(minOf(stallMs, left)) { events.receive() }
                ?: throw LinkTimeoutException("Das Gerät antwortet nicht mehr")
            when (ev) {
                Event.Activity -> Unit
                Event.Lost -> throw LinkException("Verbindung zum Gerät verloren")
                is Event.Msg -> {
                    val m = ev.message
                    if (m.service == service && m.command == command && m.byte3 == byte3) return@withLock m
                }
            }
        }
        @Suppress("UNREACHABLE_CODE") error("unreachable")
    }

    private suspend fun write(g: BluetoothGatt, ch: BluetoothGattCharacteristic, frame: ByteArray) {
        val done = CompletableDeferred<Int>()
        writeResult = done
        val type = if (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val started = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(ch, frame, type) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION") run { ch.writeType = type; ch.value = frame; g.writeCharacteristic(ch) }
        }
        if (!started) throw LinkException("Senden nicht möglich")
        if (type == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) { done.complete(0); return }
        val status = withTimeoutOrNull(5_000) { done.await() } ?: throw LinkException("Senden hat nicht geklappt")
        if (status != BluetoothGatt.GATT_SUCCESS) throw LinkException("Senden fehlgeschlagen ($status)")
    }

    // ------------------------------------------------------------------ GATT-Callback

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                if (!g.requestMtu(247)) g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                val pending = connectResult
                if (pending != null && !pending.isCompleted) {
                    // 147/133: typischer Timeout-/Stack-Fehler, ein zweiter Versuch hilft meist (Messung am BSC300)
                    val retry = status == 147 || status == 133
                    pending.complete(Result.failure(
                        if (retry) RetryableLinkException("Verbindungsfehler $status")
                        else LinkException("Verbindung fehlgeschlagen ($status). Gerät gekoppelt und frei (iGPSPORT-App geschlossen)?")
                    ))
                } else {
                    _state.value = State.Disconnected
                    events.trySend(Event.Lost)
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { g.discoverServices() }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val a7e = findChar(g, "6e400002", "a7e")
            if (status != BluetoothGatt.GATT_SUCCESS || a7e == null) {
                connectResult?.complete(Result.failure(LinkException(
                    "Dies ist kein unterstütztes iGPSPORT-Gerät oder es ist nicht gekoppelt.")))
                return
            }
            rx = a7e
            setup.clear()
            // Notifications der vier UART-Kanäle einschalten, wie die Original-App
            for (suffix in listOf("a9e", "a8e", "a7e", "a6e")) {
                val tx = findChar(g, "6e400003", suffix) ?: continue
                setup.addLast { enableNotify(g, tx) }
            }
            readFirmware(g)?.let { fw -> setup.addLast { g.readCharacteristic(fw) } }
            nextSetup()
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { nextSetup() }

        @Deprecated("API < 33")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION") handleRead(c, c.value ?: ByteArray(0))
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            handleRead(c, value)
        }

        private fun handleRead(c: BluetoothGattCharacteristic, v: ByteArray) {
            if (c.uuid.toString().startsWith("00002a28")) {
                firmware = String(v, Charsets.ISO_8859_1).filter { it.code in 32..126 }.trim().ifEmpty { null }
            }
            nextSetup()
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            writeResult?.complete(status)
        }

        @Deprecated("API < 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION") onNotify(c, c.value ?: ByteArray(0))
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            onNotify(c, value)
        }
    }

    private fun onNotify(c: BluetoothGattCharacteristic, v: ByteArray) {
        val u = c.uuid.toString()
        if (!(u.startsWith("6e400003") && u.endsWith("a7e"))) return   // Heartbeat (a8e) u. a. ignorieren
        val msg: Frame.Message?
        val expected: Int?
        val pending: Int
        synchronized(assembler) {
            msg = assembler.feed(v)
            expected = assembler.expectedTotal
            pending = assembler.pending
        }
        events.trySend(Event.Activity)
        if (msg != null) onProgress?.invoke(msg.bytes.size, msg.bytes.size)
        else onProgress?.invoke(pending, expected)
        if (msg != null) events.trySend(Event.Msg(msg))
    }

    private fun nextSetup() {
        val step = setup.removeFirstOrNull()
        if (step == null) {
            val g = gatt
            val result = State.Ready(deviceName, g?.device?.address ?: "", firmware)
            connectResult?.complete(Result.success(result))
            return
        }
        if (!step()) nextSetup()   // Schritt nicht startbar: überspringen
    }

    private fun findChar(g: BluetoothGatt, prefix: String, suffix: String): BluetoothGattCharacteristic? =
        g.services.flatMap { it.characteristics }.firstOrNull {
            val u = it.uuid.toString(); u.startsWith(prefix) && u.endsWith(suffix)
        }

    private fun readFirmware(g: BluetoothGatt): BluetoothGattCharacteristic? =
        g.services.flatMap { it.characteristics }.firstOrNull { it.uuid.toString().startsWith("00002a28") }

    private fun enableNotify(g: BluetoothGatt, c: BluetoothGattCharacteristic): Boolean {
        if (!g.setCharacteristicNotification(c, true)) return false
        val d = c.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")) ?: return false
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION") run { d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(d) }
        }
    }
}
