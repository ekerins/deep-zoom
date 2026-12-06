package com.ekerins.deepzoom.build

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.ekerins.deepzoom.library.Library
import com.ekerins.deepzoom.library.PyramidMeta
import com.ekerins.deepzoom.library.SourceInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

enum class JobStatus { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

data class JobState(
    val key: String,
    val name: String,
    val sourceBytes: Long,
    val status: JobStatus,
    val phase: Int = 0,
    val rowsDone: Long = 0,
    val totalRows: Long = 0,
    val tilesDone: Long = 0,
    val totalTiles: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val format: Int = 0,
    val progressive: Boolean = false,
    val levels: Int = 0,
    val elapsedMs: Long = 0,
    val etaMs: Long? = null,
    val error: String? = null,
) {
    val active get() = status == JobStatus.QUEUED || status == JobStatus.RUNNING

    /**
     * Fraction done: the average of rows read (moves from the very start) and
     * tiles written (lags by up to a band of rows, but reaches 1 only when done).
     */
    val fraction: Float
        get() = when {
            status == JobStatus.DONE -> 1f
            totalRows > 0 && totalTiles > 0 ->
                ((rowsDone.toFloat() / totalRows + tilesDone.toFloat() / totalTiles) / 2f).coerceIn(0f, 1f)
            else -> 0f
        }

    /** True once there is real progress to show as a percentage. */
    val measurable get() = status == JobStatus.RUNNING && totalTiles > 0 && (rowsDone > 0 || tilesDone > 0)
}

/**
 * Runs pyramid builds one at a time on a background thread, publishing
 * progress for the UI and the foreground service's notification.
 */
object BuildManager {
    const val TILE_SIZE = 512
    const val JPEG_QUALITY = 90

    private class Request(val key: String, val uri: Uri, val info: SourceInfo, val pfd: ParcelFileDescriptor)

    private lateinit var app: Context
    private lateinit var library: Library
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<Request>(Channel.UNLIMITED)
    private val handles = ConcurrentHashMap<String, Long>()
    private val cancelled = ConcurrentHashMap.newKeySet<String>()
    private val _jobs = MutableStateFlow<Map<String, JobState>>(emptyMap())
    val jobs: StateFlow<Map<String, JobState>> = _jobs

    @Synchronized
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        library = Library(app)
        library.cleanIncomplete(emptySet())
        scope.launch {
            for (req in queue) run(req)
        }
    }

    fun isActive(key: String) = _jobs.value[key]?.active == true

    /** Queue a build. The file descriptor is owned (and closed) by the manager from here on. */
    fun enqueue(key: String, uri: Uri, info: SourceInfo, pfd: ParcelFileDescriptor) {
        if (isActive(key)) {
            pfd.close()
            return
        }
        cancelled.remove(key)
        _jobs.update { it + (key to JobState(key, info.name, info.size, JobStatus.QUEUED)) }
        ContextCompat.startForegroundService(app, Intent(app, BuildService::class.java))
        queue.trySend(Request(key, uri, info, pfd))
    }

    fun cancel(key: String) {
        cancelled.add(key)
        handles[key]?.let { NativeBuilder.cancel(it) }
        _jobs.update { m ->
            val j = m[key]
            if (j != null && j.status == JobStatus.QUEUED) m + (key to j.copy(status = JobStatus.CANCELLED)) else m
        }
    }

    fun cancelAll() = _jobs.value.values.filter { it.active }.forEach { cancel(it.key) }

    /** Forget a finished, failed or cancelled job. */
    fun dismiss(key: String) {
        _jobs.update { m -> if (m[key]?.active == true) m else m - key }
    }

    private fun set(key: String, f: (JobState) -> JobState) {
        _jobs.update { m -> m[key]?.let { m + (key to f(it)) } ?: m }
    }

