package com.ekerins.deepzoom.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ekerins.deepzoom.AppViewModel
import com.ekerins.deepzoom.Screen

@Composable
fun AppRoot(vm: AppViewModel) {
    val screen by vm.screen.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                // Lets the progress notification show while building in the background.
                notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            vm.openUri(uri)
        }
    }

    Box(Modifier.fillMaxSize()) {
        when (val s = screen) {
            is Screen.LibraryScreen -> LibraryScreen(vm, onOpen = { picker.launch(arrayOf("image/jpeg", "image/png")) })
            is Screen.Opening -> OpeningScreen(s.name)
            is Screen.Viewer -> ViewerScreen(vm, s.key)
        }
        message?.let { msg ->
            Snackbar(
                modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeBottom).padding(16.dp),
                action = { TextButton(onClick = { vm.message.value = null }) { Text("OK") } },
            ) { Text(msg) }
        }
    }
    BackHandler(enabled = screen !is Screen.LibraryScreen) { vm.back() }
}
