package com.localmind.core

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Keeps imported models in app-private storage and remembers which one is active. */
class ModelStore(private val context: Context) {

    private val dir = File(context.filesDir, "models").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("localmind", Context.MODE_PRIVATE)

    fun list(): List<File> =
        (dir.listFiles() ?: emptyArray<File>())
            .filter { it.isFile && !it.name.endsWith(".part") && it.length() > 0 }
            .sortedBy { it.name.lowercase() }

    fun activeFile(): File? {
        val files = list()
        val name = prefs.getString("model", null)
        files.firstOrNull { it.name == name }?.let { return it }
        val first = files.firstOrNull() ?: return null
        prefs.edit().putString("model", first.name).apply()
        return first
    }

    fun setActive(name: String) {
        prefs.edit().putString("model", name).apply()
    }

    fun delete(name: String) {
        File(dir, name).delete()
        if (prefs.getString("model", null) == name) prefs.edit().remove("model").apply()
    }

    suspend fun import(uri: Uri, onProgress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        var rawName: String? = null
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val si = c.getColumnIndex(OpenableColumns.SIZE)
                if (ni >= 0) rawName = c.getString(ni)
                if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
            }
        }

        val name = (rawName ?: "model.gguf").replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (name.lowercase().endsWith(".task")) {
            throw IOException("MediaPipe .task models aren't supported. Download the .litertlm version of the model instead.")
        }
        if (EngineKind.forFile(name) == null) {
            throw IOException("Unsupported file. Choose a .gguf or .litertlm model.")
        }
        if (size > 0 && dir.usableSpace < size + 64L * 1024 * 1024) {
            throw IOException("Not enough free storage for this model.")
        }

        val part = File(dir, "$name.part")
        val dest = File(dir, name)
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Couldn't open the selected file.")
            input.use { src ->
                part.outputStream().use { out ->
                    val buf = ByteArray(1 shl 20)
                    var copied = 0L
                    var lastPct = -1
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        copied += n
                        ensureActive()
                        if (size > 0) {
                            val p = ((copied * 100) / size).toInt().coerceIn(0, 100)
                            if (p != lastPct) {
                                lastPct = p
                                onProgress(p)
                            }
                        }
                    }
                }
            }
            if (part.length() < 1024L * 1024L) throw IOException("That file is too small to be a model.")
            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) throw IOException("Couldn't save the model.")
            prefs.edit().putString("model", name).apply()
            dest
        } catch (t: Throwable) {
            part.delete()
            throw t
        }
    }
}
