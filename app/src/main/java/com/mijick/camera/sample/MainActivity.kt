package com.mijick.camera.sample

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mijick.camera.core.CameraFlashMode
import com.mijick.camera.core.CameraOutputType
import com.mijick.camera.core.CameraResolution
import com.mijick.camera.core.FileDirectoryMediaSource
import com.mijick.camera.ui.MCamera
import com.mijick.camera.ui.MCameraConfig
import com.mijick.camera.ui.MCameraGalleryConfig
import com.mijick.camera.ui.screens.DefaultCameraScreen
import com.mijick.camera.ui.screens.DefaultScreenButtonsConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Demo host: exercises the fluent configuration API, real permission flow, photo filters,
 * video recording, immediate persistence and the in-camera gallery.
 */
class MainActivity : ComponentActivity() {

    private val lastThumbnail = mutableStateOf<ImageBitmap?>(null)

    /** Saves run off the main thread: a full-size JPEG compress or a clip copy is hundreds of ms. */
    private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val capturesDirectory: File by lazy {
        val base = getExternalFilesDir(null) ?: filesDir
        File(base, "captures").apply { mkdirs() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val config = MCameraConfig(
            cameraOutputType = CameraOutputType.PHOTO,
            flashMode = CameraFlashMode.AUTO,
            resolution = CameraResolution.HD_1080,
            frameRate = 30,
            gridVisible = true,
            capturedMediaScreen = null,
            cameraScreen = { manager, close ->
                DefaultCameraScreen(
                    manager = manager,
                    closeMCameraAction = close,
                    config = DefaultScreenButtonsConfig(
                        flipButtonAllowed = true,
                        lightButtonAllowed = true,
                        galleryButtonAllowed = true,
                        galleryThumbnail = lastThumbnail.value,
                    ),
                )
            },
            onImageCaptured = { bitmap, controller ->
                saveScope.launch {
                    val file = saveImage(bitmap)
                    withContext(Dispatchers.Main) {
                        if (file != null) lastThumbnail.value = bitmap.asImageBitmap()
                        controller.refreshGallery()
                        controller.reopenCameraScreen()
                    }
                }
            },
            onVideoCaptured = { uri, controller ->
                saveScope.launch {
                    saveVideo(uri)
                    withContext(Dispatchers.Main) {
                        lastThumbnail.value = null
                        controller.refreshGallery()
                        controller.reopenCameraScreen()
                    }
                }
            },
            closeMCameraAction = { finish() },
            gallery = MCameraGalleryConfig(
                source = FileDirectoryMediaSource(capturesDirectory),
            ),
        )

        setContent {
            Box(modifier = Modifier.fillMaxSize()) {
                MCamera(config = config)
                // Demo-only entry into the dual-photo screen.
                Text(
                    text = "Dual",
                    color = Color(0xFFF1EFEF),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 16.dp, top = 52.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xCC050505))
                        .clickable {
                            startActivity(Intent(this@MainActivity, DualPhotoActivity::class.java))
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }

    override fun onDestroy() {
        saveScope.cancel()
        super.onDestroy()
    }

    private fun saveImage(bitmap: Bitmap): File? = runCatching {
        val file = File(capturesDirectory, "capture_${System.currentTimeMillis()}.jpg")
        FileOutputStream(file).use { stream ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
        }
        Log.i(TAG, "Image saved to ${file.absolutePath}")
        file
    }.getOrElse { error ->
        Log.e(TAG, "Could not save the captured image", error)
        null
    }

    private fun saveVideo(uri: Uri): File? = runCatching {
        val target = File(capturesDirectory, "capture_${System.currentTimeMillis()}.mp4")
        contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(target).use { output -> input.copyTo(output) }
        }
        Log.i(TAG, "Video saved to ${target.absolutePath}")
        target
    }.getOrElse { error ->
        Log.e(TAG, "Could not save the captured video", error)
        null
    }

    private companion object {
        const val TAG = "MijickDemo"
    }
}
