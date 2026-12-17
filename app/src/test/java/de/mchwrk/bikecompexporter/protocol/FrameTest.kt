package de.mchwrk.bikecompexporter.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class FrameTest {
    @Test fun crcTableMatchesOriginalFirstEntries() {
        // Tabelle im Original beginnt 00 5E BC E2 61 3F DD 83 (CRC-8/MAXIM)
        val expected = intArrayOf(0x00, 0x5E, 0xBC, 0xE2, 0x61, 0x3F, 0xDD, 0x83)
        for (i in expected.indices) assertEquals(expected[i], Frame.crc8(byteArrayOf(i.toByte())))
    }

    @Test fun listNumFrameLayout() {
        val f = Frame.listNumGet()
        assertEquals(24, f.size)
        assertEquals(1, f[0].toInt()); assertEquals(6, f[1].toInt()); assertEquals(8, f[4].toInt())
        assertEquals(4, f[8].toInt()); assertEquals(0, f[7].toInt())
        assertEquals(Frame.crc8(f, 0, 19), f[19].toInt() and 0xFF)
        assertEquals(Frame.crc8(f.copyOfRange(20, 24)), f[9].toInt() and 0xFF)
    }

    @Test fun listGetFrame() {
        val f = Frame.listGet(0, 4)
        assertEquals(20 + 10, f.size)  // payload: 08 06 10 01 32 04 18 00 20 04
        assertEquals(1, f[4].toInt()); assertEquals(10, f[8].toInt())
        assertEquals(Frame.crc8(f.copyOfRange(20, f.size)), f[9].toInt() and 0xFF)
    }

    @Test fun listNumFrameMatchesDeviceAccepted() {
        // Von echtem BSC300 beantwortete Anfrage (Messung 2026-11-11)
        val hex = "01 06 FF FF 08 FF FF 00 04 E3 01 FF FF FF FF FF FF FF FF 0B 08 06 10 08"
        val expected = hex.split(" ").map { it.toInt(16).toByte() }.toByteArray()
        assertEquals(expected.toList(), Frame.listNumGet().toList())
    }

    @Test fun parseListFromRealResponse() {
        val hex = "08 06 10 02 1A 09 08 D7 94 DB AA 04 10 C6 1E 1A 0A 08 CC BD D2 AA 04 10 9F E1 01"
        val b = hex.split(" ").map { it.toInt(16).toByte() }.toByteArray()
        val l = Frame.parseList(b)
        assertEquals(listOf(1163315799L to 3910L, 1163173580L to 28831L), l)
    }

    @Test fun fileGetFrame() {
        val f = Frame.fileGet(1163315799L)
        assertEquals(3, f[4].toInt())
        assertEquals(0x55, f[3].toInt() and 0xFF)
        assertEquals(Frame.crc8(f, 0, 19), f[19].toInt() and 0xFF)
        assertEquals(Frame.crc8(f.copyOfRange(20, f.size)), f[9].toInt() and 0xFF)
        assertEquals(listOf(0x08, 0x06, 0x10, 0x03, 0x1A, 0x06, 0x08), f.copyOfRange(20, 27).map { it.toInt() })
    }

    private fun h(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test fun fileGetMatchesOriginalApp() {
        // Von der Original-App gesendet (btsnoop Xiaomi, 2026-11-11, Kanal a7e); Timestamp-Varint 98 d7 db aa 04
        val orig = h("01 06 ff 55 03 ff ff 00 0c 77 01 ff ff ff ff ff ff ff ff 50 08 06 10 03 1a 06 08 98 d7 db aa 04")
        assertEquals(orig.toList(), Frame.fileGet(1163324312L).toList())
    }

    @Test fun listGetMatchesOriginalApp() {
        val orig = h("01 06 ff ff 01 ff ff 00 0a ba 01 ff ff ff ff ff ff ff ff 50 08 06 10 01 32 04 18 00 20 13")
        assertEquals(orig.toList(), Frame.listGet(0, 19).toList())
    }

    @Test fun assemblerReassemblesFileStream() {
        val fit = ByteArray(700) { (it * 7).toByte() }
        val crc = java.util.zip.CRC32().also { it.update(fit) }.value
        val pb = byteArrayOf(0x08) + Frame.writeVarint(fit.size.toLong()) + byteArrayOf(0x40) + Frame.writeVarint(crc)
        val payload = byteArrayOf(0, 0, 0, pb.size.toByte()) + pb + fit
        val hdr = ByteArray(20).also { it[0] = 1; it[1] = 6; it[3] = 0x55; it[4] = 4 }
        val stream = hdr + payload
        val a = Frame.Assembler()
        var msg: Frame.Message? = null
        var i = 0
        while (i < stream.size) {
            val n = minOf(244, stream.size - i)
            val r = a.feed(stream.copyOfRange(i, i + n)); i += n
            if (i < stream.size) assertEquals(null, r) else msg = r
        }
        val (info, body) = Frame.fileBody(msg!!)
        assertEquals(fit.size.toLong(), info.size); assertEquals(crc, info.crc32)
        assertEquals(fit.toList(), body.toList())
    }

    @Test fun assemblerHandlesListAcrossTwoPackets() {
        val payload = ByteArray(300) { 1 }
        val hdr = Frame.header(6, 2, payload)
        val stream = hdr + payload
        val a = Frame.Assembler()
        assertEquals(null, a.feed(stream.copyOfRange(0, 244)))
        assertEquals(stream.size, a.feed(stream.copyOfRange(244, stream.size))!!.bytes.size)
    }

    @Test fun fitCheckAcceptsValidAndRejectsCorrupt() {
        // minimale FIT-Datei: 14-Byte-Header, 0 Datenbytes, CRC16
        val head = ByteArray(14).also { it[0] = 14; it[1] = 16; it[8] = '.'.code.toByte(); it[9] = 'F'.code.toByte(); it[10] = 'I'.code.toByte(); it[11] = 'T'.code.toByte() }
        val crc = Frame.fitCrc16(head, 0, 14)
        val ok = head + byteArrayOf((crc and 0xFF).toByte(), ((crc shr 8) and 0xFF).toByte())
        assertEquals(null, Frame.checkFit(ok))
        val bad = ok.copyOf().also { it[15] = (it[15] + 1).toByte() }
        assertEquals("FIT-CRC16 falsch", Frame.checkFit(bad))
    }
}
