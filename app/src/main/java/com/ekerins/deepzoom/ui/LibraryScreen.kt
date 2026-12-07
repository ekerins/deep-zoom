package com.ekerins.deepzoom.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ekerins.deepzoom.AppViewModel
import com.ekerins.deepzoom.BuildConfig
import com.ekerins.deepzoom.build.BuildManager
import com.ekerins.deepzoom.build.JobState
import com.ekerins.deepzoom.build.JobStatus
import com.ekerins.deepzoom.library.Library
import com.ekerins.deepzoom.library.PyramidMeta
import com.ekerins.deepzoom.viewer.Affine
import com.ekerins.deepzoom.viewer.PyramidIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.RandomAccessFile

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(vm: AppViewModel, onOpen: () -> Unit) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    val storage by vm.storage.collectAsStateWithLifecycle()
    val jobs by BuildManager.jobs.collectAsStateWithLifecycle()
    val visibleJobs = jobs.values.filter { it.status != JobStatus.DONE && it.status != JobStatus.CANCELLED }
    var menu by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<PyramidMeta?>(null) }
    var confirmDelete by remember { mutableStateOf<PyramidMeta?>(null) }
    // On tablets the Open button goes in the top bar, well clear of the taskbar.
    val wide = LocalConfiguration.current.screenWidthDp >= 600

    Scaffold(
        containerColor = Background,
        contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.safeBottom),
        topBar = {
            TopAppBar(
                title = { Text("Deep Zoom", fontWeight = FontWeight.SemiBold) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Background),
                actions = {
                    if (wide) {
                        Button(
                            onClick = onOpen,
                            colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                containerColor = Accent, contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            modifier = Modifier.padding(end = 4.dp),
                        ) {
                            Icon(Icons.Filled.Add, null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.size(8.dp))
                            Text("Open image")
                        }
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text("Delete all tiles") },
                                enabled = entries.isNotEmpty(),
                                onClick = { menu = false; confirmClear = true },
                            )
                            DropdownMenuItem(text = { Text("Version ${BuildConfig.VERSION_NAME}") }, enabled = false, onClick = {})
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            if (!wide) {
                ExtendedFloatingActionButton(
                    onClick = onOpen,
                    icon = { Icon(Icons.Filled.Add, null) },
                    text = { Text("Open image") },
                    containerColor = Accent,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                )
            }
        },
    ) { pad ->
        if (entries.isEmpty() && visibleJobs.isEmpty()) {
            EmptyLibrary(Modifier.padding(pad))
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(170.dp),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = pad.calculateTopPadding() + 4.dp, bottom = pad.calculateBottomPadding() + if (wide) 24.dp else 96.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(visibleJobs, key = { "job-" + it.key }, span = { GridItemSpan(maxLineSpan) }) { job ->
                    JobCard(job, onOpen = { vm.openKey(job.key) }, onCancel = { BuildManager.cancel(job.key) },
                        onDismiss = { BuildManager.dismiss(job.key) })
                }
                items(entries, key = { it.key }) { meta ->
                    EntryCard(
                        meta, vm.library,
                        onClick = { vm.openKey(meta.key) },
                        onInfo = { info = meta },
                        onDelete = { confirmDelete = meta },
                    )
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        "Tiles stored: ${formatBytes(storage.usedBytes)} · free space: ${formatBytes(storage.freeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    )
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Delete all tiles?") },
            text = { Text("Your original pictures are not touched. Each one will need building again the next time it's opened.") },
            confirmButton = { TextButton(onClick = { confirmClear = false; vm.clearAll() }) { Text("Delete all") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
    confirmDelete?.let { m ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Remove ${m.name}?") },
            text = { Text("Deletes its tiles (${formatBytes(m.packBytes)}). The original picture is not touched.") },
            confirmButton = { TextButton(onClick = { confirmDelete = null; vm.delete(m.key) }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
    info?.let { InfoDialog(it) { info = null } }
}

@Composable
private fun EmptyLibrary(modifier: Modifier) {
    Box(modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(max = 460.dp)) {
            Text("View huge pictures smoothly", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Text(
                "Open a large JPEG or PNG. The first time, Deep Zoom cuts it into tiles at every zoom level, " +
                    "like Google Earth. After that it opens instantly and only loads the detail you're looking at.",
                color = TextSecondary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "You can also send pictures here from your gallery or file manager with Share or Open with.",
                color = TextSecondary,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun JobCard(job: JobState, onOpen: () -> Unit, onCancel: () -> Unit, onDismiss: () -> Unit) {
    Card(
        onClick = onOpen,
        colors = CardDefaults.cardColors(containerColor = SurfaceHigh),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(job.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    Text(jobSummary(job), style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                }
                if (job.active) {
                    OutlinedButton(onClick = onCancel) { Text("Cancel") }
                } else {
                    IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, "Dismiss") }
                }
            }
            if (job.status == JobStatus.RUNNING) {
                Spacer(Modifier.height(10.dp))
                if (job.measurable) {
                    LinearProgressIndicator(progress = { job.fraction }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

fun jobSummary(job: JobState): String = when (job.status) {
    JobStatus.QUEUED -> "Waiting to start"
    JobStatus.RUNNING -> buildString {
        append("Building tiles: ${(job.fraction * 100).toInt()}%")
        job.etaMs?.let { append(" · about ${formatDuration(it)} left") }
    }
    JobStatus.FAILED -> "Failed: ${job.error ?: "unknown error"}"
    JobStatus.CANCELLED -> "Cancelled"
    JobStatus.DONE -> "Ready"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryCard(
    meta: PyramidMeta, library: Library, onClick: () -> Unit, onInfo: () -> Unit, onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var thumb by remember(meta.key) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(meta.key) { thumb = withContext(Dispatchers.IO) { loadThumbnail(library, meta) } }
    Card(
        colors = CardDefaults.cardColors(containerColor = SurfaceColor),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = onClick, onLongClick = { menu = true }),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f).background(Color0)) {
            thumb?.let {
                Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Row(Modifier.padding(start = 10.dp, top = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(meta.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                Text(
                    formatPixels(meta.width, meta.height),
                    style = MaterialTheme.typography.labelSmall, color = TextSecondary, maxLines = 1,
                )
            }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Filled.MoreVert, "Options", tint = TextSecondary)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Details") }, onClick = { menu = false; onInfo() })
                    DropdownMenuItem(text = { Text("Remove tiles") }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

private val Color0 = androidx.compose.ui.graphics.Color(0xFF0A0D11)

/** The top pyramid level (one small tile), turned the right way up. */
internal fun loadThumbnail(library: Library, meta: PyramidMeta): Bitmap? = try {
    val idx = PyramidIndex.load(library.indexFile(meta.key))
    val top = idx.levels.last()
    val bytes = ByteArray(top.length(0, 0))
    RandomAccessFile(library.packFile(meta.key), "r").use { f ->
        f.seek(top.offset(0, 0))
        f.readFully(bytes)
    }
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    if (meta.orientation == 1 || bmp == null) bmp
    else {
        val o = Affine.forOrientation(meta.orientation, bmp.width, bmp.height)
        val m = Matrix().apply { setValues(floatArrayOf(o.a, o.b, o.c, o.d, o.e, o.f, 0f, 0f, 1f)) }
        Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }
} catch (_: Exception) {
    null
}

@Composable
fun InfoDialog(meta: PyramidMeta, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(meta.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                InfoRow("Size", formatPixels(meta.width, meta.height))
                val kind = buildString {
                    append(meta.format)
                    if (meta.progressive) append(if (meta.format == "PNG") ", interlaced" else ", progressive")
                    if (meta.isGray) append(", greyscale")
                    if (meta.hasAlpha) append(", transparency")
                }
                InfoRow("Type", kind)
                if (meta.orientation != 1) InfoRow("Orientation", orientationName(meta.orientation))
                InfoRow("File size", formatBytes(meta.sourceBytes))
                InfoRow("Tiles", "%,d in %d levels (%d px)".format(meta.tiles, meta.levels, meta.tileSize))
                InfoRow("Tile storage", formatBytes(meta.packBytes))
                InfoRow("Build time", formatDuration((meta.buildSeconds * 1000).toLong()))
                InfoRow("Built", formatDate(meta.builtAt))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row {
        Text(label, color = TextSecondary, modifier = Modifier.widthIn(min = 96.dp), style = MaterialTheme.typography.bodySmall)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

private fun orientationName(o: Int) = when (o) {
    2 -> "mirrored"
    3 -> "rotated 180°"
    4 -> "flipped"
    5 -> "mirrored and rotated"
    6 -> "rotated 90° clockwise"
    7 -> "mirrored and rotated"
    8 -> "rotated 90° anticlockwise"
    else -> "normal"
}
