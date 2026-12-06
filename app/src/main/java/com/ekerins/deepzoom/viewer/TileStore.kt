package com.ekerins.deepzoom.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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

/**
 * Reads and decodes tiles from a pyramid's pack file on background threads and
 * hands them to a [listener] (the OpenGL renderer, which keeps them as textures).
 * The coarsest levels are decoded up front and kept, for the overview map and so
 * there is always something to draw.
 */
class TileStore(packFile: File, val index: PyramidIndex) {
    private val raf = RandomAccessFile(packFile, "r")
    private val channel: FileChannel = raf.channel
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val pinned = HashMap<Long, Bitmap>()

    /** Called on a background thread with each loaded tile; the receiver owns the bitmap. */
    @Volatile var listener: ((Long, Bitmap) -> Unit)? = null

    private val lock = Any()
    private val wanted = ArrayDeque<Long>()
    private val inFlight = HashSet<Long>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var closed = false

    init {
        repeat(WORKERS) { scope.launch { work() } }
    }

    /** Decode the top levels synchronously (they are small). Call before use. */
    fun pinCoarseLevels(maxTiles: Int = 16) {
        for (level in index.levels.indices.reversed()) {
            val lv = index.levels[level]
            if (pinned.size + lv.tilesX * lv.tilesY > maxTiles && pinned.isNotEmpty()) break
            for (ty in 0 until lv.tilesY) for (tx in 0 until lv.tilesX) {
                decode(level, tx, ty)?.let { pinned[key(level, tx, ty)] = it }
            }
        }
    }

    /** The always-kept coarse tiles (not to be recycled by the caller). */
    val pinnedTiles: Map<Long, Bitmap> get() = pinned

    fun get(level: Int, tx: Int, ty: Int): Bitmap? = pinned[key(level, tx, ty)]

    /** Replace the queue of tiles to load (first = most wanted), skipping those the caller already has. */
    fun request(tiles: List<TileRef>, has: (Long) -> Boolean) {
        var any = false
        synchronized(lock) {
            wanted.clear()
            for (t in tiles) {
                val k = key(t.level, t.tx, t.ty)
                if (!pinned.containsKey(k) && k !in inFlight && !has(k)) {
                    wanted.addLast(k)
                    any = true
                }
            }
        }
        if (any) wake.trySend(Unit)
    }

    /** Nothing queued or loading (for tests). */
    fun isIdle(): Boolean = synchronized(lock) { wanted.isEmpty() && inFlight.isEmpty() }

    /** Decode a tile on the calling thread (used for off-screen rendering in tests). */
    fun decodeNow(k: Long): Bitmap? = pinned[k] ?: try { decode(levelOf(k), txOf(k), tyOf(k)) } catch (_: Exception) { null }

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
            val bmp = try { decode(levelOf(k), txOf(k), tyOf(k)) } catch (_: Exception) { null }
            val l = listener
            if (bmp != null) {
                if (l != null && !closed) l(k, bmp) else bmp.recycle()
            }
            synchronized(lock) { inFlight.remove(k) }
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
        // Ordinary (CPU) bitmaps: the renderer uploads them as OpenGL textures and frees them.
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        return BitmapFactory.decodeByteArray(bytes, 0, len, opts)
    }

    fun close() {
        closed = true
        listener = null
        scope.cancel()
        try { raf.close() } catch (_: Exception) {}
    }

    companion object {
        const val WORKERS = 3

        fun key(level: Int, tx: Int, ty: Int): Long = (level.toLong() shl 48) or (ty.toLong() shl 24) or tx.toLong()
        fun levelOf(k: Long) = (k ushr 48).toInt()
        fun tyOf(k: Long) = ((k ushr 24) and 0xFFFFFF).toInt()
        fun txOf(k: Long) = (k and 0xFFFFFF).toInt()
    }
}
