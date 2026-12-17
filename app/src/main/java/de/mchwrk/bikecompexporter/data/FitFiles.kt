package de.mchwrk.bikecompexporter.data

import android.content.Context
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File

/** Schreibt FIT-Dateien in den gewählten Ordner (Storage Access Framework) oder in den Cache zum Teilen. */
class FitFiles(private val context: Context) {

    /** Legt die Datei im Zielordner an. Gibt die Uri der neuen Datei zurück. */
    fun saveToFolder(tree: Uri, name: String, bytes: ByteArray): Uri {
        val resolver = context.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val doc = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name)
            ?: error("Datei konnte nicht angelegt werden")
        resolver.openOutputStream(doc, "w")!!.use { it.write(bytes) }
        return doc
    }

    /**
     * Standardziel ohne Ordnerwahl: Download/BikeComp über MediaStore (braucht ab Android 10 keine Berechtigung).
     * Existiert die Datei dort schon, wird sie nicht doppelt angelegt.
     */
    fun saveToDownloads(name: String, bytes: ByteArray) {
        val resolver = context.contentResolver
        val rel = "${Environment.DIRECTORY_DOWNLOADS}/$DEFAULT_SUBFOLDER"
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        resolver.query(
            collection, arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
            arrayOf(name, "$rel/"), null,
        )?.use { if (it.moveToFirst()) return }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, rel)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: error("Datei konnte nicht angelegt werden")
        try {
            resolver.openOutputStream(uri, "w")!!.use { it.write(bytes) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /** Prüft, ob der Zielordner noch beschreibbar ist (Berechtigung kann entzogen werden). */
    fun folderUsable(tree: Uri): Boolean = context.contentResolver.persistedUriPermissions
        .any { it.uri == tree && it.isWritePermission }

    /** Anzeigename des Ordners, z. B. "Download/Fahrten". */
    fun folderLabel(tree: Uri): String {
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return tree.toString()
        return id.substringAfter(':', id).ifEmpty { "Interner Speicher" }
    }

    /** Legt die Datei im App-Cache ab und liefert eine teilbare Uri (FileProvider). */
    fun saveForShare(name: String, bytes: ByteArray): Uri {
        val dir = File(context.cacheDir, "export").apply { mkdirs() }
        val f = File(dir, name).also { it.writeBytes(bytes) }
        return FileProvider.getUriForFile(context, "${context.packageName}.files", f)
    }

    fun clearShareCache() { File(context.cacheDir, "export").deleteRecursively() }

    fun shareIntent(uris: List<Uri>): Intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
        type = "application/octet-stream"
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    companion object {
        const val DEFAULT_SUBFOLDER = "BikeComp"
        const val DEFAULT_LABEL = "Download/$DEFAULT_SUBFOLDER"
    }
}
