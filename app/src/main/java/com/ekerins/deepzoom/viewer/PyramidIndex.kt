package com.ekerins.deepzoom.viewer

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One level of the pyramid: level 0 is full size, each next level is half the size. */
class LevelInfo(
    val width: Int,
    val height: Int,
    val tilesX: Int,
    val tilesY: Int,
    private val offsets: LongArray,
    private val lengths: IntArray,
) {
    fun offset(tx: Int, ty: Int): Long = offsets[ty * tilesX + tx]
    fun length(tx: Int, ty: Int): Int = lengths[ty * tilesX + tx]
}

/** The index file written by the native builder (see builder.h for the layout). */
class PyramidIndex(
    val width: Int,
    val height: Int,
    val tileSize: Int,
    val hasAlpha: Boolean,
    val isGray: Boolean,
    val format: Int,
    val progressive: Boolean,
    val orientation: Int,
    val levels: List<LevelInfo>,
) {
    val tileCount: Long get() = levels.sumOf { it.tilesX.toLong() * it.tilesY }

    companion object {
        const val FORMAT_JPEG = 1
        const val FORMAT_PNG = 2

        fun load(file: File): PyramidIndex = parse(file.readBytes())

        fun parse(bytes: ByteArray): PyramidIndex {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(bytes.size >= 40) { "Index file is too short" }
            val magic = String(bytes, 0, 4, Charsets.US_ASCII)
            require(magic == "DZIX") { "Not a Deep Zoom index" }
            b.position(4)
            val version = b.int
            require(version == 1) { "Unsupported index version $version" }
            val width = b.int
            val height = b.int
            val tile = b.int
            val nLevels = b.int
            val flags = b.int
            val format = b.int
            val progressive = b.int
            val orientation = b.int.takeIf { it in 1..8 } ?: 1
            require(width > 0 && height > 0 && tile > 0 && nLevels in 1..40) { "Corrupt index" }
            val levels = ArrayList<LevelInfo>(nLevels)
            repeat(nLevels) {
                val w = b.int
                val h = b.int
                val tx = b.int
                val ty = b.int
                val n = tx.toLong() * ty
                require(n in 1..50_000_000L && b.remaining() >= n * 12) { "Corrupt index" }
                val offsets = LongArray(n.toInt())
                val lengths = IntArray(n.toInt())
                for (i in 0 until n.toInt()) {
                    offsets[i] = b.long
                    lengths[i] = b.int
                }
                levels.add(LevelInfo(w, h, tx, ty, offsets, lengths))
            }
            return PyramidIndex(
                width, height, tile, (flags and 1) != 0, (flags and 2) != 0, format, progressive != 0, orientation, levels,
            )
        }
    }
}
