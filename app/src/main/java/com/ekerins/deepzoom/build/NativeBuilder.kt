package com.ekerins.deepzoom.build

/** JNI wrapper for the native pyramid builder (app/src/main/cpp). */
object NativeBuilder {
    init {
        System.loadLibrary("deepzoom")
    }

    const val PHASE_OPENING = 1
    const val PHASE_BUILDING = 2
    const val PHASE_FINISHING = 3
    const val PHASE_DONE = 4
    const val PHASE_ERROR = 5
    const val PHASE_CANCELLED = 6

    /** Indices into the array filled by [progress]. */
    const val P_PHASE = 0
    const val P_ROWS = 1
    const val P_TOTAL_ROWS = 2
    const val P_TILES = 3
    const val P_TOTAL_TILES = 4
    const val P_WIDTH = 5
    const val P_HEIGHT = 6
    const val P_ALPHA = 7
    const val P_GRAY = 8
    const val P_FORMAT = 9
    const val P_PROGRESSIVE = 10
    const val P_LEVELS = 11
    const val P_ORIENTATION = 12
    const val P_COUNT = 13

    @JvmStatic external fun create(): Long
    @JvmStatic external fun destroy(handle: Long)
    @JvmStatic external fun cancel(handle: Long)
    @JvmStatic external fun progress(handle: Long, out: LongArray)
    @JvmStatic external fun error(handle: Long): String

    /** Blocks until finished. Returns 0 on success, 1 if cancelled, -1 on error. */
    @JvmStatic external fun build(
        handle: Long, fd: Int, packPath: String, indexPath: String,
        tileSize: Int, quality: Int, threads: Int, maxMemory: Long,
    ): Int
}
