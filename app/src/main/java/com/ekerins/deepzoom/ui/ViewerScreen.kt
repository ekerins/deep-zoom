package com.ekerins.deepzoom.ui

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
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
import androidx.activity.compose.BackHandler
import android.opengl.GLSurfaceView
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ekerins.deepzoom.viewer.AdjustControl
import com.ekerins.deepzoom.viewer.Adjustments
import com.ekerins.deepzoom.viewer.DebugHooks
import com.ekerins.deepzoom.viewer.FrameParams
import com.ekerins.deepzoom.viewer.TileRenderer
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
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
    // (key, its meta) once looked up. Kept across keys so that after a swipe the old picture
    // stays on screen (slid off, with the new one's preview in its place) until the new one is read.
    var loaded by remember { mutableStateOf<Pair<String, PyramidMeta?>?>(null) }
    LaunchedEffect(key, job?.status) {
        loaded = key to withContext(Dispatchers.IO) { vm.library.meta(key) }
    }
    val cur = loaded?.takeIf { it.first == key }
    val checked = cur != null
    val swiping = vm.handoff?.first == key
    val m = cur?.second ?: loaded?.second?.takeIf { !checked && swiping }
    when {
        m != null -> TiledViewer(m, vm, onBack = { vm.back() })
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

/** Memory allowed for tile textures. */
private fun textureBudget(context: Context): Long {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val mi = ActivityManager.MemoryInfo()
    am.getMemoryInfo(mi)
    return (mi.totalMem / 24).coerceIn(128L shl 20, 320L shl 20)
}

private class StoreHolder {
    var store: TileStore? = null
}

private class GlHolder {
    var view: GLSurfaceView? = null
}

/** Counts of channel values (R, G and B together) in the coarsest level, for the levels histogram. */
private fun histogramOf(store: TileStore): IntArray {
    val h = IntArray(256)
    val top = store.index.levels.size - 1
    for ((k, b) in store.pinnedTiles) {
        if (TileStore.levelOf(k) != top) continue
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        for (c in px) {
            if ((c ushr 24) == 0) continue
            h[(c shr 16) and 255]++
            h[(c shr 8) and 255]++
            h[c and 255]++
        }
    }
    return h
}

@Composable
private fun TiledViewer(meta: PyramidMeta, vm: AppViewModel, onBack: () -> Unit) {
    val library = vm.library
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember(meta.key) { ViewerState(meta.width, meta.height, meta.orientation, scope) }
    val holder = remember(meta.key) { StoreHolder() }
    var store by remember(meta.key) { mutableStateOf<TileStore?>(null) }
    var error by remember(meta.key) { mutableStateOf<String?>(null) }
    var overlays by remember { mutableStateOf(true) }
    var showInfo by remember { mutableStateOf(false) }
    var adj by remember(meta.key) { mutableStateOf(Adjustments()) }
    var adjustOpen by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<AdjustControl?>(null) }
    var histogram by remember(meta.key) { mutableStateOf<IntArray?>(null) }
    // The pictures either side in the library (-1 before, 1 after), with small previews for swiping.
    var neighbours by remember(meta.key) { mutableStateOf<Map<Int, Neighbour>>(emptyMap()) }
    // Preview handed over by the swipe that opened this picture, shown until the GPU has drawn it.
    val handoff = remember(meta.key) { vm.handoff?.takeIf { it.first == meta.key }?.second }
    var glReady by remember(meta.key) { mutableStateOf(false) }
    LaunchedEffect(glReady) { if (glReady && vm.handoff?.first == meta.key) vm.handoff = null }

    LaunchedEffect(meta.key) {
        neighbours = withContext(Dispatchers.IO) { loadNeighbours(vm, meta.key) }
    }
    val nav = remember(meta.key) {
        SwipeNav(
            canGo = { neighbours[it] != null },
            go = { dir -> neighbours[dir]?.let { vm.swipeTo(it.key, it.preview) } },
        )
    }

    LaunchedEffect(meta.key) {
        try {
            val loaded = withContext(Dispatchers.IO) {
                val idx = PyramidIndex.load(library.indexFile(meta.key))
                val s = TileStore(library.packFile(meta.key), idx).also { it.pinCoarseLevels() }
                Triple(s, library.adjustments(meta.key), histogramOf(s))
            }
            holder.store = loaded.first
            adj = loaded.second
            histogram = loaded.third
            store = loaded.first
        } catch (e: Exception) {
            error = e.message ?: "Couldn't read the tiles"
        }
    }
    DisposableEffect(meta.key) {
        onDispose { holder.store?.close() }
    }
    // Remember the adjustments for next time (once loaded, and after the slider settles).
    LaunchedEffect(meta.key, adj, store) {
        if (store == null) return@LaunchedEffect
        delay(500)
        withContext(Dispatchers.IO) { library.saveAdjustments(meta.key, adj) }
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
    BackHandler(enabled = adjustOpen) {
        adjustOpen = false
        selected = null
    }

    error?.let {
        Message("Couldn't open the tiles", it, onBack)
        return
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val s = store
        if (s == null) {
            if (handoff != null) FitPreview(handoff) { 0f }
            else CircularProgressIndicator(Modifier.align(Alignment.Center).size(36.dp), color = Accent)
        } else {
            val renderer = remember(s) { TileRenderer(s, textureBudget(context)) }
            val gl = remember(s) { GlHolder() }
            DisposableEffect(s) {
                s.listener = renderer::onTileLoaded
                renderer.onFirstFrame = {
                    scope.launch {
                        delay(60)  // let that frame reach the screen
                        glReady = true
                    }
                }
                DebugHooks.viewer = DebugHooks.Viewer(
                    s,
                    renderer,
                    params = { if (state.viewW > 0f) FrameParams(state.drawT, state.orient, state.viewW, state.viewH, adj) else null },
                    setAdjustments = { adj = it },
                )
                onDispose {
                    s.listener = null
                    renderer.release()
                    if (DebugHooks.viewer?.store === s) DebugHooks.viewer = null
                }
            }
            AndroidView(
                factory = { ctx ->
                    GLSurfaceView(ctx).apply {
                        setEGLContextClientVersion(2)
                        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
                        preserveEGLContextOnPause = true
                        setRenderer(renderer)
                        renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                        renderer.requestRender = { requestRender() }
                        gl.view = this
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            DisposableEffect(lifecycle, s) {
                val obs = LifecycleEventObserver { _, e ->
                    when (e) {
                        Lifecycle.Event.ON_RESUME -> gl.view?.onResume()
                        Lifecycle.Event.ON_PAUSE -> gl.view?.onPause()
                        else -> {}
                    }
                }
                lifecycle.addObserver(obs)
                onDispose { lifecycle.removeObserver(obs) }
            }
            // Every change of view or adjustments is a redraw on the GPU.
            LaunchedEffect(renderer) {
                snapshotFlow { FrameParams(state.drawT, state.orient, state.viewW, state.viewH, adj) }
                    .collect {
                        renderer.update(it)
                        gl.view?.requestRender()
                    }
            }
            if (handoff != null && !glReady) FitPreview(handoff) { 0f }
            Box(Modifier.fillMaxSize()
                .onSizeChanged { state.onSize(it.width.toFloat(), it.height.toFloat()) }
                .pointerInput(state) {
                    detectTapGestures(
                        onTap = { overlays = !overlays },
                        onDoubleTap = { p -> state.doubleTap(p) },
                    )
                }
                .pointerInput(state) { transformGestures(state, nav) })
        }
        // While swiping, the next (or previous) picture slides in beside this one.
        val sx = state.swipeX
        if (sx != 0f) {
            val dir = if (sx < 0f) 1 else -1
            neighbours[dir]?.preview?.let { b ->
                FitPreview(b) { state.swipeX + dir * (state.viewW + state.swipeGap) }
            }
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
                MiniMap(state, st, adj)
            }
        }

        AnimatedVisibility(overlays, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            Column(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal).union(WindowInsets.safeBottom),
                    ),
            ) {
                if (adjustOpen) {
                    AdjustPanel(adj, { adj = it }, selected, { selected = it }, histogram)
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val level = ViewMath.chooseLevel(state.t.scale, meta.levels)
                    Column(Modifier.weight(1f)) {
                        Text(ViewMath.zoomLabel(state.t.scale), color = Color.White, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Level ${level + 1} of ${meta.levels}" + if (level == 0) " (full detail)" else "",
                            color = Color(0xFFB8C4CE), style = MaterialTheme.typography.labelSmall, maxLines = 1,
                        )
                    }
                    val compact = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    val adjusted = !adj.isIdentity
                    OutlinedButton(
                        onClick = {
                            adjustOpen = !adjustOpen
                            if (!adjustOpen) selected = null
                        },
                        contentPadding = compact,
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (adjustOpen) Accent.copy(alpha = 0.22f) else Color.Transparent,
                        ),
                    ) { Text("Adjust", color = if (adjusted) Accent else Color.White) }
                    Spacer(Modifier.size(8.dp))
                    OutlinedButton(onClick = { state.animateFit() }, contentPadding = compact) { Text("Fit", color = Color.White) }
                    Spacer(Modifier.size(8.dp))
                    OutlinedButton(
                        onClick = { state.animateZoomTo(1f, state.viewW / 2, state.viewH / 2) },
                        contentPadding = compact,
                    ) { Text("100%", color = Color.White) }
                }
            }
        }
    }
    if (showInfo) InfoDialog(meta) { showInfo = false }
}

