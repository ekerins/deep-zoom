package com.ekerins.deepzoom

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ekerins.deepzoom.build.BuildManager
import com.ekerins.deepzoom.build.JobStatus
import com.ekerins.deepzoom.library.Library
import com.ekerins.deepzoom.library.PyramidMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object LibraryScreen : Screen
    /** Shown the moment a picture is chosen, while the file is being looked at. */
    class Opening(val name: String?) : Screen
    data class Viewer(val key: String) : Screen
}

data class StorageInfo(val usedBytes: Long, val freeBytes: Long)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val library = Library(app)
    val screen = MutableStateFlow<Screen>(Screen.LibraryScreen)
    val entries = MutableStateFlow<List<PyramidMeta>>(emptyList())
    val storage = MutableStateFlow(StorageInfo(0, -1))
    val message = MutableStateFlow<String?>(null)

    init {
        BuildManager.init(app)
        refresh()
        // Refresh the library whenever a build finishes.
        viewModelScope.launch {
            BuildManager.jobs.map { m -> m.values.count { it.status == JobStatus.DONE } }
                .distinctUntilChanged()
                .collect { refresh() }
        }
    }

    /** True while a library card is being dragged: refreshes then leave the order alone. */
    @Volatile var dragging = false

    fun refresh() {
        viewModelScope.launch(Dispatchers.IO) {
            val all = library.all()
            if (!dragging) entries.value = all
            storage.value = StorageInfo(library.totalBytes(), library.freeBytes())
        }
    }

    /**
     * The library order when the viewer was opened, for swiping between pictures. Fixed while
     * viewing, so the order doesn't shuffle as pictures are opened.
     */
    private var browse: List<String> = emptyList()

    /** A picture's preview, handed from the swipe to the viewer that opens next (avoids a black flash). */
    var handoff: Pair<String, android.graphics.Bitmap>? = null

    private fun startBrowsing(key: String) {
        val keys = entries.value.map { it.key }
        browse = if (key in keys) keys else listOf(key) + keys
        handoff = null
    }

    /** The picture before (dir = -1) or after (dir = 1) this one in the library, if any. */
    fun neighbour(key: String, dir: Int): String? {
        val i = browse.indexOf(key)
        return if (i < 0) null else browse.getOrNull(i + dir)
    }

    fun openKey(key: String) {
        startBrowsing(key)
        screen.value = Screen.Viewer(key)
        viewModelScope.launch(Dispatchers.IO) { library.touch(key) }
    }

    /** Swiped to a neighbouring picture. The library order is left as it is. */
    fun swipeTo(key: String, preview: android.graphics.Bitmap?) {
        handoff = preview?.let { key to it }
        screen.value = Screen.Viewer(key)
    }

    /** A picture was removed while browsing (e.g. its tiles were deleted). */
    fun forgetBrowse(key: String) {
        browse = browse - key
    }

    // Identifies the latest openUri call, so an older one finishing late doesn't change the screen.
    private var openToken = 0

    /**
     * Open a picture: straight to the viewer if its tiles exist, otherwise start building them.
     * The Opening screen appears at once; everything that touches the file happens in the background.
     */
    fun openUri(uri: Uri) {
        val token = ++openToken
        screen.value = Screen.Opening(null)
        // False once the person has gone back, or picked another picture.
        fun stillOpening() = token == openToken && screen.value is Screen.Opening
        viewModelScope.launch {
            try {
                val cr = getApplication<Application>().contentResolver
                val info = withContext(Dispatchers.IO) { Library.query(cr, uri) }
                if (stillOpening()) screen.value = Screen.Opening(info.name)
                val key = Library.keyFor(info)
                if (withContext(Dispatchers.IO) { library.meta(key) } != null) {
                    if (stillOpening()) openKey(key)
                    return@launch
                }
                if (!BuildManager.isActive(key)) {
                    val pfd = withContext(Dispatchers.IO) { cr.openFileDescriptor(uri, "r") }
                        ?: throw IllegalStateException("Couldn't open the file")
                    BuildManager.enqueue(key, uri, info, pfd)
                }
                // If they've gone back to the library meanwhile, the build carries on and shows there.
                if (stillOpening()) {
                    startBrowsing(key)
                    screen.value = Screen.Viewer(key)
                }
            } catch (e: SecurityException) {
                if (stillOpening()) screen.value = Screen.LibraryScreen
                message.value = "Deep Zoom isn't allowed to read that file. Try opening it from the Open image button."
            } catch (e: Exception) {
                if (stillOpening()) screen.value = Screen.LibraryScreen
                message.value = "Couldn't open the file: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun back() {
        val s = screen.value
        if (s is Screen.Viewer) {
            val job = BuildManager.jobs.value[s.key]
            if (job != null && !job.active) BuildManager.dismiss(s.key)
        }
        screen.value = Screen.LibraryScreen
        refresh()
    }

    /** Move a picture in the library while it's being dragged (saved when dropped). */
    fun moveEntry(key: String, toKey: String) {
        val list = entries.value.toMutableList()
        val from = list.indexOfFirst { it.key == key }
        val to = list.indexOfFirst { it.key == toKey }
        if (from < 0 || to < 0 || from == to) return
        list.add(to, list.removeAt(from))
        entries.value = list
    }

    /** Save the order after a drag. */
    fun saveOrder() {
        val keys = entries.value.map { it.key }
        viewModelScope.launch(Dispatchers.IO) { library.saveOrder(keys) }
    }

    fun delete(key: String) {
        viewModelScope.launch(Dispatchers.IO) {
            library.delete(key)
            BuildManager.dismiss(key)
            refresh()
        }
    }

    fun clearAll() {
        viewModelScope.launch(Dispatchers.IO) {
            library.all().forEach { library.delete(it.key) }
            refresh()
        }
    }
}
