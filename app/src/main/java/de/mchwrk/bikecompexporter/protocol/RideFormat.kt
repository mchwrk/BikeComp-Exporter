package de.mchwrk.bikecompexporter.protocol

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Anzeige- und Dateinamen-Regeln für Fahrten.
 *
 * Der Zeitstempel des BSC300 zählt Sekunden seit 1989-12-31 (FIT-Epoche). Die Gerätezeit ist laut Messung
 * bereits die LOKALE Zeit (Original-App schickt Zeit + Zeitzonen-Offset), daher wird NICHT in die Zeitzone
 * des Telefons umgerechnet, sondern als UTC formatiert -> es erscheint die Startzeit, die das Gerät anzeigt.
 */
object RideFormat {
    private val titleFmt = DateTimeFormatter.ofPattern("EEE, dd.MM.yyyy", Locale.GERMANY).withZone(ZoneOffset.UTC)
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm", Locale.GERMANY).withZone(ZoneOffset.UTC)
    private val fileFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).withZone(ZoneOffset.UTC)

    private fun instant(ts: Long): Instant = Instant.ofEpochSecond(Frame.fitToUnix(ts))

    fun dateTitle(ts: Long): String = titleFmt.format(instant(ts))

    fun time(ts: Long): String = timeFmt.format(instant(ts)) + " Uhr"

    /** z. B. `2026-11-11_09-38-32.fit` */
    fun fileName(ts: Long): String = fileFmt.format(instant(ts)) + ".fit"

    fun size(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.GERMANY, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.GERMANY, "%.2f MB", bytes / 1024.0 / 1024.0)
    }
}