/** The Adjust panel: a chip per control; the selected one shows its slider. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AdjustPanel(
    adj: Adjustments,
    onChange: (Adjustments) -> Unit,
    selected: AdjustControl?,
    onSelect: (AdjustControl?) -> Unit,
    histogram: IntArray?,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(RoundedCornerShape(14.dp))
            .background(Color(0xE0101418)).padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        if (selected != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(selected.label, color = Color.White, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text(selected.valueText(adj), color = AccentWarm, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = { onChange(selected.reset(adj)) }, enabled = !selected.isDefault(adj)) { Text("Reset") }
            }
            if ((selected == AdjustControl.BLACK || selected == AdjustControl.WHITE) && histogram != null) {
                LevelsHistogram(histogram, adj, Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 10.dp))
            }
            Slider(
                value = selected.position(adj),
                onValueChange = { onChange(selected.set(adj, it)) },
                valueRange = selected.sliderRange,
                colors = SliderDefaults.colors(thumbColor = Accent, activeTrackColor = Accent),
            )
        }
        // Chips wrap onto a second line on a phone, so every control is in view.
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            for (c in AdjustControl.entries) {
                val changed = !c.isDefault(adj)
                FilterChip(
                    selected = c == selected,
                    onClick = { onSelect(if (c == selected) null else c) },
                    label = { Text(if (changed) "${c.label} •" else c.label) },
                    colors = FilterChipDefaults.filterChipColors(
                        labelColor = if (changed) AccentWarm else TextPrimary,
                        selectedContainerColor = Accent.copy(alpha = 0.25f),
                        selectedLabelColor = Accent,
                    ),
                )
            }
            TextButton(onClick = { onChange(Adjustments()) }, enabled = !adj.isIdentity) { Text("Reset all") }
        }
    }
}

/** Histogram of the picture's levels, with the parts set to black or white shaded and the points marked. */
@Composable
private fun LevelsHistogram(h: IntArray, adj: Adjustments, modifier: Modifier) {
    val logs = remember(h) {
        val l = FloatArray(256) { ln(1f + h[it]) }
        val m = l.maxOrNull()?.takeIf { it > 0f } ?: 1f
        FloatArray(256) { l[it] / m }
    }
    Canvas(modifier) {
        val bw = size.width / 256f
        for (i in 0 until 256) {
            val bh = logs[i] * size.height
            drawRect(Color(0xFF8FA3B3), topLeft = Offset(i * bw, size.height - bh), size = androidx.compose.ui.geometry.Size(bw + 0.5f, bh))
        }
        val bx = adj.black * size.width
        val wx = adj.white * size.width
        drawRect(Color(0x99000000), topLeft = Offset.Zero, size = androidx.compose.ui.geometry.Size(bx, size.height))
        drawRect(Color(0x99000000), topLeft = Offset(wx, 0f), size = androidx.compose.ui.geometry.Size(size.width - wx, size.height))
        drawLine(Color.White, Offset(bx, 0f), Offset(bx, size.height), strokeWidth = 2.dp.toPx())
        drawLine(AccentWarm, Offset(wx, 0f), Offset(wx, size.height), strokeWidth = 2.dp.toPx())
    }
}

