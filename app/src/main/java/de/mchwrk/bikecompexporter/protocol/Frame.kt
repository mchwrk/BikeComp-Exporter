package de.mchwrk.bikecompexporter.protocol

/**
 * Rahmenformat laut statischer Analyse der iGPSPORT-App (UNVERIFIZIERT):
 * 20-Byte-Header + Protobuf-Payload.
 *
 * Byte  0      : 0x01
 * Byte  1      : Service-Nummer (service_type_index)
 * Byte  2,3    : 0xFF
 * Byte  4      : Main-Command (z. B. CYCLING_DATA_OPERATE_TYPE)
 * Byte  5,6    : 0xFF
 * Byte  7,8    : Payload-Laenge, Big-Endian
 * Byte  9      : CRC-8 der Payload
 * Byte 10      : 0x01
 * Byte 11..18  : 0xFF
 * Byte 19      : CRC-8 ueber Byte 0..18
 */
object Frame {
    const val SERVICE_CYCLING_DATA = 6
    const val OP_LIST_GET = 1
    const val OP_FILE_GET = 3
    const val OP_LIST_NUM_GET = 8

    /** CRC-8/MAXIM (Poly 0x31 reflektiert = 0x8C, Init 0) - passt zur Tabelle im Original (00 5E BC E2 ...). */
    fun crc8(data: ByteArray, from: Int = 0, len: Int = data.size - from): Int {
        var crc = 0
        for (i in from until from + len) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0x8C else crc ushr 1 }
        }
        return crc and 0xFF
    }

    fun header(service: Int, command: Int, payload: ByteArray): ByteArray {
        val h = ByteArray(20)
        h[0] = 0x01
        h[1] = service.toByte()
        h[2] = 0xFF.toByte()
        h[3] = 0xFF.toByte()
        h[4] = command.toByte()
        h[5] = 0xFF.toByte()
        h[6] = 0xFF.toByte()
        h[7] = ((payload.size shr 8) and 0xFF).toByte()
        h[8] = (payload.size and 0xFF).toByte()
        h[9] = crc8(payload).toByte()
        h[10] = 0x01
        for (i in 11..18) h[i] = 0xFF.toByte()
        h[19] = crc8(h, 0, 19).toByte()
        return h
    }

    /**
     * Protobuf cycling_data_msg { service_type=1, cycling_data_operate_type=2, list_msg=6 (optional) }.
     * Werte < 128 als einbyte-Varint; proto3-Stil: Felder mit Wert 0 werden weggelassen.
     */
    fun cyclingDataRequest(operateType: Int, listMsg: ByteArray? = null): ByteArray {
        var payload = byteArrayOf(0x08, SERVICE_CYCLING_DATA.toByte(), 0x10, operateType.toByte())
        if (listMsg != null) payload += byteArrayOf(0x32, listMsg.size.toByte()) + listMsg
        return header(SERVICE_CYCLING_DATA, operateType, payload) + payload
    }

    /** file_list_get_message { file_index_start=3, file_index_end=4 } (nur Felder != 0). */
    fun listGet(start: Int, end: Int): ByteArray {
        var m = ByteArray(0)
        // Varint-kodiert (Werte >= 128 brauchen 2 Byte; ein einzelnes Byte >= 0x80 ist ungueltig -> Gerät schweigt)
        m += byteArrayOf(0x18) + writeVarint(start.toLong())   // wie das Original: start auch bei 0 senden
        m += byteArrayOf(0x20) + writeVarint(end.toLong())
        return cyclingDataRequest(OP_LIST_GET, m)
    }

    fun listNumGet(): ByteArray = cyclingDataRequest(OP_LIST_NUM_GET)

    fun writeVarint(v: Long): ByteArray {
        val out = ArrayList<Byte>(); var x = v
        while (x >= 0x80) { out.add(((x and 0x7F) or 0x80).toByte()); x = x ushr 7 }
        out.add(x.toByte()); return out.toByteArray()
    }

    /**
     * cycling_data_msg { service=6, op=FILE_GET(3), cycling_data_file_flag_msg(3) { timestamp(1) } }
     * Header-Byte 3 = 0x55 (wie die Original-App, Mitschnitt vom 2026-11-11). NUR auf Kanal a7e senden!
     * Auf a9e hat dieselbe Anfrage das BSC300 neu gestartet.
     */
    fun fileGet(timestamp: Long): ByteArray {
        val inner = byteArrayOf(0x08) + writeVarint(timestamp)
        var payload = byteArrayOf(0x08, SERVICE_CYCLING_DATA.toByte(), 0x10, OP_FILE_GET.toByte())
        payload += byteArrayOf(0x1A, inner.size.toByte()) + inner
        val h = header(SERVICE_CYCLING_DATA, OP_FILE_GET, payload)
        h[3] = 0x55
        h[19] = crc8(h, 0, 19).toByte()
        return h + payload
    }

    private fun readVarint(b: ByteArray, start: Int): Pair<Long, Int> {
        var r = 0L; var s = 0; var i = start
        while (true) { val x = b[i++].toInt() and 0xFF; r = r or ((x and 0x7F).toLong() shl s); s += 7; if (x and 0x80 == 0) return r to i }
    }

    /** Liest wiederholte Feld-3-Eintraege (timestamp=1, file_size=2) aus der Payload einer LIST_SEND-Antwort. */
    fun parseList(payload: ByteArray): List<Pair<Long, Long>> {
        val res = ArrayList<Pair<Long, Long>>()
        var i = 0
        try {
            while (i < payload.size) {
                val (tag, n) = readVarint(payload, i); i = n
                val field = (tag shr 3).toInt(); val wire = (tag and 7).toInt()
                if (wire == 0) { i = readVarint(payload, i).second; continue }
                val (len, n2) = readVarint(payload, i); i = n2
                if (field == 3 || field == 0x1A shr 3) {
                    var j = i; var ts = 0L; var sz = 0L
                    while (j < i + len.toInt()) {
                        val (t, a) = readVarint(payload, j); val (v, b2) = readVarint(payload, a); j = b2
                        if ((t shr 3).toInt() == 1) ts = v else if ((t shr 3).toInt() == 2) sz = v
                    }
                    res.add(ts to sz)
                }
                i += len.toInt()
            }
        } catch (_: Exception) {}
        return res
    }

    /** FIT-Epoche (1989-12-31 UTC) -> Unix-Sekunden. */
    fun fitToUnix(ts: Long): Long = ts + 631065600L

    /** Menschenlesbare Deutung eines empfangenen Pakets (nur Anzeige, keine Annahmen erzwingen). */
    fun describe(v: ByteArray): String {
        if (v.size < 20 || v[0].toInt() != 1) return "kein 20-Byte-Header erkannt"
        val len = ((v[7].toInt() and 0xFF) shl 8) or (v[8].toInt() and 0xFF)
        val hdrOk = crc8(v, 0, 19) == (v[19].toInt() and 0xFF)
        val payloadLen = v.size - 20
        val payloadOk = if (payloadLen >= len) crc8(v.copyOfRange(20, 20 + len)) == (v[9].toInt() and 0xFF) else null
        return "svc=${v[1].toInt() and 0xFF} cmd=${v[4].toInt() and 0xFF} len=$len " +
            "hdrCRC=${if (hdrOk) "ok" else "FALSCH"} " +
            "payloadCRC=${when (payloadOk) { true -> "ok"; false -> "FALSCH"; null -> "unvollstaendig ($payloadLen/$len)" }}"
    }

    fun hex(b: ByteArray): String = b.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    // ---------------------------------------------------------------- Empfang

    /** Ergebnis einer vollstaendig empfangenen Nachricht (Header + Rest). */
    class Message(val bytes: ByteArray) {
        val service get() = bytes[1].toInt() and 0xFF
        val byte3 get() = bytes[3].toInt() and 0xFF
        val command get() = bytes[4].toInt() and 0xFF
        val payload: ByteArray get() = bytes.copyOfRange(20, bytes.size)
    }

    /**
     * Setzt den Notification-Strom (je <= MTU-3 Byte) zu Nachrichten zusammen.
     * Nur das erste Paket traegt den 20-Byte-Header, Folgepakete sind reine Fortsetzung.
     * Datei-Antworten (Byte3 = 0x55, Service 6, Befehl 4): Header(20) + pbSize(4, BE) + file_download-pb + Dateiinhalt.
     */
    class Assembler {
        private var buf = ByteArray(0)

        fun reset() { buf = ByteArray(0) }
        val pending get() = buf.size

        /** Erwartete Gesamtlaenge der aktuellen Nachricht, sobald sie aus den bisherigen Bytes ableitbar ist. */
        val expectedTotal: Int? get() = if (buf.size < 20) null else target()

        fun feed(chunk: ByteArray): Message? {
            if (buf.isEmpty()) {
                if (chunk.size < 20 || chunk[0].toInt() != 1) return null  // kein Nachrichtenanfang
                buf = chunk.copyOf()
            } else buf += chunk
            val target = target() ?: return null
            if (buf.size < target) return null
            val msg = Message(buf.copyOf(target))
            buf = buf.copyOfRange(target, buf.size).let { if (it.isNotEmpty() && it[0].toInt() != 1) ByteArray(0) else it }
            return msg
        }

        private fun target(): Int? {
            val isFile = (buf[1].toInt() == SERVICE_CYCLING_DATA) && (buf[3].toInt() and 0xFF) == 0x55 && buf[4].toInt() == 4
            if (!isFile) return 20 + (((buf[7].toInt() and 0xFF) shl 8) or (buf[8].toInt() and 0xFF))
            if (buf.size < 24) return null
            val pbSize = ((buf[20].toInt() and 0xFF) shl 24) or ((buf[21].toInt() and 0xFF) shl 16) or
                ((buf[22].toInt() and 0xFF) shl 8) or (buf[23].toInt() and 0xFF)
            if (buf.size < 24 + pbSize) return null
            val fileSize = FileInfo.parse(buf.copyOfRange(24, 24 + pbSize)).size
            return 24 + pbSize + fileSize.toInt()
        }
    }

    /** file_download { file_size=1, file_type=2, file_id=3, file_name=4, file_verify_val=7, file_crc32=8 }. */
    class FileInfo(val size: Long, val crc32: Long, val name: String) {
        companion object {
            fun parse(pb: ByteArray): FileInfo {
                var i = 0; var size = 0L; var crc = 0L; var name = ""
                while (i < pb.size) {
                    val (tag, n) = readVarint(pb, i); i = n
                    val f = (tag shr 3).toInt()
                    if ((tag and 7).toInt() == 0) {
                        val (v, n2) = readVarint(pb, i); i = n2
                        if (f == 1) size = v else if (f == 8) crc = v
                    } else {
                        val (l, n2) = readVarint(pb, i); i = n2
                        if (f == 4) name = String(pb, i, l.toInt(), Charsets.UTF_8)
                        i += l.toInt()
                    }
                }
                return FileInfo(size, crc, name)
            }
        }
    }

    /** Dateiinhalt einer Datei-Antwort nach dem pb-Block. */
    fun fileBody(msg: Message): Pair<FileInfo, ByteArray> {
        val p = msg.payload
        val pbSize = ((p[0].toInt() and 0xFF) shl 24) or ((p[1].toInt() and 0xFF) shl 16) or
            ((p[2].toInt() and 0xFF) shl 8) or (p[3].toInt() and 0xFF)
        val info = FileInfo.parse(p.copyOfRange(4, 4 + pbSize))
        return info to p.copyOfRange(4 + pbSize, p.size)
    }

    private val FIT_CRC_TAB = intArrayOf(0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
        0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400)

    fun fitCrc16(data: ByteArray, from: Int, len: Int): Int {
        var crc = 0
        for (i in from until from + len) {
            val b = data[i].toInt() and 0xFF
            var t = FIT_CRC_TAB[crc and 0xF]; crc = (crc shr 4) and 0x0FFF; crc = crc xor t xor FIT_CRC_TAB[b and 0xF]
            t = FIT_CRC_TAB[crc and 0xF]; crc = (crc shr 4) and 0x0FFF; crc = crc xor t xor FIT_CRC_TAB[(b shr 4) and 0xF]
        }
        return crc
    }

    /** Prueft FIT-Header (".FIT") und die abschliessende CRC-16; liefert Fehlertext oder null. */
    fun checkFit(fit: ByteArray): String? {
        if (fit.size < 16) return "zu kurz"
        val hs = fit[0].toInt() and 0xFF
        if (hs < 12 || String(fit, 8, 4, Charsets.ISO_8859_1) != ".FIT") return "kein FIT-Header"
        val dataSize = (fit[4].toInt() and 0xFF) or ((fit[5].toInt() and 0xFF) shl 8) or
            ((fit[6].toInt() and 0xFF) shl 16) or ((fit[7].toInt() and 0xFF) shl 24)
        val end = hs + dataSize
        if (fit.size < end + 2) return "Datei kuerzer als im Header angegeben"
        val stored = (fit[end].toInt() and 0xFF) or ((fit[end + 1].toInt() and 0xFF) shl 8)
        return if (fitCrc16(fit, 0, end) == stored) null else "FIT-CRC16 falsch"
    }

    /** list_msg(6) { file_num=1, file_list_support_num_max=2 } aus einer LIST_NUM_GET-Antwort. */
    fun parseListNum(payload: ByteArray): Pair<Int, Int>? {
        var i = 0
        try {
            while (i < payload.size) {
                val (tag, n) = readVarint(payload, i); i = n
                val field = (tag shr 3).toInt()
                if ((tag and 7).toInt() == 0) { i = readVarint(payload, i).second; continue }
                val (len, n2) = readVarint(payload, i); i = n2
                if (field == 6) {
                    var j = i; var num = 0; var max = 0
                    while (j < i + len.toInt()) {
                        val (t, a) = readVarint(payload, j); val (v, b) = readVarint(payload, a); j = b
                        if ((t shr 3).toInt() == 1) num = v.toInt() else if ((t shr 3).toInt() == 2) max = v.toInt()
                    }
                    return num to max
                }
                i += len.toInt()
            }
        } catch (_: Exception) {}
        return null
    }
}
