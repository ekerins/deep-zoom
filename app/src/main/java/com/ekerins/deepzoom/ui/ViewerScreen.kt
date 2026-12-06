package com.ekerins.deepzoom.ui

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ekerins.deepzoom.AppViewModel
import com.ekerins.deepzoom.build.BuildManager
import com.ekerins.deepzoom.build.JobState
import com.ekerins.deepzoom.build.JobStatus
import com.ekerins.deepzoom.build.NativeBuilder
import com.ekerins.deepzoom.library.Library
import com.ekerins.deepzoom.library.PyramidMeta
import com.ekerins.deepzoom.viewer.PyramidIndex
import com.ekerins.deepzoom.viewer.TileRef
import com.ekerins.deepzoom.viewer.TileStore
import com.ekerins.deepzoom.viewer.ViewMath
import com.ekerins.deepzoom.viewer.ViewerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

@Composable
fun ViewerScreen(vm: AppViewModel, key: String) {
    val jobs by BuildManager.jobs.collectAsStateWithLifecycle()
    val job = jobs[key]
    var meta by remember(key) { mutableStateOf<PyramidMeta?>(null) }
    var checked by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key, job?.status) {
        meta = withContext(Dispatchers.IO) { vm.library.meta(key) }
        checked = true
    }
    val m = meta
    when {
        m != null -> TiledViewer(m, vm.library, onBack = { vm.back() })
        job != null && job.active -> BuildProgress(job, onCancel = { BuildManager.cancel(key) }, onBack = { vm.back() })
        job?.status == JobStatus.FAILED -> Message(
            "Couldn't build the tiles", job.error ?: "Unknown error", onBack = { vm.back() },
        )
        job?.status == JobStatus.CANCELLED -> LaunchedEffect(Unit) { vm.back() }
        checked && job == null -> Message("Not found", "This picture's tiles aren't in the library any more.", onBack = { vm.back() })
        else -> Box(Modifier.fillMaxSize().background(Color.Black))
    }
}

/** Shown the instant a picture is chosen, until its tiles open or start building. */
@Composable
fun OpeningScreen(name: String?) {
    Box(Modifier.fillMaxSize().background(Color.Black).padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(max = 480.dp)) {
            CircularProgressIndicator(color = Accent, modifier = Modifier.size(44.dp))
            Spacer(Modifier.height(20.dp))
            Text("Opening image…", style = MaterialTheme.typography.titleMedium)
            if (name != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    name, color = TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun Message(title: String, text: String, onBack: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(max = 480.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            Text(text, color = TextSecondary, textAlign = TextAlign.Center)
            Spacer(Modifier.height(24.dp))
            Button(onClick = onBack) { Text("Back to library") }
        }
    }
}

// ------------------------------------------------------------------ build progress

@Composable
private fun BuildProgress(job: JobState, onCancel: () -> Unit, onBack: () -> Unit) {
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        run {
            Column(
                Modifier.widthIn(max = 520.dp).padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Preparing for deep zoom", color = TextSecondary, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                Text(
                    job.name, style = MaterialTheme.typography.titleLarge, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                val desc = if (job.width > 0) {
                    formatPixels(job.width, job.height) + " · " + when (job.format) {
                        2 -> if (job.progressive) "PNG (interlaced)" else "PNG"
                        else -> if (job.progressive) "JPEG (progressive)" else "JPEG"
                    }
                } else "Reading the file…"
                Text(desc, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(24.dp))
                val determinate = job.measurable
                if (determinate) {
                    LinearProgressIndicator(progress = { job.fraction }, modifier = Modifier.fillMaxWidth().height(6.dp))
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(6.dp))
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        when {
                            job.status == JobStatus.QUEUED -> "Waiting to start…"
                            job.phase == NativeBuilder.PHASE_FINISHING -> "Finishing…"
                            determinate -> "${(job.fraction * 100).toInt()}%"
                            job.progressive && job.width > 0 -> "Decoding the whole file first…"
                            else -> "Starting…"
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.weight(1f))
                    job.etaMs?.let { if (determinate) Text("about ${formatDuration(it)} left", color = TextSecondary) }
                }
                Spacer(Modifier.height(18.dp))
                if (job.status == JobStatus.RUNNING && job.totalRows > 0) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Detail("Rows read", "%,d of %,d".format(job.rowsDone, job.totalRows))
                        Detail("Tiles made", "%,d of %,d · %d zoom levels".format(job.tilesDone, job.totalTiles, job.levels))
                        Detail("Time so far", formatDuration(job.elapsedMs))
                        if (job.elapsedMs > 500 && job.rowsDone > 0) {
                            val mps = job.rowsDone * job.width / 1e6 / (job.elapsedMs / 1000.0)
                            Detail("Speed", "%.0f megapixels a second".format(mps))
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                }
                if (job.progressive && job.format == 1 && job.rowsDone == 0L && job.width > 0) {
                    Text(
                        "Progressive JPEGs have to be decoded completely before tiling can start, which takes longer and needs more memory.",
                        color = TextSecondary, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(12.dp))
                }
                Text(
                    "This only happens the first time you open a picture. You can leave the app: building carries on " +
                        "and a notification says when it's ready.",
                    color = TextSecondary, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(22.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = onCancel) { Text("Cancel") }
                    TextButton(onClick = onBack) { Text("Back to library") }
                }
            }
        }
    }
}