/** Moving between the pictures of the library by swiping at Fit. dir: -1 previous, 1 next. */
private class SwipeNav(val canGo: (Int) -> Boolean, val go: (Int) -> Unit)

/**
 * Pinch to zoom, drag to pan, fling. With the whole picture in view, a sideways one-finger
 * swipe moves to the next or previous picture instead. Taps are left for detectTapGestures.
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.transformGestures(state: ViewerState, nav: SwipeNav) {
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // A swipe that is already sliding to the next picture finishes first.
        val settling = state.swipeBusy
        if (!settling) state.stopAnimation()
        val fitAtStart = state.atFit
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var moving = false
        var swiping = false
        var multi = false
        var travel = 0f
        var acc = Offset.Zero
        while (true) {
            val ev = awaitPointerEvent()
            val pressed = ev.changes.filter { it.pressed }
            if (pressed.isEmpty()) break
            if (settling) continue
            if (pressed.size > 1) {
                multi = true
                // A second finger turns a swipe back into pinch-zoom.
                if (swiping) {
                    swiping = false
                    moving = true
                    state.endSwipe(0f, { false }, {})
                }
            }
            val zoom = ev.calculateZoom()
            val pan = ev.calculatePan()
            if (!moving && !swiping) {
                travel += pan.getDistance()
                acc += pan
                if (travel > slop || (multi && zoom != 1f)) {
                    if (!multi && fitAtStart && abs(acc.x) > abs(acc.y)) {
                        swiping = true
                        state.swipeBy(acc.x, nav.canGo)
                    } else moving = true
                }
            } else if (swiping) {
                state.swipeBy(pan.x, nav.canGo)
                ev.changes.forEach { if (it.positionChanged()) it.consume() }
            }
            if (moving) {
                val c = ev.calculateCentroid(useCurrent = true)
                if (zoom != 1f && c.isSpecified) state.zoomBy(c.x, c.y, zoom)
                state.panBy(pan.x, pan.y)
                ev.changes.forEach { if (it.positionChanged()) it.consume() }
            }
            if (!multi && pressed.size == 1) tracker.addPosition(pressed[0].uptimeMillis, pressed[0].position)
        }
        if (swiping) state.endSwipe(tracker.calculateVelocity().x, nav.canGo, nav.go)
        else if (moving && !multi) state.fling(tracker.calculateVelocity())
    }
}

/** A neighbouring picture: its key and a small preview (the top tile, upright, with its adjustments). */
private class Neighbour(val key: String, val preview: Bitmap?)

