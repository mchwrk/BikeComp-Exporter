package de.mchwrk.bikecompexporter.data

import android.content.Context
import android.net.Uri

/** Einfache lokale Einstellungen: Zielordner und bereits exportierte Fahrten (nach Start-Zeitstempel). */
class ExportStore(context: Context) {
    private val prefs = context.getSharedPreferences("export", Context.MODE_PRIVATE)

    var folderUri: Uri?
        get() = prefs.getString("folder", null)?.let(Uri::parse)
        set(v) { prefs.edit().putString("folder", v?.toString()).apply() }

    var lastAddress: String?
        get() = prefs.getString("last_address", null)
        set(v) { prefs.edit().putString("last_address", v).apply() }

    fun exported(): Set<Long> =
        prefs.getStringSet("exported", emptySet())!!.mapNotNull { it.toLongOrNull() }.toSet()

    fun markExported(ts: Long) {
        val set = prefs.getStringSet("exported", emptySet())!!.toMutableSet()
        set.add(ts.toString())
        prefs.edit().putStringSet("exported", set).apply()
    }

    fun clearExported() { prefs.edit().remove("exported").apply() }
}
