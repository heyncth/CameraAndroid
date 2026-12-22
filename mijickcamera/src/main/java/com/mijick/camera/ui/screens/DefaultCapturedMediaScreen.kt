package com.mijick.camera.ui.screens

import android.graphics.Bitmap
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.mijick.camera.R
import com.mijick.camera.core.MCameraMedia
import com.mijick.camera.theme.LocalMijickColors
import com.mijick.camera.theme.MijickCameraTheme
import com.mijick.camera.ui.components.MijickBottomButton

/**
 * Port of `DefaultCapturedMediaScreen.swift`: fit image or looping-free video playback,
 * plus retake / accept actions.
 */
@Composable
fun DefaultCapturedMediaScreen(
    media: MCameraMedia,
    retakeAction: () -> Unit,
    acceptMediaAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalMijickColors.current
    var initialized by remember { mutableStateOf(false) }
    LaunchedEffect(media) { initialized = true }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.backgroundPrimary),
    ) {
        if (initialized) {
            val image = media.getImage()
            val video = media.getVideo()
            when {
                image != null -> Image(
                    bitmap = image.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
                video != null -> VideoPlayback(uri = video, modifier = Modifier.fillMaxSize())
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(32.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(top = 12.dp, bottom = 12.dp),
        ) {
            MijickBottomButton(
                icon = painterResource(R.drawable.mijick_icon_cancel),
                contentDescription = stringResource(R.string.mijick_camera_retake),
                iconTint = colors.backgroundInverted,
                backgroundColor = colors.backgroundSecondary,
                rotationDegrees = 0f,
                onClick = retakeAction,
            )
            MijickBottomButton(
                icon = painterResource(R.drawable.mijick_icon_check),
                contentDescription = stringResource(R.string.mijick_camera_accept),
                iconTint = colors.backgroundPrimary,
                backgroundColor = colors.backgroundInverted,
                rotationDegrees = 0f,
                onClick = acceptMediaAction,
            )
        }
    }
}

@Composable
private fun VideoPlayback(uri: android.net.Uri, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val videoView = remember {
        VideoView(context).apply {
            setMediaController(MediaController(context).also { it.setAnchorView(this) })
            setVideoURI(uri)
            setOnPreparedListener { it.isLooping = false }
        }
    }
    DisposableEffect(uri) {
        videoView.start()
        onDispose { videoView.stopPlayback() }
    }
    AndroidView(factory = { videoView }, modifier = modifier)
}

@Preview(showBackground = true, widthDp = 360, heightDp = 640)
@Composable
private fun DefaultCapturedMediaScreenPreview() {
    MijickCameraTheme {
        DefaultCapturedMediaScreen(
            media = MCameraMedia.of(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)),
            retakeAction = {},
            acceptMediaAction = {},
        )
    }
}
