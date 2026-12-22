package com.mijick.camera.ui.screens.gallery

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.rememberUpdatedState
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
import com.mijick.camera.core.DateFormatterCache
import com.mijick.camera.core.GalleryMedia
import com.mijick.camera.core.GalleryMediaKind
import com.mijick.camera.core.RecordingTime
import com.mijick.camera.manager.GalleryThumbnailLoader
import com.mijick.camera.theme.LocalMijickColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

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
                GalleryMediaKind.IMAGE -> {
                    val motionUri = media.motionVideoUri
                    if (motionUri != null) {
                        var holdState by remember(media.id) { mutableStateOf(HoldState.Idle) }
                        // True from the video's first frame: the still then fades out and the
                        // micro-zoom unwinds in step with the video fade-in, so no enlarged
                        // still lingers around the video box after playback starts.
                        var videoStarted by remember(media.id) { mutableStateOf(false) }
                        val stillAlpha by animateFloatAsState(
                            targetValue =
                                if (holdState == HoldState.Active && videoStarted) 0f else 1f,
                            animationSpec = tween(
                                if (holdState == HoldState.Active && videoStarted) {
                                    FADE_IN_MS
                                } else {
                                    FADE_OUT_MS
                                },
                            ),
                            label = "motionStillAlpha",
                        )
                        Box(modifier = Modifier.fillMaxSize()) {
                            ZoomableImage(
                                media = media,
                                loader = loader,
                                onTap = { chromeVisible = !chromeVisible },
                                onHoldStart = {
                                    videoStarted = false
                                    holdState = HoldState.Active
                                },
                                onHoldEnd = {
                                    if (holdState == HoldState.Active) holdState = HoldState.Fading
                                },
                                // Held through the whole hold incl. fade-out: the release reveals
                                // the still zoomed, which then unwinds at Idle (the old settle).
                                // Invisible (alpha 0) during playback, so the zoom cannot leak.
                                held = holdState != HoldState.Idle,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer { alpha = stillAlpha },
                            )
                            // Apple-style corner badge: consistent placement, hidden while the
                            // motion plays (the video itself is the signal then).
                            if (holdState == HoldState.Idle) {
                                Text(
                                    text = stringResource(R.string.mijick_gallery_motion_badge),
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(16.dp)
                                        .background(
                                            Color.Black.copy(alpha = 0.45f),
                                            RoundedCornerShape(4.dp),
                                        )
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            // Mounted through the fade-out so release cross-dissolves instead of
                            // cutting; unmounts (releases the player) once alpha lands on zero.
                            if (holdState != HoldState.Idle) {
                                MotionVideoOverlay(
                                    uri = motionUri,
                                    mediaWidth = media.width,
                                    mediaHeight = media.height,
                                    visible = holdState == HoldState.Active,
                                    onFirstFrame = {
                                        if (holdState == HoldState.Active) videoStarted = true
                                    },
                                    onFadeOutEnd = { holdState = HoldState.Idle },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    } else {
                        ZoomableImage(
                            media = media,
                            loader = loader,
                            onTap = { chromeVisible = !chromeVisible },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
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
            val motionUri = current?.takeIf { it.kind == GalleryMediaKind.IMAGE }?.motionVideoUri
            ViewerTopBar(
                dateLabel = formatViewerDate(current?.takenAtMillis),
                allowShare = allowShare && current != null,
                hasMotion = motionUri != null,
                onBack = onClose,
                onSharePhoto = {
                    current?.let { shareFailed = shareMedia(context, listOf(it)) }
                },
                onShareMotion = {
                    val uri = motionUri ?: return@ViewerTopBar
                    val video = current?.copy(
                        id = uri.toString(),
                        uri = uri,
                        kind = GalleryMediaKind.VIDEO,
                    ) ?: return@ViewerTopBar
                    shareFailed = shareMedia(context, listOf(video))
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
    hasMotion: Boolean,
    onBack: () -> Unit,
    onSharePhoto: () -> Unit,
    onShareMotion: () -> Unit,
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
        // One custom share button (Apple pattern): the menu carries still/motion sharing and
        // "Save motion video", which iOS keeps inside its share sheet.
        if (allowShare) {
            var menuOpen by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        painter = painterResource(R.drawable.mijick_icon_share),
                        contentDescription = stringResource(R.string.mijick_gallery_share),
                        tint = colors.backgroundInverted,
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.mijick_gallery_share_photo)) },
                        onClick = {
                            menuOpen = false
                            onSharePhoto()
                        },
                    )
                    if (hasMotion) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.mijick_gallery_share_motion)) },
                            onClick = {
                                menuOpen = false
                                onShareMotion()
                            },
                        )
                    }
                }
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
    onHoldStart: (() -> Unit)? = null,
    onHoldEnd: (() -> Unit)? = null,
    held: Boolean = false,
) {
    var scale by remember(media.id) { mutableFloatStateOf(1f) }
    var offset by remember(media.id) { mutableStateOf(Offset.Zero) }
    var container by remember { mutableStateOf(IntSize.Zero) }
    val bitmap = rememberGalleryBitmap(media, loader, 2048)
    // Hold-to-play micro-zoom: the still breathes in while the sidecar prepares/plays, hiding
    // the prepare gap; scales back on release alongside the overlay cross-dissolve.
    val heldScale by animateFloatAsState(
        targetValue = if (held) MOTION_HELD_SCALE else 1f,
        animationSpec = tween(MOTION_HELD_TWEEN_MS),
        label = "motionHeldScale",
    )
    // Hold-to-play (motion pairs): a press that lasts past the threshold plays the sidecar and
    // suppresses the chrome-toggle tap; a quick press keeps the normal tap behaviour.
    var holdMs by remember(media.id) { mutableLongStateOf(0L) }
    // Keep the gesture coroutine keyed on media.id only; callbacks update through state.
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnHoldStart by rememberUpdatedState(onHoldStart)
    val currentOnHoldEnd by rememberUpdatedState(onHoldEnd)

    Box(
        modifier = modifier
            .onSizeChanged { container = it }
            .pointerInput(media.id) {
                detectTapGestures(
                    onTap = {
                        if (holdMs < HOLD_THRESHOLD_MS) currentOnTap()
                    },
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
                    onPress = {
                        val holdStart = currentOnHoldStart
                        val holdEnd = currentOnHoldEnd
                        if (holdStart == null || holdEnd == null) return@detectTapGestures
                        holdMs = 0L
                        val start = System.currentTimeMillis()
                        val releasedEarly = withTimeoutOrNull(HOLD_THRESHOLD_MS) {
                            tryAwaitRelease()
                        } != null
                        if (releasedEarly) {
                            holdMs = System.currentTimeMillis() - start
                        } else {
                            holdMs = Long.MAX_VALUE
                            holdStart()
                            try {
                                tryAwaitRelease()
                            } finally {
                                holdEnd()
                            }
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
                        scaleX = scale * heldScale
                        scaleY = scale * heldScale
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

    // One effect owns start/pause, both when the page becomes active and when the clip is ready.
    LaunchedEffect(active, prepared) {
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

/**
 * Hold-to-play layer: loops the sidecar MP4 with audio while the photo is held.
 *
 * Apple Live Photo cross-dissolve: the layer stays transparent until the first frame renders
 * (`MEDIA_INFO_VIDEO_RENDERING_START`, 800 ms watchdog), fades in over [FADE_IN_MS], and on
 * release fades out over [FADE_OUT_MS] while the still micro-zooms back — no black flash, no
 * hard cut. The TextureView is sized to the still's aspect so the frame lands exactly on the
 * `ContentScale.Fit` rect (portrait and landscape alike).
 */
@Composable
private fun MotionVideoOverlay(
    uri: android.net.Uri,
    mediaWidth: Int,
    mediaHeight: Int,
    visible: Boolean,
    onFirstFrame: () -> Unit,
    onFadeOutEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Visible only while held: request audio focus for the sidecar and release it on hide.
    AudioFocusEffect(active = true)
    val context = LocalContext.current
    // TextureView (not VideoView/SurfaceView): SurfaceView punches a hole behind the Compose
    // hierarchy and renders black on several Huawei builds.
    val textureView = remember(uri) { TextureView(context) }
    val player = remember(uri) { MediaPlayer() }
    val firstFrame = remember(uri) { mutableStateOf(false) }
    DisposableEffect(uri, textureView) {
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                runCatching {
                    player.setDataSource(context, uri)
                    player.setSurface(Surface(st))
                    player.isLooping = true
                    player.setOnInfoListener { _, what, _ ->
                        if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                            firstFrame.value = true
                            Log.i(TAG, "motion overlay first frame $uri")
                        }
                        false
                    }
                    player.setOnPreparedListener {
                        it.start()
                        Log.i(TAG, "motion overlay playing $uri")
                    }
                    player.setOnErrorListener { _, what, extra ->
                        Log.w(TAG, "motion overlay error what=$what extra=$extra uri=$uri")
                        true
                    }
                    player.prepareAsync()
                }.onFailure { Log.w(TAG, "motion overlay setup failed for $uri", it) }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                runCatching { player.reset() }
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
        onDispose {
            textureView.surfaceTextureListener = null
            runCatching { player.release() }
        }
    }
    // Huawei builds are not trusted to always emit RENDERING_START; without it the layer
    // would stay transparent forever.
    LaunchedEffect(uri) {
        delay(FIRST_FRAME_WATCHDOG_MS)
        if (!firstFrame.value) {
            firstFrame.value = true
            Log.w(TAG, "motion overlay: no RENDERING_START in ${FIRST_FRAME_WATCHDOG_MS}ms; forcing fade-in")
        }
    }
    val overlayAlpha by animateFloatAsState(
        targetValue = if (visible && firstFrame.value) 1f else 0f,
        animationSpec = tween(if (visible) FADE_IN_MS else FADE_OUT_MS),
        label = "motionOverlayAlpha",
    )
    LaunchedEffect(visible, overlayAlpha) {
        if (!visible && overlayAlpha <= 0.01f) onFadeOutEnd()
    }
    // First frame rendered: the still behind may start its fade-out in step with the fade-in.
    LaunchedEffect(firstFrame.value, visible) {
        if (visible && firstFrame.value) onFirstFrame()
    }
    val ratio = if (mediaHeight > 0) mediaWidth.toFloat() / mediaHeight else 1f
    BoxWithConstraints(modifier = modifier, contentAlignment = Alignment.Center) {
        val boxWidth: androidx.compose.ui.unit.Dp
        val boxHeight: androidx.compose.ui.unit.Dp
        if (maxWidth / maxHeight >= ratio) {
            boxHeight = maxHeight
            boxWidth = maxHeight * ratio
        } else {
            boxWidth = maxWidth
            boxHeight = maxWidth / ratio
        }
        AndroidView(
            factory = { textureView },
            modifier = Modifier
                .width(boxWidth)
                .height(boxHeight)
                .graphicsLayer { alpha = overlayAlpha },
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

/** Presses shorter than this stay ordinary taps (chrome toggle); longer ones play motion. */
private const val HOLD_THRESHOLD_MS = 250L
private const val TAG = "GalleryViewer"

/** Hold-to-play lifecycle: idle → active (finger down) → fading (released, dissolve out). */
private enum class HoldState { Idle, Active, Fading }

/** Still scales to this while held; the micro-zoom hides the sidecar prepare gap. */
private const val MOTION_HELD_SCALE = 1.04f
private const val MOTION_HELD_TWEEN_MS = 500
private const val FADE_IN_MS = 500
private const val FADE_OUT_MS = 500
private const val FIRST_FRAME_WATCHDOG_MS = 800L

private fun formatViewerDate(takenAtMillis: Long?): String {
    if (takenAtMillis == null) return ""
    return DateFormatterCache.format("d MMMM yyyy 'at' HH:mm", takenAtMillis)
}
