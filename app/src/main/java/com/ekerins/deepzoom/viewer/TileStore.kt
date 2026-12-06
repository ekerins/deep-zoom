package com.ekerins.deepzoom.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

private fun tileKey(level: Int, tx: Int, ty: Int): Long =
    (level.toLong() shl 48) or (ty.toLong() shl 24) or tx.toLong()

/**
 * Reads and decodes tiles from a pyramid's pack file, keeps recently used
 * tiles in memory, and loads requested tiles on background threads.
 */
class TileStore(packFile: File, val index: PyramidIndex, cacheBytes: Int, private val onLoaded: () -> Unit) {
    private val raf = RandomAccessFile(packFile, "r")
    private val channel: FileChannel = raf.channel
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val cache = object : LruCache<Long, Bitmap>(cacheBytes) {
        override fun sizeOf(key: Long, value: Bitmap) = value.allocationByteCount
    }

    /** The coarsest levels are kept permanently, so there is always something to draw. */
    private val pinned = HashMap<Long, Bitmap>()

    private val lock = Any()
    private val wanted = ArrayDeque<Long>()
    private val inFlight = HashSet<Long>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var closed = false

    init {
        repeat(WORKERS) { scope.launch { work() } }
    }

    /** Decode the top levels synchronously (they are small). */
    fun pinCoarseLevels(maxTiles: Int = 16) {
        for (level in index.levels.indices.reversed()) {
            val lv = index.levels[level]
            if (pinned.size + lv.tilesX * lv.tilesY > maxTiles && pinned.isNotEmpty()) break
            for (ty in 0 until lv.tilesY) for (tx in 0 until lv.tilesX) {
                decode(level, tx, ty)?.let { pinned[tileKey(level, tx, ty)] = it }
            }
        }
    }

    fun get(level: Int, tx: Int, ty: Int): Bitmap? {
        val k = tileKey(level, tx, ty)
        return pinned[k] ?: cache.get(k)
    }

    /** Replace the queue of tiles to load (first = most wanted). */
    fun request(tiles: List<TileRef>) {
        synchronized(lock) {
            wanted.clear()
            for (t in tiles) {
                val k = tileKey(t.level, t.tx, t.ty)
                if (!pinned.containsKey(k) && cache.get(k) == null && k !in inFlight) wanted.addLast(k)
            }
        }
        if (tiles.isNotEmpty()) wake.trySend(Unit)
    }

    private suspend fun work() {
        while (scope.isActive && !closed) {
            val k = synchronized(lock) {
                val next = wanted.removeFirstOrNull()
                if (next != null) inFlight.add(next)
                next
            }
            if (k == null) {
                wake.receive()
                continue
            }
            if (synchronized(lock) { wanted.isNotEmpty() }) wake.trySend(Unit)  // let another worker help
            val level = (k ushr 48).toInt()
            val ty = ((k ushr 24) and 0xFFFFFF).toInt()
            val tx = (k and 0xFFFFFF).toInt()
            val bmp = try { decode(level, tx, ty) } catch (_: Exception) { null }
            synchronized(lock) { inFlight.remove(k) }
            if (bmp != null && !closed) {
                cache.put(k, bmp)
                onLoaded()
            }
        }
    }

    private fun decode(level: Int, tx: Int, ty: Int): Bitmap? {
        if (closed) return null
        val lv = index.levels[level]
        val len = lv.length(tx, ty)
        if (len <= 0) return null
        val bytes = ByteArray(len)
        val buf = ByteBuffer.wrap(bytes)
        var pos = lv.offset(tx, ty)
        while (buf.hasRemaining()) {
            val n = channel.read(buf, pos)
            if (n < 0) return null
            pos += n
        }
        val opts = BitmapFactory.Options().apply {
            // Hardware bitmaps live in GPU memory and draw without re-uploading.
            // (Debug builds use ordinary bitmaps so emulator tests can draw screenshots in software.)
            inPreferredConfig = if (com.ekerins.deepzoom.BuildConfig.DEBUG) Bitmap.Config.ARGB_8888 else Bitmap.Config.HARDWARE
        }
        return BitmapFactory.decodeByteArray(bytes, 0, len, opts)
    }

    fun close() {
        closed = true
        scope.cancel()
        try { raf.close() } catch (_: Exception) {}
        cache.evictAll()
        pinned.clear()
    }

    companion object {
        const val WORKERS = 3
    }
}