@Composable
private fun Detail(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

// ------------------------------------------------------------------ tiled viewer

private fun tileCacheBytes(context: Context): Int {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val mi = ActivityManager.MemoryInfo()
    am.getMemoryInfo(mi)
    return (mi.totalMem / 24).coerceIn(128L shl 20, 320L shl 20).toInt()
}

private class StoreHolder {
    var store: TileStore? = null
}

@Composable
private fun TiledViewer(meta: PyramidMeta, library: Library, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember(meta.key) { ViewerState(meta.width, meta.height, meta.orientation, scope) }
    val holder = remember(meta.key) { StoreHolder() }
    var store by remember(meta.key) { mutableStateOf<TileStore?>(null) }
    var error by remember(meta.key) { mutableStateOf<String?>(null) }
    var tick by remember(meta.key) { mutableIntStateOf(0) }
    var overlays by remember { mutableStateOf(true) }
    var showInfo by remember { mutableStateOf(false) }

    LaunchedEffect(meta.key) {
        try {
            val s = withContext(Dispatchers.IO) {
                val idx = PyramidIndex.load(library.indexFile(meta.key))
                TileStore(library.packFile(meta.key), idx, tileCacheBytes(context)) { tick++ }.also { it.pinCoarseLevels() }
            }
            holder.store = s
            store = s
        } catch (e: Exception) {
            error = e.message ?: "Couldn't read the tiles"
        }
    }
    DisposableEffect(meta.key) {
        onDispose { holder.store?.close() }
    }

    // Hide the system bars along with the overlays, for a full-screen picture.
    val view = LocalView.current
    DisposableEffect(overlays) {
        val window = (context as? ComponentActivity)?.window
        if (window != null) {
            val ctl = WindowCompat.getInsetsController(window, view)
            ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (overlays) ctl.show(WindowInsetsCompat.Type.systemBars()) else ctl.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (window != null) WindowCompat.getInsetsController(window, view).show(WindowInsetsCompat.Type.systemBars())
        }
    }

    error?.let {
        Message("Couldn't open the tiles", it, onBack)
        return
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val s = store
        if (s == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(36.dp), color = Accent)
        } else {
            TileCanvas(state, s, tick, Modifier.fillMaxSize()
                .onSizeChanged { state.onSize(it.width.toFloat(), it.height.toFloat()) }
                .pointerInput(state) {
                    detectTapGestures(
                        onTap = { overlays = !overlays },
                        onDoubleTap = { p -> state.doubleTap(p) },
                    )
                }
                .pointerInput(state) { transformGestures(state) })
        }

        AnimatedVisibility(overlays, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent)))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(meta.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(formatPixels(meta.width, meta.height), color = Color(0xFFB8C4CE), style = MaterialTheme.typography.labelSmall)
                }
                IconButton(onClick = { showInfo = true }) { Icon(Icons.Filled.Info, "Details", tint = Color.White) }
            }
        }

        val st = store
        if (st != null && state.viewW > 0f) {
            val zoomedIn = state.t.scale > state.fitScale * 1.3f
            AnimatedVisibility(
                overlays && zoomedIn, enter = fadeIn(), exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.End))
                    .padding(top = 60.dp, end = 12.dp),
            ) {
                MiniMap(state, st)
            }
        }

        AnimatedVisibility(overlays, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Row(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal).union(WindowInsets.safeBottom),
                    )
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val level = ViewMath.chooseLevel(state.t.scale, meta.levels)
                Column(Modifier.weight(1f)) {
                    Text(ViewMath.zoomLabel(state.t.scale), color = Color.White, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Level ${level + 1} of ${meta.levels}" + if (level == 0) " (full detail)" else "",
                        color = Color(0xFFB8C4CE), style = MaterialTheme.typography.labelSmall,
                    )
                }
                OutlinedButton(onClick = { state.animateFit() }) { Text("Fit", color = Color.White) }
                Spacer(Modifier.size(10.dp))
                OutlinedButton(onClick = { state.animateZoomTo(1f, state.viewW / 2, state.viewH / 2) }) {
                    Text("100%", color = Color.White)
                }
            }
        }
    }
    if (showInfo) InfoDialog(meta) { showInfo = false }
}

