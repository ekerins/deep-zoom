package com.ekerins.deepzoom.library

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.ekerins.deepzoom.viewer.Adjustments
import kotlinx.serialization.encodeToString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/** Saved alongside each finished pyramid. */
@Serializable
data class PyramidMeta(
    val key: String,
    val name: String,
    val uri: String,
    val sourceBytes: Long,
    val sourceModified: Long,
    val width: Int,
    val height: Int,
    val format: String,           // "JPEG" or "PNG"
    val hasAlpha: Boolean,
    val isGray: Boolean,
    val progressive: Boolean,
    val orientation: Int = 1,     // EXIF orientation, 1-8
    val levels: Int,
    val tileSize: Int,
    val tiles: Long,
    val packBytes: Long,
    val buildSeconds: Double,
    val builtAt: Long,
    val lastOpened: Long = builtAt,
) {
    val megapixels: Double get() = width.toLong() * height / 1e6
}

data class SourceInfo(val name: String, val size: Long, val modified: Long, val mime: String?)

/**
 * Finished pyramids live in files/pyramids/<key>/ as tiles.pack, tiles.index
 * and meta.json (written last, so a folder without it is incomplete).
 */
class Library(context: Context) {
    val root = File(context.filesDir, "pyramids").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    fun dir(key: String) = File(root, key)
    fun packFile(key: String) = File(dir(key), "tiles.pack")
    fun indexFile(key: String) = File(dir(key), "tiles.index")
    private fun metaFile(key: String) = File(dir(key), "meta.json")

    fun meta(key: String): PyramidMeta? = try {
        val f = metaFile(key)
        if (f.exists() && packFile(key).exists() && indexFile(key).exists()) json.decodeFromString<PyramidMeta>(f.readText())
        else null
    } catch (_: Exception) {
        null
    }

    private val orderFile get() = File(root, "order.json")

    private fun readOrder(): List<String>? = try {
        if (orderFile.exists()) json.decodeFromString<List<String>>(orderFile.readText()) else null
    } catch (_: Exception) {
        null
    }

    /** Save the library order (picture keys, first to last), as arranged by dragging. */
    @Synchronized
    fun saveOrder(keys: List<String>) {
        val tmp = File(root, "order.json.tmp")
        tmp.writeText(json.encodeToString(keys))
        tmp.renameTo(orderFile)
    }

    /**
     * Every picture in the library, in the user's order. Pictures new to the library go at the
     * top, newest first. Before any order was saved, it starts as most recently opened first.
     */
    @Synchronized
    fun all(): List<PyramidMeta> {
        val metas = (root.listFiles() ?: emptyArray()).filter { it.isDirectory }.mapNotNull { meta(it.name) }
        val order = readOrder()
        val out = if (order == null) {
            metas.sortedByDescending { it.lastOpened }
        } else {
            val pos = order.withIndex().associate { (i, k) -> k to i }
            val (known, fresh) = metas.partition { it.key in pos }
            fresh.sortedByDescending { it.builtAt } + known.sortedBy { pos.getValue(it.key) }
        }
        val keys = out.map { it.key }
        if (keys != order) saveOrder(keys)
        return out
    }

    fun save(meta: PyramidMeta) {
        val tmp = File(dir(meta.key), "meta.json.tmp")
        tmp.writeText(json.encodeToString(PyramidMeta.serializer(), meta))
        tmp.renameTo(metaFile(meta.key))
    }

    /** Display adjustments last used for this picture (Adjust panel). */
    fun adjustments(key: String): Adjustments = try {
        val f = File(dir(key), "view.json")
        if (f.exists()) json.decodeFromString<Adjustments>(f.readText()) else Adjustments()
    } catch (_: Exception) {
        Adjustments()
    }

    fun saveAdjustments(key: String, a: Adjustments) {
        if (!dir(key).isDirectory) return
        val tmp = File(dir(key), "view.json.tmp")
        tmp.writeText(json.encodeToString(Adjustments.serializer(), a))
        tmp.renameTo(File(dir(key), "view.json"))
    }

    fun touch(key: String) {
        meta(key)?.let { save(it.copy(lastOpened = System.currentTimeMillis())) }
    }

    @Synchronized
    fun delete(key: String) {
        dir(key).deleteRecursively()
        readOrder()?.let { o -> if (key in o) saveOrder(o - key) }
    }

    /** Remove folders left by builds that never finished (except those in progress). */
    fun cleanIncomplete(active: Set<String>) {
        (root.listFiles() ?: emptyArray()).filter { it.isDirectory && it.name !in active && meta(it.name) == null }
            .forEach { it.deleteRecursively() }
    }

    fun totalBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun freeBytes(): Long = try { StatFs(root.path).availableBytes } catch (_: Exception) { -1L }

    companion object {
        /** Same name, size and date = same picture, wherever it was opened from. */
        fun keyFor(info: SourceInfo): String {
            val d = MessageDigest.getInstance("SHA-256")
                .digest("${info.name}|${info.size}|${info.modified}".toByteArray())
            return d.take(8).joinToString("") { "%02x".format(it) }
        }

        fun query(cr: ContentResolver, uri: Uri): SourceInfo {
            if (uri.scheme == "file") {
                val f = File(uri.path ?: "")
                return SourceInfo(f.name, f.length(), f.lastModified(), null)
            }
            var name: String? = null
            var size = -1L
            var modified = -1L
            try {
                cr.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        fun col(n: String) = c.getColumnIndex(n).takeIf { it >= 0 }
                        col(OpenableColumns.DISPLAY_NAME)?.let { name = c.getString(it) }
                        col(OpenableColumns.SIZE)?.let { if (!c.isNull(it)) size = c.getLong(it) }
                        col(DocumentsContract.Document.COLUMN_LAST_MODIFIED)?.let {
                            if (!c.isNull(it)) modified = c.getLong(it)
                        }
                        if (modified <= 0) col(MediaStore.MediaColumns.DATE_MODIFIED)?.let {
                            if (!c.isNull(it)) modified = c.getLong(it) * 1000
                        }
                    }
                }
            } catch (_: Exception) {
            }
            val fallback = uri.lastPathSegment?.substringAfterLast('/') ?: "image"
            return SourceInfo(name ?: fallback, size, modified, cr.getType(uri))
        }
    }
}