    private fun threads() = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 8)

    private fun memoryBudget(): Long {
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return (mi.totalMem / 4).coerceIn(256L shl 20, 1536L shl 20)
    }

    private suspend fun run(req: Request) {
        val key = req.key
        if (key in cancelled) {
            req.pfd.close()
            set(key) { it.copy(status = JobStatus.CANCELLED) }
            return
        }
        val dir = library.dir(key)
        dir.deleteRecursively()
        dir.mkdirs()
        val pack = library.packFile(key)
        val index = library.indexFile(key)
        val h = NativeBuilder.create()
        handles[key] = h
        val start = SystemClock.elapsedRealtime()
        set(key) { it.copy(status = JobStatus.RUNNING) }
        val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DeepZoom:build").apply { acquire(2 * 60 * 60 * 1000L) }
        val p = LongArray(NativeBuilder.P_COUNT)
        var smoothedEta: Double? = null
        fun publish() {
            NativeBuilder.progress(h, p)
            val elapsed = SystemClock.elapsedRealtime() - start
            val total = p[NativeBuilder.P_TOTAL_TILES]
            val rows = p[NativeBuilder.P_TOTAL_ROWS]
            val f = if (total > 0 && rows > 0)
                (p[NativeBuilder.P_ROWS].toDouble() / rows + p[NativeBuilder.P_TILES].toDouble() / total) / 2 else 0.0
            if (f > 0.02 && elapsed > 1500) {
                val raw = elapsed * (1 - f) / f
                smoothedEta = smoothedEta?.let { 0.8 * it + 0.2 * raw } ?: raw
            }
            set(key) {
                it.copy(
                    phase = p[NativeBuilder.P_PHASE].toInt(),
                    rowsDone = p[NativeBuilder.P_ROWS], totalRows = p[NativeBuilder.P_TOTAL_ROWS],
                    tilesDone = p[NativeBuilder.P_TILES], totalTiles = total,
                    width = p[NativeBuilder.P_WIDTH].toInt(), height = p[NativeBuilder.P_HEIGHT].toInt(),
                    format = p[NativeBuilder.P_FORMAT].toInt(), progressive = p[NativeBuilder.P_PROGRESSIVE] != 0L,
                    levels = p[NativeBuilder.P_LEVELS].toInt(),
                    elapsedMs = elapsed, etaMs = smoothedEta?.toLong(),
                )
            }
        }
        val poller = scope.launch {
            while (isActive) {
                delay(150)
                publish()
            }
        }
        val rc = try {
            NativeBuilder.build(
                h, req.pfd.fd, pack.absolutePath, index.absolutePath,
                TILE_SIZE, JPEG_QUALITY, threads(), memoryBudget(),
            )
        } catch (t: Throwable) {
            -2
        }
        poller.cancel()
        publish()
        try { req.pfd.close() } catch (_: Exception) {}
        val elapsed = SystemClock.elapsedRealtime() - start
        when (rc) {
            0 -> {
                val now = System.currentTimeMillis()
                val meta = PyramidMeta(
                    key = key, name = req.info.name, uri = req.uri.toString(),
                    sourceBytes = req.info.size, sourceModified = req.info.modified,
                    width = p[NativeBuilder.P_WIDTH].toInt(), height = p[NativeBuilder.P_HEIGHT].toInt(),
                    format = if (p[NativeBuilder.P_FORMAT] == 2L) "PNG" else "JPEG",
                    hasAlpha = p[NativeBuilder.P_ALPHA] != 0L, isGray = p[NativeBuilder.P_GRAY] != 0L,
                    progressive = p[NativeBuilder.P_PROGRESSIVE] != 0L,
                    orientation = p[NativeBuilder.P_ORIENTATION].toInt().coerceIn(1, 8),
                    levels = p[NativeBuilder.P_LEVELS].toInt(), tileSize = TILE_SIZE,
                    tiles = p[NativeBuilder.P_TOTAL_TILES], packBytes = pack.length(),
                    buildSeconds = elapsed / 1000.0, builtAt = now, lastOpened = now,
                )
                try {
                    library.save(meta)
                    set(key) { it.copy(status = JobStatus.DONE, elapsedMs = elapsed, etaMs = 0) }
                } catch (e: Exception) {
                    dir.deleteRecursively()
                    set(key) { it.copy(status = JobStatus.FAILED, error = "Could not save: ${e.message}") }
                }
            }
            1 -> {
                dir.deleteRecursively()
                set(key) { it.copy(status = JobStatus.CANCELLED) }
            }
            else -> {
                val msg = if (rc == -2) "The tile builder failed to start." else NativeBuilder.error(h).ifBlank { "Unknown error" }
                dir.deleteRecursively()
                set(key) { it.copy(status = JobStatus.FAILED, error = msg) }
            }
        }
        handles.remove(key)
        NativeBuilder.destroy(h)
        if (wake.isHeld) wake.release()
    }
}
