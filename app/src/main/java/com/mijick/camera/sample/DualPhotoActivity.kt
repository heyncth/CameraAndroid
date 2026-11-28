package com.mijick.camera.sample

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mijick.camera.dual.DualPhotoManager
import com.mijick.camera.dual.ui.DualPhotoScreen

/** Demo host for the dual-photo feature (`docs/dual_photo.md`). */
class DualPhotoActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val context = LocalContext.current
            val owner = LocalLifecycleOwner.current
            val manager: DualPhotoManager = viewModel()

            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission(),
            ) { _ ->
                // `setup` decides: granted binds, denied parks the screen on PermissionDenied.
                manager.setup(context, owner)
            }

            fun requestCamera() {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA,
                ) == PackageManager.PERMISSION_GRANTED
                if (granted) manager.setup(context, owner)
                else permissionLauncher.launch(Manifest.permission.CAMERA)
            }

            LaunchedEffect(Unit) { requestCamera() }

            DualPhotoScreen(
                manager = manager,
                closeAction = { finish() },
                onRetryPermission = { requestCamera() },
            )
        }
    }
}
