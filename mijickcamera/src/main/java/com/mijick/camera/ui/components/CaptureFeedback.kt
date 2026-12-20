package com.mijick.camera.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.mijick.camera.R
import com.mijick.camera.theme.LocalMijickColors

/**
 * Instant shutter feedback: the preview area blinks dark and back on every [trigger] change,
 * like the system camera. The first value only primes the animation, so entering the screen
 * does not blink.
 */
@Composable
internal fun CaptureBlinkOverlay(
    trigger: Any?,
    modifier: Modifier = Modifier,
) {
    val alpha = remember { Animatable(0f) }
    var primed by remember { mutableStateOf(false) }
    LaunchedEffect(trigger) {
        if (!primed) {
            primed = true
            return@LaunchedEffect
        }
        alpha.snapTo(0f)
        alpha.animateTo(1f, tween(durationMillis = 90))
        alpha.animateTo(0f, tween(durationMillis = 150))
    }
    if (alpha.value > 0f) {
        Box(modifier = modifier.background(Color.Black.copy(alpha = alpha.value * 0.75f)))
    }
}

/**
 * Long-capture feedback shared by Photo and Dual: a scrim over the preview with a spinner.
 * Shown only while a capture is still running when the instant blink is not enough.
 */
@Composable
internal fun CaptureProgressOverlay(
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!visible) return
    val colors = LocalMijickColors.current
    val label = stringResource(R.string.mijick_camera_capturing)
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0x66000000))
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(color = colors.backgroundInverted)
    }
}
