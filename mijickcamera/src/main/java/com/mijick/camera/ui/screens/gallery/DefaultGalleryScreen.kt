package com.mijick.camera.ui.screens.gallery

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mijick.camera.R
import com.mijick.camera.core.GalleryColumns
import com.mijick.camera.core.GalleryError
import com.mijick.camera.core.GalleryGroup
import com.mijick.camera.core.GalleryMedia
import com.mijick.camera.core.GalleryMediaKind
import com.mijick.camera.core.GalleryMotionPairing
import com.mijick.camera.core.RecordingTime
import com.mijick.camera.manager.GalleryManager
import com.mijick.camera.manager.GalleryThumbnailLoader
import com.mijick.camera.theme.LocalMijickColors
import com.mijick.camera.theme.MijickSpace
import kotlinx.coroutines.launch
import java.io.File

/**
 * Full-screen, iPhone Photos–style library: month sections, 5/3/1 density pinch, select mode
 * and a swipeable viewer. See `docs/gallery.md`.
 */
@Composable
fun DefaultGalleryScreen(
    manager: GalleryManager,
    modifier: Modifier = Modifier,
) {
    val state by manager.state.collectAsStateWithLifecycle()
    val colors = LocalMijickColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val loader = manager.thumbnailLoader()

    var viewerIndex by rememberSaveable { mutableIntStateOf(-1) }
    var selectMode by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    // Items the last share could not resolve to a shareable URI (e.g. no FileProvider match).
    var shareFailed by remember { mutableIntStateOf(0) }
    // Held above the viewer early-return so opening a photo does not reset the scroll position.
    val gridState = rememberLazyGridState()

    val permissions = remember(manager) { manager.requiredReadPermissions() }
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { manager.refresh() }
    // Survives rotation so the system dialog is not re-launched after a denial.
    var autoRequested by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.isVisible, state.error) {
        if (
            state.isVisible &&
            state.error is GalleryError.PermissionDenied &&
            manager.requestPermissionOnOpen &&
            !autoRequested &&
            permissions.isNotEmpty()
        ) {
            autoRequested = true
            permissionLauncher.launch(permissions)
        }
    }

    LaunchedEffect(state.items.isEmpty()) {
        if (state.items.isEmpty()) viewerIndex = -1
    }

    BackHandler {
        when {
            viewerIndex >= 0 -> viewerIndex = -1
            selectMode -> {
                selectMode = false
                manager.clearSelection()
            }
            else -> manager.close()
        }
    }

    if (viewerIndex >= 0 && state.items.isNotEmpty()) {
        GalleryViewerScreen(
            items = state.items,
            initialIndex = viewerIndex.coerceIn(0, state.items.lastIndex),
            allowShare = manager.allowShare,
            loader = loader,
            onClose = { viewerIndex = -1 },
            onPageChanged = { viewerIndex = it },
            modifier = modifier,
        )
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.backgroundPrimary)
            .statusBarsPadding()
            // The grid, the empty states and the selection bar all stop above the system nav bar;
            // the viewer above already returned before this Column exists.
            .navigationBarsPadding(),
    ) {
        GalleryTopBar(
            selectMode = selectMode,
            selectionCount = state.selection.size,
            hasItems = state.items.isNotEmpty(),
            onBack = { manager.close() },
            onSelect = { selectMode = true },
            onCancelSelect = {
                selectMode = false
                manager.clearSelection()
            },
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            when {
                state.isLoading && state.items.isEmpty() -> {
                    CircularProgressIndicator(
                        color = colors.backgroundInverted,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                state.error is GalleryError.PermissionDenied -> {
                    PermissionDeniedState(
                        canRequest = manager.requestPermissionOnOpen && permissions.isNotEmpty(),
                        onRequest = { permissionLauncher.launch(permissions) },
                        onOpenSettings = { openAppSettings(context) },
                    )
                }
                state.error is GalleryError.LoadFailed -> {
                    LoadFailedState(onRetry = { manager.refresh() })
                }
                state.items.isEmpty() -> EmptyGalleryState()
                else -> {
                    GalleryGrid(
                        groups = state.groups,
                        columns = state.columns,
                        selection = state.selection,
                        selectMode = selectMode,
                        pendingBaseNames = state.pendingMotionBaseNames,
                        loader = loader,
                        gridState = gridState,
                        onColumnsChange = { manager.setColumnCount(it) },
                        onOpen = { viewerIndex = it },
                        onToggleSelect = { media -> manager.toggleSelection(media.id) },
                        onLongPress = { media ->
                            selectMode = true
                            manager.toggleSelection(media.id)
                        },
                    )
                }
            }
        }

        if (selectMode) {
            SelectionBar(
                selectionCount = state.selection.size,
                allowShare = manager.allowShare,
                allowDelete = manager.allowDelete,
                onShare = {
                    shareFailed = shareMedia(
                        context,
                        state.items.filter { it.id in state.selection },
                    )
                },
                onDelete = { confirmDelete = true },
            )
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.mijick_gallery_delete_title)) },
            text = { Text(stringResource(R.string.mijick_gallery_delete_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        scope.launch { manager.deleteSelected() }
                    },
                ) {
                    Text(
                        text = stringResource(R.string.mijick_gallery_delete_confirm),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.mijick_gallery_cancel))
                }
            },
        )
    }

    (state.error as? GalleryError.DeleteFailed)?.let { error ->
        AlertDialog(
            onDismissRequest = { manager.clearError() },
            title = { Text(stringResource(R.string.mijick_gallery_delete_failed_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.mijick_gallery_delete_failed,
                        error.failed.size,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = { manager.clearError() }) {
                    Text(stringResource(R.string.mijick_gallery_ok))
                }
            },
        )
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
private fun GalleryTopBar(
    selectMode: Boolean,
    selectionCount: Int,
    hasItems: Boolean,
    onBack: () -> Unit,
    onSelect: () -> Unit,
    onCancelSelect: () -> Unit,
) {
    val colors = LocalMijickColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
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
            text = if (selectMode) {
                stringResource(R.string.mijick_gallery_selected, selectionCount)
            } else {
                stringResource(R.string.mijick_gallery_title)
            },
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .weight(1f)
                .padding(start = 8.dp),
        )
        if (selectMode) {
            TextButton(onClick = onCancelSelect) {
                Text(stringResource(R.string.mijick_gallery_cancel))
            }
        } else if (hasItems) {
            TextButton(onClick = onSelect) {
                Text(stringResource(R.string.mijick_gallery_select))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryGrid(
    groups: List<GalleryGroup>,
    columns: Int,
    selection: Set<String>,
    selectMode: Boolean,
    pendingBaseNames: Set<String>,
    loader: GalleryThumbnailLoader?,
    gridState: LazyGridState,
    onColumnsChange: (Int) -> Unit,
    onOpen: (Int) -> Unit,
    onToggleSelect: (GalleryMedia) -> Unit,
    onLongPress: (GalleryMedia) -> Unit,
) {
    val currentColumns = rememberUpdatedState(columns)
    val updateColumns = rememberUpdatedState(onColumnsChange)
    val densityGesture = Modifier.pointerInput(Unit) {
        awaitEachGesture {
            var accumulated = 1f
            awaitFirstDown(requireUnconsumed = false)
            do {
                val event = awaitPointerEvent()
                if (event.changes.count { it.pressed } >= 2) {
                    val zoom = event.calculateZoom()
                    if (zoom != 1f) {
                        accumulated *= zoom
                        val next = GalleryColumns.columnsFor(accumulated, currentColumns.value)
                        if (next != currentColumns.value) updateColumns.value(next)
                        event.changes.forEach { if (it.pressed) it.consume() }
                    }
                }
            } while (event.changes.any { it.pressed })
        }
    }

    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(columns),
        // 4 dp of air above the nav bar, which the screen column already insets by.
        contentPadding = PaddingValues(
            start = 1.dp,
            end = 1.dp,
            top = 1.dp,
            bottom = MijickSpace.xs,
        ),
        verticalArrangement = Arrangement.spacedBy(1.dp),
        horizontalArrangement = Arrangement.spacedBy(1.dp),
        modifier = Modifier
            .fillMaxSize()
            .then(densityGesture),
    ) {
        var offset = 0
        groups.forEach { group ->
            val groupStart = offset
            offset += group.items.size
            item(
                key = "month-${group.key}",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                MonthHeader(label = group.label)
            }
            itemsIndexed(
                items = group.items,
                key = { _, media -> media.id },
            ) { index, media ->
                GalleryTile(
                    media = media,
                    columns = columns,
                    loader = loader,
                    selected = media.id in selection,
                    selectMode = selectMode,
                    pending = GalleryMotionPairing.baseName(media.displayName) in pendingBaseNames,
                    onClick = {
                        if (selectMode) onToggleSelect(media) else onOpen(groupStart + index)
                    },
                    onLongClick = { onLongPress(media) },
                )
            }
        }
    }
}

@Composable
private fun MonthHeader(label: String) {
    val colors = LocalMijickColors.current
    Text(
        text = label,
        color = MaterialTheme.colorScheme.onBackground,
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GalleryTile(
    media: GalleryMedia,
    columns: Int,
    loader: GalleryThumbnailLoader?,
    selected: Boolean,
    selectMode: Boolean,
    pending: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colors = LocalMijickColors.current
    val density = LocalDensity.current
    val targetPx = with(density) { if (columns == 1) 1080 else 512 }
    val bitmap = rememberGalleryBitmap(media, loader, targetPx)
    val itemLabel = stringResource(
        if (media.kind == GalleryMediaKind.VIDEO) R.string.mijick_gallery_video_item
        else R.string.mijick_gallery_photo_item,
    )
    val aspect = if (columns == 1) {
        if (media.width > 0 && media.height > 0) {
            (media.width.toFloat() / media.height).coerceIn(0.5f, 1.5f)
        } else {
            3f / 4f
        }
    } else {
        1f
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .background(colors.backgroundSecondary)
            .semantics { contentDescription = itemLabel }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Image(
                painter = painterResource(R.drawable.mijick_icon_gallery),
                contentDescription = null,
                colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(colors.textTertiary),
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(32.dp),
            )
        }

        media.durationMillis?.takeIf { media.kind == GalleryMediaKind.VIDEO }?.let { duration ->
            Text(
                text = RecordingTime.format((duration / 1_000L).toInt()),
                color = Color.White,
                fontSize = 11.sp,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(4.dp)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }

        // Spinner takes the badge slot while the sidecar is still encoding; the motion badge
        // takes over once the pair lands.
        if (pending) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .size(14.dp)
                    .background(Color.Black.copy(alpha = 0.45f), CircleShape),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(10.dp),
                    strokeWidth = 1.5.dp,
                    color = Color.White,
                )
            }
        } else if (media.kind == GalleryMediaKind.IMAGE && media.motionVideoUri != null) {
            Text(
                text = stringResource(R.string.mijick_gallery_motion_badge),
                color = Color.White,
                fontSize = 10.sp,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }

        if (selectMode) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(Color.Black.copy(alpha = 0.25f)),
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(
                        if (selected) colors.backgroundInverted
                        else Color.Black.copy(alpha = 0.35f),
                    )
                    .border(1.dp, Color.White, CircleShape),
            ) {
                if (selected) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = colors.backgroundPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SelectionBar(
    selectionCount: Int,
    allowShare: Boolean,
    allowDelete: Boolean,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalMijickColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly,
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.backgroundPrimary80)
            // No navigationBarsPadding: the screen column already insets by it.
            .height(64.dp),
    ) {
        TextButton(
            enabled = selectionCount > 0 && allowShare,
            onClick = onShare,
        ) {
            Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.mijick_gallery_share))
        }
        TextButton(
            enabled = selectionCount > 0 && allowDelete,
            onClick = onDelete,
        ) {
            Icon(
                imageVector = Icons.Filled.Delete,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.mijick_gallery_delete),
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun EmptyGalleryState() {
    val colors = LocalMijickColors.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize(),
    ) {
        Image(
            painter = painterResource(R.drawable.mijick_icon_gallery),
            contentDescription = null,
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(colors.textTertiary),
            modifier = Modifier.size(56.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.mijick_gallery_empty_title),
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.mijick_gallery_empty_description),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 15.sp,
        )
    }
}

@Composable
private fun PermissionDeniedState(
    canRequest: Boolean,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
    ) {
        Text(
            text = stringResource(R.string.mijick_gallery_permission_title),
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.mijick_gallery_permission_description),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 15.sp,
        )
        Spacer(Modifier.height(20.dp))
        if (canRequest) {
            Button(onClick = onRequest) {
                Text(stringResource(R.string.mijick_gallery_allow_access))
            }
            Spacer(Modifier.height(4.dp))
        }
        TextButton(onClick = onOpenSettings) {
            Text(stringResource(R.string.mijick_camera_open_settings))
        }
    }
}

@Composable
private fun LoadFailedState(onRetry: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize(),
    ) {
        Text(
            text = stringResource(R.string.mijick_gallery_load_failed),
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = onRetry) {
            Text(stringResource(R.string.mijick_gallery_retry))
        }
    }
}

private fun openAppSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/**
 * Opens a chooser for [items] and returns how many of them could not be handed over, so the caller
 * can tell the user instead of the chooser quietly opening with fewer files than they picked.
 */
internal fun shareMedia(context: Context, items: List<GalleryMedia>): Int {
    if (items.isEmpty()) return 0
    val uris = ArrayList<Uri>(items.size)
    items.forEach { media ->
        when (media.uri.scheme) {
            "content" -> uris += media.uri
            "file" -> {
                val path = media.uri.path ?: return@forEach
                runCatching {
                    FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.mijickcamera.fileprovider",
                        File(path),
                    )
                }.onSuccess { uris += it }
            }
        }
    }
    val dropped = items.size - uris.size
    if (uris.isEmpty()) return dropped

    val send = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
        type = "*/*"
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (uris.size == 1) {
            putExtra(Intent.EXTRA_STREAM, uris.first())
        } else {
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
    }
    runCatching { context.startActivity(Intent.createChooser(send, null)) }
    return dropped
}
