package com.ekerins.deepzoom

import android.app.Application
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ekerins.deepzoom.build.BuildManager
import com.ekerins.deepzoom.build.JobStatus
import com.ekerins.deepzoom.library.Library
import com.ekerins.deepzoom.library.PyramidMeta
import com.ekerins.deepzoom.library.SourceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object LibraryScreen : Screen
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

    fun refresh() {
        viewModelScope.launch(Dispatchers.IO) {
            entries.value = library.all()
            storage.value = StorageInfo(library.totalBytes(), library.freeBytes())
        }
    }

    fun openKey(key: String) {
        screen.value = Screen.Viewer(key)
        viewModelScope.launch(Dispatchers.IO) { library.touch(key) }
    }

    /** Open a picture: straight to the viewer if its tiles exist, otherwise start building them. */
    fun openUri(uri: Uri) {
        viewModelScope.launch {
            try {
                val cr = getApplication<Application>().contentResolver
                val (info, key) = withContext(Dispatchers.IO) {
                    val info = Library.query(cr, uri)
                    info to Library.keyFor(info)
                }
                if (withContext(Dispatchers.IO) { library.meta(key) } != null) {
                    openKey(key)
                    return@launch
                }
                if (!BuildManager.isActive(key)) {
                    val pfd = withContext(Dispatchers.IO) { cr.openFileDescriptor(uri, "r") }
                        ?: throw IllegalStateException("Couldn't open the file")
                    val orientation = withContext(Dispatchers.IO) { readOrientation(uri, info) }
                    BuildManager.enqueue(key, uri, info, pfd, orientation)
                }
                screen.value = Screen.Viewer(key)
            } catch (e: SecurityException) {
                message.value = "Deep Zoom isn't allowed to read that file. Try opening it from the Open button."
            } catch (e: Exception) {
                message.value = "Couldn't open the file: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    private fun readOrientation(uri: Uri, info: SourceInfo): Int {
        val isJpeg = info.mime == "image/jpeg" || info.name.lowercase().let { it.endsWith(".jpg") || it.endsWith(".jpeg") }
        if (!isJpeg) return 1
        return try {
            getApplication<Application>().contentResolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: 1
        } catch (_: Exception) {
            1
        }.coerceIn(1, 8)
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