/** Pinch to zoom, drag to pan, fling. Taps are left for detectTapGestures. */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.transformGestures(state: ViewerState) {
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        state.stopAnimation()
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var moving = false
        var multi = false
        var travel = 0f
        while (true) {
            val ev = awaitPointerEvent()
            val pressed = ev.changes.filter { it.pressed }
            if (pressed.isEmpty()) break
            if (pressed.size > 1) multi = true
            val zoom = ev.calculateZoom()
            val pan = ev.calculatePan()
            if (!moving) {
                travel += pan.getDistance()
                if (travel > slop || (multi && zoom != 1f)) moving = true
            }
            if (moving) {
                val c = ev.calculateCentroid(useCurrent = true)
                if (zoom != 1f && c.isSpecified) state.zoomBy(c.x, c.y, zoom)
                state.panBy(pan.x, pan.y)
                ev.changes.forEach { if (it.positionChanged()) it.consume() }
            }
            if (!multi && pressed.size == 1) tracker.addPosition(pressed[0].uptimeMillis, pressed[0].position)
        }
        if (moving && !multi) state.fling(tracker.calculateVelocity())
    }
}

@Composable
private fun TileCanvas(state: ViewerState, store: TileStore, tick: Int, modifier: Modifier) {
    val idx = store.index
    val paint = remember { Paint().apply { isAntiAlias = false } }
    val matrix = remember { Matrix() }
    val src = remember { Rect() }
    val dst = remember { RectF() }
    Canvas(modifier) {
        @Suppress("UNUSED_EXPRESSION") tick  // redraw when tiles arrive
        val t = state.t
        if (state.viewW <= 0f) return@Canvas
        val o = state.orient
        val levels = idx.levels.size
        val level = ViewMath.chooseLevel(t.scale, levels)
        val rect = ViewMath.visibleImageRect(t, o, idx.width, idx.height, size.width, size.height) ?: return@Canvas
        val wanted = ArrayList<TileRef>(ViewMath.tilesFor(rect, level, idx.levels[level], idx.tileSize))
        // Then the next coarser level, so zooming out is smooth too.
        if (level + 1 < levels) wanted += ViewMath.tilesFor(rect, level + 1, idx.levels[level + 1], idx.tileSize)
        store.request(wanted)

        // Pixels stay crisp (no smoothing) once each image pixel is two or more screen pixels.
        paint.isFilterBitmap = t.scale < 2f
        val T = idx.tileSize

        fun draw(lv: Int, tx: Int, ty: Int, bmp: Bitmap, l: Int, tp: Int, r: Int, b: Int) {
            val f = (1 shl lv).toFloat()
            src.set(l, tp, r, b)
            dst.set((tx * T + l) * f, (ty * T + tp) * f, (tx * T + r) * f, (ty * T + b) * f)
            drawIntoCanvas { it.nativeCanvas.drawBitmap(bmp, src, dst, paint) }
        }

        drawIntoCanvas { c ->
            val nc = c.nativeCanvas
            nc.save()
            matrix.setValues(
                floatArrayOf(
                    o.a * t.scale, o.b * t.scale, o.c * t.scale + t.tx,
                    o.d * t.scale, o.e * t.scale, o.f * t.scale + t.ty,
                    0f, 0f, 1f,
                ),
            )
            nc.concat(matrix)
            nc.clipRect(0f, 0f, idx.width.toFloat(), idx.height.toFloat())
        }
        // 1. The coarsest level everywhere, so there are never holes.
        val top = levels - 1
        val topLv = idx.levels[top]
        for (ty in 0 until topLv.tilesY) for (tx in 0 until topLv.tilesX) {
            store.get(top, tx, ty)?.let { draw(top, tx, ty, it, 0, 0, it.width, it.height) }
        }
        // 2. Each visible tile at the wanted level, or the best coarser tile we have for its area.
        if (level < top) {
            for (ref in wanted) {
                if (ref.level != level) continue
                val bmp = store.get(level, ref.tx, ref.ty)
                if (bmp != null) {
                    draw(level, ref.tx, ref.ty, bmp, 0, 0, bmp.width, bmp.height)
                    continue
                }
                for (d in 1..min(8, top - level - 1)) {
                    val ax = ref.tx shr d
                    val ay = ref.ty shr d
                    val anc = store.get(level + d, ax, ay) ?: continue
                    val part = T shr d
                    val l = (ref.tx - (ax shl d)) * part
                    val tp = (ref.ty - (ay shl d)) * part
                    val r = min(l + part, anc.width)
                    val b = min(tp + part, anc.height)
                    if (r > l && b > tp) draw(level + d, ax, ay, anc, l, tp, r, b)
                    break
                }
            }
        }
        drawIntoCanvas { it.nativeCanvas.restore() }
    }
}

