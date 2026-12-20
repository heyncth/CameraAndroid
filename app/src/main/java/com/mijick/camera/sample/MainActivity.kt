package com.mijick.camera.sample

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import com.mijick.camera.core.CameraFlashMode
import com.mijick.camera.core.CameraOutputType
import com.mijick.camera.core.CameraResolution
import com.mijick.camera.core.MediaStoreMediaSource
import com.mijick.camera.ui.MCamera
import com.mijick.camera.ui.MCameraConfig
import com.mijick.camera.ui.MCameraController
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
 * video recording, immediate persistence into the stock gallery and the in-camera gallery.
 */
class MainActivity : ComponentActivity() {

    private val lastThumbnail = mutableStateOf<ImageBitmap?>(null)

    /** Saves run off the main thread: a full-size JPEG compress or a clip copy is hundreds of ms. */
    private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestLegacyStorageIfNeeded()

        val config = MCameraConfig(
            cameraOutputType = CameraOutputType.PHOTO,
            flashMode = CameraFlashMode.AUTO,
            resolution = CameraResolution.HD_1080,
            frameRate = 30,
            gridVisible = true,
            motionSnapshotEnabled = true,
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
                    val saved = saveImage(bitmap)
                    val thumbnail = if (saved) downscaleThumbnail(bitmap) else null
                    withContext(Dispatchers.Main) {
                        finishSave(saved, controller, thumbnail)
                    }
                }
            },
            // Motion Snapshot: the still photo arrives right after the shutter; the MP4 sidecar
            // arrives later. Photo + sidecar share the basename so the gallery can pair them, and
            // the jpg goes app-private so the stock gallery shows only the mp4.
            onMotionPhotoCaptured = { bitmap, baseName, controller ->
                saveScope.launch {
                    val savedPhoto = saveImage(bitmap, "$baseName.jpg", privateDir = true)
                    val thumbnail = if (savedPhoto) downscaleThumbnail(bitmap) else null
                    withContext(Dispatchers.Main) {
                        finishSave(savedPhoto, controller, thumbnail)
                    }
                }
            },
            onMotionVideoCaptured = { videoUri, baseName, controller ->
                saveScope.launch {
                    val saved = saveVideo(videoUri, "$baseName.mp4")
                    withContext(Dispatchers.Main) {
                        finishSave(saved, controller)
                    }
                }
            },
            onVideoCaptured = { uri, controller ->
                saveScope.launch {
                    val saved = saveVideo(uri)
                    withContext(Dispatchers.Main) {
                        finishSave(saved, controller, clearThumbnail = true)
                    }
                }
            },
            closeMCameraAction = { finish() },
            gallery = MCameraGalleryConfig(
                source = MediaStoreMediaSource(
                    this,
                    localPhotoDirs = listOf(motionPhotoDir),
                ),
            ),
        )

        setContent {
            // Dual Photo is a mode of this camera now, not a separate screen.
            MCamera(config = config)
        }
    }

    override fun onDestroy() {
        saveScope.cancel()
        super.onDestroy()
    }

    /**
     * Android 7–9 need WRITE to put files in DCIM; 10+ writes app-owned MediaStore entries with no
     * permission at all. The in-app gallery asks for its own read permission when it opens.
     */
    private fun requestLegacyStorageIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return
        val missing = arrayOf(
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
            Manifest.permission.READ_EXTERNAL_STORAGE,
        ).filterNot {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), REQUEST_STORAGE)
    }

    /** App-private home of motion photos: never scanned, so the stock gallery shows only the mp4. */
    private val motionPhotoDir: File get() = File(filesDir, "motion_photos")

    /**
     * Runs on the main thread after a background save. A failed save shows a message and does not
     * navigate; only a saved file updates the thumbnail, refreshes the gallery and returns to the
     * camera screen.
     */
    private fun finishSave(
        saved: Boolean,
        controller: MCameraController,
        thumbnail: Bitmap? = null,
        clearThumbnail: Boolean = false,
    ) {
        if (!saved) {
            Toast.makeText(this, R.string.save_failed, Toast.LENGTH_SHORT).show()
            return
        }
        if (clearThumbnail) {
            lastThumbnail.value = null
        } else if (thumbnail != null) {
            lastThumbnail.value = thumbnail.asImageBitmap()
        }
        controller.refreshGallery()
        controller.reopenCameraScreen()
    }

    /** Downscaled copy for the gallery button; runs on the save thread. */
    private fun downscaleThumbnail(bitmap: Bitmap, maxPx: Int = THUMBNAIL_MAX_PX): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxPx || longest == 0) return bitmap
        val ratio = maxPx.toFloat() / longest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    }

    private fun saveImage(
        bitmap: Bitmap,
        name: String = "capture_${System.currentTimeMillis()}.jpg",
        privateDir: Boolean = false,
    ): Boolean = runCatching {
        if (privateDir) {
            motionPhotoDir.mkdirs()
            FileOutputStream(File(motionPhotoDir, name)).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "$DIRECTORY_DCIM/$DIRECTORY_CAMERA")
                put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore insert returned null")
            contentResolver.openOutputStream(uri)?.use { stream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
            } ?: error("No output stream for $uri")
        } else {
            val file = publicCameraFile(name)
            FileOutputStream(file).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
            }
            MediaScannerConnection.scanFile(this, arrayOf(file.absolutePath), arrayOf("image/jpeg"), null)
        }
        Log.i(
            TAG,
            if (privateDir) "Motion photo saved app-private as $name"
            else "Image saved to stock gallery as $name",
        )
        true
    }.getOrElse { error ->
        Log.e(TAG, "Could not save the captured image", error)
        false
    }

    private fun saveVideo(uri: Uri, name: String = "capture_${System.currentTimeMillis()}.mp4"): Boolean = runCatching {
        contentResolver.openInputStream(uri)?.use { input ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "$DIRECTORY_DCIM/$DIRECTORY_CAMERA")
                }
                val target = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("MediaStore insert returned null")
                contentResolver.openOutputStream(target)?.use { output -> input.copyTo(output) }
                    ?: error("No output stream for $target")
            } else {
                val file = publicCameraFile(name)
                FileOutputStream(file).use { output -> input.copyTo(output) }
                MediaScannerConnection.scanFile(this, arrayOf(file.absolutePath), arrayOf("video/mp4"), null)
            }
        } ?: error("No input stream for $uri")
        Log.i(TAG, "Video saved to stock gallery as $name")
        true
    }.getOrElse { error ->
        Log.e(TAG, "Could not save the captured video", error)
        false
    }

    private fun publicCameraFile(name: String): File {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
            DIRECTORY_CAMERA,
        ).apply { mkdirs() }
        return File(dir, name)
    }

    private companion object {
        const val TAG = "MijickDemo"
        const val REQUEST_STORAGE = 4401
        const val DIRECTORY_DCIM = "DCIM"
        const val DIRECTORY_CAMERA = "Camera"
        const val THUMBNAIL_MAX_PX = 384
    }
}
