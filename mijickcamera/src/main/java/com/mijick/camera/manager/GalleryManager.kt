package com.mijick.camera.manager

import android.content.Context
import com.mijick.camera.core.GalleryDeleteResult
import com.mijick.camera.core.GalleryError
import com.mijick.camera.core.GalleryGrouping
import com.mijick.camera.core.GalleryLoadResult
import com.mijick.camera.core.GalleryMedia
import com.mijick.camera.core.GalleryMediaSource
import com.mijick.camera.core.GalleryPermissions
import com.mijick.camera.core.GalleryState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns the gallery session: visibility, loading, grouping, selection and delete.
 * Hosted by [CameraManager] so configuration changes keep the gallery open.
 */
class GalleryManager internal constructor(
    private val scope: CoroutineScope,
    private val contextProvider: () -> Context?,
    private val isRecording: () -> Boolean,
    private val openSession: () -> Unit,
    private val resumeSession: () -> Unit,
) {

    private val _state = MutableStateFlow(GalleryState())
    val state: StateFlow<GalleryState> = _state.asStateFlow()

    private var source: GalleryMediaSource? = null
    private var loadJob: Job? = null
    private var thumbnailLoader: GalleryThumbnailLoader? = null
    private var configuredOnce = false

    var allowShare: Boolean = true
        private set
    var allowDelete: Boolean = true
        private set
    var requestPermissionOnOpen: Boolean = true
        private set

    internal fun configure(
        source: GalleryMediaSource?,
        allowShare: Boolean,
        allowDelete: Boolean,
        requestPermissionOnOpen: Boolean,
    ) {
        // `MCamera` re-applies config on every recomposition; only a real change may reload.
        val unchanged = configuredOnce &&
            this.source === source &&
            this.allowShare == allowShare &&
            this.allowDelete == allowDelete &&
            this.requestPermissionOnOpen == requestPermissionOnOpen

        this.source = source
        this.allowShare = allowShare
        this.allowDelete = allowDelete
        this.requestPermissionOnOpen = requestPermissionOnOpen
        _state.update { it.copy(isConfigured = source != null) }
        if (source == null) {
            configuredOnce = false
            if (_state.value.isVisible) close()
            return
        }
        if (unchanged) return
        configuredOnce = true
        // Populate the cover before the gallery is opened (FR-002).
        reload()
    }

    fun open() {
        if (source == null || isRecording() || _state.value.isVisible) return
        openSession()
        _state.update { it.copy(isVisible = true, selection = emptySet(), error = null) }
        reload()
    }

    fun close() {
        if (!_state.value.isVisible) return
        loadJob?.cancel()
        _state.update { it.copy(isVisible = false, isLoading = false, selection = emptySet()) }
        resumeSession()
    }

    fun refresh() {
        reload()
    }

    fun toggleSelection(id: String) {
        _state.update { state ->
            val selection = state.selection
            state.copy(
                selection = if (id in selection) selection - id else selection + id,
            )
        }
    }

    fun clearSelection() {
        _state.update { it.copy(selection = emptySet()) }
    }

    fun clearError() {
        _state.update { it.copy(error = null) }
    }

    fun setColumnCount(columns: Int) {
        val snapped = com.mijick.camera.core.GalleryColumns.snap(columns)
        _state.update { if (it.columns == snapped) it else it.copy(columns = snapped) }
    }

    /** Pushes the in-flight sidecar basenames so matching tiles can show a spinner (docs §7). */
    internal fun setPendingMotion(baseNames: Set<String>) {
        _state.update {
            if (it.pendingMotionBaseNames == baseNames) it
            else it.copy(pendingMotionBaseNames = baseNames)
        }
    }

    suspend fun deleteSelected() {
        val source = source ?: return
        if (!allowDelete) return
        val ids = _state.value.selection
        if (ids.isEmpty()) return
        val items = _state.value.items.filter { it.id in ids }
        if (items.isEmpty()) return

        // Deleting a motion photo must take its sidecar MP4 with it (docs/motion_snapshot.md).
        val expanded = items.flatMap { media ->
            val sidecar = media.motionVideoUri?.let { uri ->
                media.copy(
                    id = uri.toString(),
                    uri = uri,
                    kind = com.mijick.camera.core.GalleryMediaKind.VIDEO,
                    motionVideoUri = null,
                )
            }
            listOfNotNull(media, sidecar)
        }

        when (val result = source.delete(expanded)) {
            GalleryDeleteResult.Success -> {
                _state.update { it.copy(selection = emptySet()) }
                reload()
            }
            is GalleryDeleteResult.Partial -> {
                _state.update { it.copy(selection = result.failed.toSet()) }
                reload(GalleryError.DeleteFailed(result.failed))
            }
            GalleryDeleteResult.Unsupported -> {
                _state.update { it.copy(error = GalleryError.DeleteFailed(ids.toList())) }
            }
        }
    }

    fun requiredReadPermissions(): Array<String> =
        if (source?.requiresReadPermission == true) GalleryPermissions.requiredReadPermissions()
        else emptyArray()

    internal fun thumbnailLoader(): GalleryThumbnailLoader? {
        val context = contextProvider() ?: return null
        return thumbnailLoader ?: GalleryThumbnailLoader(context.applicationContext)
            .also { thumbnailLoader = it }
    }

    /**
     * Fills dimensions / video duration once the grid is already on screen. Only the entries that
     * gained details are swapped in, so ordering, selection and the cover stay untouched.
     */
    private suspend fun publishEnriched(source: GalleryMediaSource, ordered: List<GalleryMedia>) {
        val enriched = source.enrich(ordered)
        if (enriched.size != ordered.size || enriched === ordered) return
        val byId = enriched.associateBy { it.id }
        _state.update { current ->
            val groups = current.groups.map { group ->
                group.copy(items = group.items.map { byId[it.id] ?: it })
            }
            current.copy(
                items = groups.flatMap { it.items },
                groups = groups,
                cover = current.cover?.let { byId[it.id] ?: it },
            )
        }
    }

    private fun reload(errorOverride: GalleryError? = null) {
        val source = source ?: return
        loadJob?.cancel()
        loadJob = scope.launch {
            _state.update { it.copy(isLoading = true, error = null) }
            val result = try {
                source.load()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                GalleryLoadResult.Failure(GalleryError.LoadFailed)
            }
            when (result) {
                is GalleryLoadResult.Success -> {
                    val paired = withContext(Dispatchers.Default) {
                        com.mijick.camera.core.GalleryMotionPairing.pair(result.items)
                    }
                    val groups = withContext(Dispatchers.Default) {
                        GalleryGrouping.group(paired)
                    }
                    // Keep the flat list in display order so grid indices map onto viewer pages.
                    val ordered = groups.flatMap { group -> group.items }
                    _state.update {
                        it.copy(
                            isLoading = false,
                            items = ordered,
                            groups = groups,
                            cover = ordered.firstOrNull(),
                            error = errorOverride,
                        )
                    }
                    publishEnriched(source, ordered)
                }
                is GalleryLoadResult.Failure -> {
                    val denied = result.error == GalleryError.PermissionDenied
                    _state.update {
                        it.copy(
                            isLoading = false,
                            items = if (denied) emptyList() else it.items,
                            groups = if (denied) emptyList() else it.groups,
                            cover = if (denied) null else it.cover,
                            error = result.error,
                        )
                    }
                }
            }
        }
    }
}