/** Overview of the whole picture with the visible area outlined; tap or drag to move there. */
@Composable
private fun MiniMap(state: ViewerState, store: TileStore) {
    val density = LocalDensity.current
    val maxPx = with(density) { 132.dp.toPx() }
    val k = min(maxPx / state.dispW, maxPx / state.dispH)
    val wDp = with(density) { (state.dispW * k).toDp() }
    val hDp = with(density) { (state.dispH * k).toDp() }
    val idx = store.index
    val top = idx.levels.size - 1
    val paint = remember { Paint().apply { isFilterBitmap = true } }
    val matrix = remember { Matrix() }
    fun move(p: Offset) = state.centreOn(p.x / k, p.y / k)
    Canvas(
        Modifier.size(wDp, hDp).clip(RoundedCornerShape(6.dp)).border(1.dp, Color(0x99FFFFFF), RoundedCornerShape(6.dp))
            .background(Color(0xFF0A0D11))
            .pointerInput(state) { detectTapGestures { move(it) } }
            .pointerInput(state) { detectDragGestures { change, _ -> change.consume(); move(change.position) } },
    ) {
        val o = state.orient
        drawIntoCanvas { c ->
            val nc = c.nativeCanvas
            nc.save()
            matrix.setValues(floatArrayOf(o.a * k, o.b * k, o.c * k, o.d * k, o.e * k, o.f * k, 0f, 0f, 1f))
            nc.concat(matrix)
            val lv = idx.levels[top]
            val f = (1 shl top).toFloat()
            for (ty in 0 until lv.tilesY) for (tx in 0 until lv.tilesX) {
                val bmp = store.get(top, tx, ty) ?: continue
                val x0 = tx * idx.tileSize * f
                val y0 = ty * idx.tileSize * f
                nc.drawBitmap(bmp, null, RectF(x0, y0, x0 + bmp.width * f, y0 + bmp.height * f), paint)
            }
            nc.restore()
        }
        val t = state.t
        val l = max(0f, t.toDisplayX(0f)) * k
        val tp = max(0f, t.toDisplayY(0f)) * k
        val r = min(state.dispW.toFloat(), t.toDisplayX(state.viewW)) * k
        val b = min(state.dispH.toFloat(), t.toDisplayY(state.viewH)) * k
        drawRect(
            Color(0xFFFFC46B), topLeft = Offset(l, tp),
            size = androidx.compose.ui.geometry.Size(max(2f, r - l), max(2f, b - tp)), style = Stroke(width = 2.dp.toPx()),
        )
    }
}
