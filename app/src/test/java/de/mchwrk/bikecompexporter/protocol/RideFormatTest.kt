package de.mchwrk.bikecompexporter.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RideFormatTest {
    private fun h(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test fun fileNameUsesDeviceLocalTime() {
        // Messung 2026-11-11: erste Fahrt ts=1163324312 wurde um ~09:38 Geraetezeit aufgezeichnet
        assertEquals("2026-11-11_09-38-32.fit", RideFormat.fileName(1163324312L))
        assertEquals("09:38 Uhr", RideFormat.time(1163324312L))
    }

    @Test fun dateTitleIsGerman() {
        assertEquals("Mi., 11.11.2026", RideFormat.dateTitle(1163324312L))
    }

    @Test fun sizeFormatting() {
        assertEquals("512 B", RideFormat.size(512))
        assertEquals("2,0 KB", RideFormat.size(2092))
        assertEquals("96,5 KB", RideFormat.size(98824))
        assertEquals("1,00 MB", RideFormat.size(1024 * 1024))
    }

    @Test fun parseListNumFromRealDeviceReply() {
        // Antwort des BSC300 auf LIST_NUM_GET (Mitschnitt): list_msg{file_num=200, max=20}
        val payload = h("08 06 10 08 32 05 08 c8 01 10 14")
        assertEquals(200 to 20, Frame.parseListNum(payload))
        assertNull(Frame.parseListNum(h("08 06 10 08")))
    }

    @Test fun parseListFromRealDeviceReply() {
        val payload = h("08 06 10 02 1a 09 08 d8 a5 db aa 04 10 ae 1f 1a 09 08 d7 94 db aa 04 10 c6 1e")
        assertEquals(listOf(1163317976L to 4014L, 1163315799L to 3910L), Frame.parseList(payload))
    }

    @Test fun assemblerReportsExpectedTotalForFile() {
        val fit = ByteArray(500) { 1 }
        val pb = byteArrayOf(0x08) + Frame.writeVarint(500) + byteArrayOf(0x40) + Frame.writeVarint(123456)
        val stream = ByteArray(20).also { it[0] = 1; it[1] = 6; it[3] = 0x55; it[4] = 4 } +
            byteArrayOf(0, 0, 0, pb.size.toByte()) + pb + fit
        val a = Frame.Assembler()
        assertNull(a.expectedTotal)
        assertNull(a.feed(stream.copyOfRange(0, 244)))
        assertEquals(stream.size, a.expectedTotal)
        assertNotNull(a.feed(stream.copyOfRange(244, stream.size)))
    }

    @Test fun assemblerIgnoresStrayContinuation() {
        val a = Frame.Assembler()
        assertNull(a.feed(ByteArray(244) { 7 }))   // kein Nachrichtenanfang -> verwerfen
        assertEquals(0, a.pending)
    }

    @Test fun listGetEncodesIndicesAboveSevenBitAsVarint() {
        // Regression: Bereich 120..139 wurde mit ungueltigem Einzelbyte 0x8B gesendet -> BSC300 antwortete nicht
        val f = Frame.listGet(120, 139)
        val payload = f.copyOfRange(20, f.size)
        assertEquals(h("08 06 10 01 32 05 18 78 20 8b 01").toList(), payload.toList())
        assertEquals(Frame.crc8(payload), f[9].toInt() and 0xFF)
        assertEquals(payload.size, ((f[7].toInt() and 0xFF) shl 8) or (f[8].toInt() and 0xFF))
        // Original-Anfrage 0..19 bleibt unveraendert
        assertEquals(h("08 06 10 01 32 04 18 00 20 13").toList(), Frame.listGet(0, 19).copyOfRange(20, 30).toList())
    }
}
