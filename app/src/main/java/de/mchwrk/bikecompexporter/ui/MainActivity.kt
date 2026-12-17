package de.mchwrk.bikecompexporter.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import de.mchwrk.bikecompexporter.design.MchwrkTheme

class MainActivity : ComponentActivity() {

    private val vm: ExporterViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        setContent {
            MchwrkTheme(dark = isSystemInDarkTheme()) {
                Surface(color = MaterialTheme.colorScheme.background, modifier = androidx.compose.ui.Modifier) {
                    Root()
                }
            }
        }
    }

    @Composable
    private fun Root() {
        val state by vm.ui.collectAsState()
        val snack = remember { SnackbarHostState() }
        val ctx = LocalContext.current

        // Bildschirm anlassen, solange exportiert wird
        DisposableEffect(state.busy) {
            val keepOn = state.busy == Busy.EXPORTING
            if (keepOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }

        LaunchedEffect(Unit) {
            vm.events.collect { ev ->
                when (ev) {
                    is UiEvent.Info -> snack.showSnackbar(ev.text)
                    is UiEvent.Share -> startActivity(Intent.createChooser(ev.intent, "Fahrten teilen"))
                }
            }
        }

        val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result.values.all { it }) vm.connectOrScan()
        }
        val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                ctx.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                vm.setFolder(uri)
            }
        }

        ExporterScreen(
            state = state,
            snackbarHost = snack,
            onConnect = {
                val needed = if (Build.VERSION.SDK_INT >= 31)
                    arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
                else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
                if (needed.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) vm.connectOrScan()
                else permissionLauncher.launch(needed)
            },
            onDisconnect = vm::disconnect,
            onPickCandidate = vm::connectTo,
            onDismissCandidates = vm::dismissCandidates,
            onToggle = vm::toggle,
            onSelectNew = vm::selectNew,
            onSelectAll = vm::selectAll,
            onSelectNone = vm::selectNone,
            onRefresh = vm::refresh,
            onLoadMore = vm::loadMore,
            onPickFolder = { folderLauncher.launch(null) },
            onClearFolder = { vm.setFolder(null) },
            onExport = vm::export,
            onCancel = vm::cancelExport,
            onDismissError = vm::clearError,
            onForgetExported = vm::forgetExported,
        )
    }
}
