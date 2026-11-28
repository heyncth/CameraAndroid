package com.mijick.camera.ui.screens.gallery

import android.content.Context
import android.media.AudioManager
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.mijick.camera.R
import com.mijick.camera.core.GalleryMedia
import com.mijick.camera.core.GalleryMediaKind
import com.mijick.camera.core.RecordingTime
import com.mijick.camera.manager.GalleryThumbnailLoader
import com.mijick.camera.theme.LocalMijickColors
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Full-screen viewer with horizontal paging, bounded zoom and inline video playback. */
@Composable
internal fun GalleryViewerScreen(
    items: List<GalleryMedia>,
    initialIndex: Int,
    allowShare: Boolean,
    loader: GalleryThumbnailLoader?,
    onClose: () -> Unit,
    onPageChanged: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalMijickColors.current
    val context = LocalContext.current
    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, items.lastIndex.coerceAtLeast(0)),
    ) { items.size }
    var chromeVisible by remember { mutableStateOf(true) }

    BackHandler { onClose() }

    LaunchedEffect(pagerState.currentPage) {
        onPageChanged(pagerState.currentPage)
    }

    val current = items.getOrNull(pagerState.currentPage)
    // A single item can still fail to resolve a shareable URI (no FileProvider match).
    var shareFailed by remember { mutableIntStateOf(0) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.backgroundPrimary),
    ) {
        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val media = items.getOrNull(page) ?: return@HorizontalPager
            val active = page == pagerState.currentPage
            when (media.kind) {
                GalleryMediaKind.IMAGE -> ZoomableImage(
                    media = media,
                    loader = loader,
                    onTap = { chromeVisible = !chromeVisible },
                    modifier = Modifier.fillMaxSize(),
                )
                GalleryMediaKind.VIDEO -> VideoViewerPage(
                    media = media,
                    active = active,
                    chromeVisible = chromeVisible,
                    onChromeToggle = { chromeVisible = !chromeVisible },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        if (chromeVisible) {
            ViewerTopBar(
                dateLabel = formatViewerDate(current?.takenAtMillis),
                allowShare = allowShare && current != null,
                onBack = onClose,
                onShare = {
                    current?.let { shareFailed = shareMedia(context, listOf(it)) }
                },
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }

    if (shareFailed > 0) {
        AlertDialog(
            onDismissRequest = { shareFailed = 0 },
            title = { Text(stringResource(R.string.mijick_gallery_share_failed_title)) },
            text = { Text(stringResource(R.string.mijick_gallery_share_failed, shareFailed)) },
            confirmButton = {
                TextButton(onClick = { shareFailed = 0 }) {
                    Text(stringResource(R.string.mijick_gallery_ok))
                }
            },
        )
    }
}

@Composable
private fun ViewerTopBar(
    dateLabel: String,
    allowShare: Boolean,
    onBack: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalMijickColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .background(colors.backgroundPrimary80)
            .statusBarsPadding()
            .height(64.dp)
            .padding(horizontal = 8.dp),
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.mijick_gallery_back),
                tint = colors.backgroundInverted,
            )
        }
        Text(
            text = dateLabel,
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 15.sp,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
        )
        if (allowShare) {
            IconButton(onClick = onShare) {
                Icon(
                    imageVector = Icons.Filled.Share,
                    contentDescription = stringResource(R.string.mijick_gallery_share),
                    tint = colors.backgroundInverted,
                )
            }
        }
    }
}

@Composable
private fun ZoomableImage(
    media: GalleryMedia,
    loader: GalleryThumbnailLoader?,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var scale by remember(media.id) { mutableFloatStateOf(1f) }
    var offset by remember(media.id) { mutableStateOf(Offset.Zero) }
    var container by remember { mutableStateOf(IntSize.Zero) }
    val bitmap = rememberGalleryBitmap(media, loader, 2048)

    Box(
        modifier = modifier
            .onSizeChanged { container = it }
            .pointerInput(media.id) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { point ->
                        val next = if (scale > 1f) 1f else 2.5f
                        scale = next
                        offset = if (next == 1f) {
                            Offset.Zero
                        } else {
                            clampOffset(
                                Offset(
                                    (container.width / 2f - point.x) * (next - 1f),
                                    (container.height / 2f - point.y) * (next - 1f),
                                ),
                                next,
                                container,
                            )
                        }
                    },
                )
            }
            .pointerInput(media.id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed >= 2) {
                            val zoomChange = event.calculateZoom()
                            val pan = event.calculatePan()
                            val nextScale = (scale * zoomChange).coerceIn(1f, 5f)
                            scale = nextScale
                            offset = if (nextScale <= 1f) {
                                Offset.Zero
                            } else {
                                clampOffset(offset + pan, nextScale, container)
                            }
                            event.changes.forEach { if (it.pressed) it.consume() }
                        } else if (pressed == 1 && scale > 1f) {
                            offset = clampOffset(
                                offset + event.calculatePan(),
                                scale,
                                container,
                            )
                            event.changes.forEach { if (it.pressed) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
        } else {
            CircularProgressIndicator(color = LocalMijickColors.current.backgroundInverted)
        }
    }
}