private fun loadNeighbours(vm: AppViewModel, key: String): Map<Int, Neighbour> {
    val out = HashMap<Int, Neighbour>()
    for (dir in intArrayOf(-1, 1)) {
        while (true) {
            val k = vm.neighbour(key, dir) ?: break
            val m = vm.library.meta(k)
            if (m == null) {
                vm.forgetBrowse(k)  // removed since the viewer opened
                continue
            }
            val adj = vm.library.adjustments(k)
            out[dir] = Neighbour(k, loadThumbnail(vm.library, m)?.let { applyAdjustments(it, adj) })
            break
        }
    }
    return out
}

/** A copy of a small bitmap with the adjustments applied (on the CPU). */
private fun applyAdjustments(b: Bitmap, adj: Adjustments): Bitmap {
    if (adj.isIdentity) return b
    val lut = adj.lut()
    val px = IntArray(b.width * b.height)
    b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
    for (i in px.indices) {
        val c = px[i]
        px[i] = (c and -0x1000000) or (lut[(c shr 16) and 255] shl 16) or (lut[(c shr 8) and 255] shl 8) or lut[c and 255]
    }
    return Bitmap.createBitmap(px, b.width, b.height, Bitmap.Config.ARGB_8888)
}

/** A preview drawn the way Fit shows the picture, shifted sideways by offsetX (read at draw time). */
@Composable
private fun FitPreview(b: Bitmap, offsetX: () -> Float) {
    val img = remember(b) { b.asImageBitmap() }
    Canvas(Modifier.fillMaxSize()) {
        val k = min(size.width / b.width, size.height / b.height)
        val w = b.width * k
        val h = b.height * k
        drawImage(
            img,
            dstOffset = IntOffset(((size.width - w) / 2f + offsetX()).roundToInt(), ((size.height - h) / 2f).roundToInt()),
            dstSize = IntSize(w.roundToInt(), h.roundToInt()),
            filterQuality = FilterQuality.Medium,
        )
    }
}

/** Overview of the whole picture with the visible area outlined; tap or drag to move there. */
/** The coarsest tiles with the adjustments applied (on the CPU; they are small). */
private fun adjustedTop(store: TileStore, adj: Adjustments): Map<Long, Bitmap> {
    val top = store.index.levels.size - 1
    val tiles = store.pinnedTiles.filterKeys { TileStore.levelOf(it) == top }
    if (adj.isIdentity) return tiles
    return tiles.mapValues { (_, b) -> applyAdjustments(b, adj) }
}

@Composable
private fun MiniMap(state: ViewerState, store: TileStore, adj: Adjustments) {
    var tiles by remember(store) { mutableStateOf(adjustedTop(store, Adjustments())) }
    LaunchedEffect(store, adj) {
        delay(60)  // while a slider moves, catch up a few times a second
        tiles = withContext(Dispatchers.Default) { adjustedTop(store, adj) }
    }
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
                val bmp = tiles[TileStore.key(top, tx, ty)] ?: continue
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