@Composable
private fun VideoViewerPage(
    media: GalleryMedia,
    active: Boolean,
    chromeVisible: Boolean,
    onChromeToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalMijickColors.current
    val context = LocalContext.current
    val videoView = remember(media.id) { VideoView(context) }
    var playing by remember(media.id) { mutableStateOf(false) }
    var prepared by remember(media.id) { mutableStateOf(false) }
    var failed by remember(media.id) { mutableStateOf(false) }
    var durationMs by remember(media.id) { mutableLongStateOf(media.durationMillis ?: 0L) }
    var positionMs by remember(media.id) { mutableLongStateOf(0L) }

    DisposableEffect(media.id) {
        videoView.setVideoURI(media.uri)
        videoView.setOnPreparedListener { player ->
            prepared = true
            durationMs = if (player.duration > 0) player.duration.toLong() else durationMs
            player.isLooping = false
            if (active) {
                videoView.start()
                playing = true
            }
        }
        videoView.setOnCompletionListener { playing = false }
        videoView.setOnErrorListener { _, _, _ ->
            failed = true
            playing = false
            true
        }
        onDispose {
            runCatching { videoView.stopPlayback() }
            playing = false
        }
    }

    LaunchedEffect(active) {
        if (!prepared) return@LaunchedEffect
        if (active) {
            videoView.start()
            playing = true
        } else {
            videoView.pause()
            playing = false
        }
    }

    LaunchedEffect(active, playing) {
        if (!active || !playing) return@LaunchedEffect
        while (true) {
            delay(250)
            positionMs = videoView.currentPosition.toLong().coerceAtLeast(0L)
            val currentDuration = videoView.duration
            if (currentDuration > 0) durationMs = currentDuration.toLong()
        }
    }

    AudioFocusEffect(active)

    Box(modifier = modifier) {
        AndroidView(
            factory = { videoView },
            modifier = Modifier.fillMaxSize(),
        )

        // Transparent tap layer toggles chrome on video pages.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) { detectTapGestures { onChromeToggle() } },
        )

        if (failed) {
            Text(
                text = stringResource(R.string.mijick_gallery_cannot_play),
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.align(Alignment.Center),
            )
        } else if (prepared) {
            IconButton(
                onClick = {
                    if (playing) {
                        videoView.pause()
                        playing = false
                    } else {
                        videoView.start()
                        playing = true
                    }
                },
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(CircleShape)
                    .background(colors.backgroundPrimary50),
            ) {
                if (playing) {
                    PauseGlyph(
                        color = colors.backgroundInverted,
                        contentDescription = stringResource(R.string.mijick_gallery_pause),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = stringResource(R.string.mijick_gallery_play),
                        tint = colors.backgroundInverted,
                    )
                }
            }

            if (chromeVisible) {
                VideoScrubber(
                    positionMs = positionMs,
                    durationMs = durationMs,
                    onSeek = { fraction ->
                        if (durationMs > 0) {
                            val target = (durationMs * fraction).toLong()
                            videoView.seekTo(target.toInt())
                            positionMs = target
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(colors.backgroundPrimary80)
                        .navigationBarsPadding(),
                )
            }
        }
    }
}

@Composable
private fun VideoScrubber(
    positionMs: Long,
    durationMs: Long,
    onSeek: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalMijickColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            text = RecordingTime.format((positionMs / 1_000L).toInt()),
            color = colors.backgroundInverted,
            fontSize = 12.sp,
        )
        Box(modifier = Modifier.weight(1f)) {
            val fraction = if (durationMs > 0) {
                (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
            } else {
                0f
            }
            Slider(
                value = fraction,
                onValueChange = onSeek,
                colors = androidx.compose.material3.SliderDefaults.colors(
                    thumbColor = colors.backgroundInverted,
                    activeTrackColor = colors.backgroundInverted,
                ),
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
        Text(
            text = RecordingTime.format((durationMs / 1_000L).toInt()),
            color = colors.textTertiary,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun PauseGlyph(color: Color, contentDescription: String) {
    Canvas(
        modifier = Modifier
            .size(20.dp)
            .semantics { this.contentDescription = contentDescription },
    ) {
        val barWidth = size.width * 0.28f
        drawRect(
            color = color,
            topLeft = Offset(size.width * 0.16f, size.height * 0.15f),
            size = androidx.compose.ui.geometry.Size(barWidth, size.height * 0.7f),
        )
        drawRect(
            color = color,
            topLeft = Offset(size.width * 0.56f, size.height * 0.15f),
            size = androidx.compose.ui.geometry.Size(barWidth, size.height * 0.7f),
        )
    }
}

@Composable
private fun AudioFocusEffect(active: Boolean) {
    val context = LocalContext.current
    DisposableEffect(active) {
        if (!active) return@DisposableEffect onDispose {}
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val listener = AudioManager.OnAudioFocusChangeListener { }
        @Suppress("DEPRECATION")
        runCatching {
            audioManager?.requestAudioFocus(
                listener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
            )
        }
        onDispose {
            @Suppress("DEPRECATION")
            runCatching { audioManager?.abandonAudioFocus(listener) }
        }
    }
}

private fun clampOffset(offset: Offset, scale: Float, container: IntSize): Offset {
    val maxX = container.width * (scale - 1f) / 2f
    val maxY = container.height * (scale - 1f) / 2f
    return Offset(
        offset.x.coerceIn(-maxX, maxX),
        offset.y.coerceIn(-maxY, maxY),
    )
}

private fun formatViewerDate(takenAtMillis: Long?): String {
    if (takenAtMillis == null) return ""
    return SimpleDateFormat("d MMMM yyyy 'at' HH:mm", Locale.getDefault())
        .format(Date(takenAtMillis))
}
