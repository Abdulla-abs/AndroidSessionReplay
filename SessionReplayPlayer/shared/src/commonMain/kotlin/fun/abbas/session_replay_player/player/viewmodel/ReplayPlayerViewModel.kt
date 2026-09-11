package `fun`.abbas.session_replay_player.player.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import `fun`.abbas.session_replay_player.player.EventWindow
import `fun`.abbas.session_replay_player.player.hitTest
import `fun`.abbas.session_replay_player.player.model.PlayerAction
import `fun`.abbas.session_replay_player.player.model.PlayerEvent
import `fun`.abbas.session_replay_player.player.model.PlayerLoadState
import `fun`.abbas.session_replay_player.player.model.PlayerSettings
import `fun`.abbas.session_replay_player.player.model.PlayerUiState
import `fun`.abbas.session_replay_player.player.model.ReplayFileProtection
import `fun`.abbas.session_replay_player.player.model.buildTimelineAnalysis
import `fun`.abbas.session_replay_player.player.timeline.PlaybackClock
import `fun`.abbas.session_replay_player.player.unreachableNodeRefs
import `fun`.abbas.session_replay_player.replay.ReplayCore
import `fun`.abbas.session_replay_player.replay.export.toPrettyJson
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ReplayFrameKind
import `fun`.abbas.session_replay_player.replay.model.ReplayResource
import `fun`.abbas.session_replay_player.replay.model.ReplayState
import `fun`.abbas.session_replay_player.replay.model.allNodeRefs
import `fun`.abbas.session_replay_player.replay.model.findNode
import `fun`.abbas.session_replay_player.replay.resource.ReplayPlaceholders
import `fun`.abbas.session_replay_player.replay.resource.ReplayResourceLoader
import `fun`.abbas.session_replay_player.replay.resource.ResourceLoadState
import `fun`.abbas.session_replay_player.replay.timeline.FullSnapshotTimeline
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ReplayPlayerViewModel(
    private val resourceLoader: ReplayResourceLoader? = null,
    private val loadDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private val eventsChannel = Channel<PlayerEvent>(Channel.BUFFERED)
    val events = eventsChannel.receiveAsFlow()

    private val clock = PlaybackClock()
    private var timeline: FullSnapshotTimeline? = null
    private var resourcesById: Map<String, ReplayResource> = emptyMap()
    private var playbackJob: Job? = null
    private var loadJob: Job? = null
    private var loadGeneration: Long = 0L
    private var lastStructureRevision: Long? = null
    private val resourceJobs = HashMap<String, Job>()
    private val monotonic = TimeSource.Monotonic
    private var originMark: TimeSource.Monotonic.ValueTimeMark = monotonic.markNow()

    fun onAction(action: PlayerAction) {
        when (action) {
            PlayerAction.OpenFile -> viewModelScope.launch {
                eventsChannel.send(PlayerEvent.RequestOpenFile)
            }
            is PlayerAction.FileSelected -> loadFile(action.sourceName, action.content, action.protection)
            is PlayerAction.DocumentSelected ->
                loadDocument(action.sourceName, action.document, action.protection)
            is PlayerAction.LoadFailed -> failLoad(action.message)
            PlayerAction.Play -> play()
            PlayerAction.Pause -> pause()
            PlayerAction.Stop -> stop()
            PlayerAction.PreviousFrame -> stepFrame(previous = true)
            PlayerAction.NextFrame -> stepFrame(previous = false)
            is PlayerAction.SeekTo -> seekTo(action.positionMs)
            is PlayerAction.JumpToEvent -> jumpToEvent(action.eventIndex)
            PlayerAction.SeekStarted -> clock.beginSeek()
            PlayerAction.SeekEnded -> {
                clock.endSeek(nowRealtimeMs())
                if (clock.isPlaying) ensurePlaybackLoop()
            }
            is PlayerAction.SetSpeed -> {
                clock.setSpeed(action.speed)
                _state.update { it.copy(speed = clock.speed) }
            }
            PlayerAction.ToggleBounds -> _state.update { current ->
                val showBounds = !current.showBounds
                current.copy(
                    showBounds = showBounds,
                    unreachableNodeRefs = if (showBounds) {
                        current.currentState?.unreachableNodeRefs().orEmpty()
                    } else {
                        emptyList()
                    },
                )
            }
            PlayerAction.ToggleEvents -> _state.update { it.copy(showEvents = !it.showEvents) }
            PlayerAction.ToggleScreenshotBase -> _state.update {
                it.copy(showScreenshotBase = !it.showScreenshotBase)
            }
            PlayerAction.ToggleStructuredOverlay -> _state.update {
                it.copy(showStructuredOverlay = !it.showStructuredOverlay)
            }
            PlayerAction.ToggleAppBackgroundColor -> _state.update {
                it.copy(useAppBackgroundColor = !it.useAppBackgroundColor)
            }
            PlayerAction.DismissRecoveryWarning -> _state.update {
                it.copy(recoveryWarning = null, skippedInvalidSnapshotMessage = null)
            }
            is PlayerAction.SelectNode -> _state.update { it.copy(selectedNode = action.node) }
            is PlayerAction.SelectAtSource -> selectAtSource(action.x, action.y)
            PlayerAction.CopyCurrentFrameJson -> copyCurrentFrameJson()
        }
    }

    private fun copyCurrentFrameJson() {
        viewModelScope.launch {
            val snapshot = _state.value
            val replayState = snapshot.currentState
            if (replayState == null || !snapshot.isReady) {
                eventsChannel.send(PlayerEvent.FrameJsonUnavailable("No frame loaded"))
                return@launch
            }
            val json = replayState.toPrettyJson(snapshot.frameKind)
            eventsChannel.send(PlayerEvent.FrameJsonReady(json))
        }
    }

    private fun failLoad(message: String) {
        loadJob?.cancel()
        loadGeneration += 1
        playbackJob?.cancel()
        cancelAllResourceJobs()
        clock.pause()
        timeline = null
        resourcesById = emptyMap()
        lastStructureRevision = null
        clock.reset(0)
        _state.update {
            it.copy(
                loadState = PlayerLoadState.Failed(message),
                positionMs = 0,
                isPlaying = false,
                isCompleted = false,
                currentState = null,
                frameKind = ReplayFrameKind.None,
                activeFullSnapshotTimestampMs = null,
                structureRevisionMs = null,
                canGoPreviousFrame = false,
                canGoNextFrame = false,
                events = emptyList(),
                selectedEventIndex = null,
                selectedNode = null,
                unreachableNodeRefs = emptyList(),
                resourceStates = emptyMap(),
                recoveryWarning = null,
                skippedInvalidSnapshotMessage = null,
                timelineMarkers = emptyList(),
                nodeAppearances = emptyMap(),
            )
        }
    }

    private fun loadFile(
        sourceName: String,
        content: String,
        protection: ReplayFileProtection = ReplayFileProtection.Unencrypted,
    ) {
        beginLoad(sourceName) { generation ->
            val result = withContext(loadDispatcher) {
                when {
                    content.isBlank() -> Result.failure(IllegalArgumentException("Replay file is empty"))
                    else -> ReplayCore.timelineOf(content)
                }
            }
            applyTimelineResult(generation, sourceName, protection, result)
        }
    }

    private fun loadDocument(
        sourceName: String,
        document: ReplayDocument,
        protection: ReplayFileProtection = ReplayFileProtection.Unencrypted,
    ) {
        beginLoad(sourceName) { generation ->
            val result = withContext(loadDispatcher) {
                ReplayCore.timelineOf(document)
            }
            applyTimelineResult(generation, sourceName, protection, result)
        }
    }

    private fun beginLoad(
        sourceName: String,
        block: suspend (generation: Long) -> Unit,
    ) {
        loadJob?.cancel()
        playbackJob?.cancel()
        cancelAllResourceJobs()
        clock.pause()
        timeline = null
        resourcesById = emptyMap()
        lastStructureRevision = null
        val generation = ++loadGeneration
        _state.update {
            PlayerUiState(
                loadState = PlayerLoadState.Loading,
                speed = it.speed,
                showBounds = it.showBounds,
                showEvents = it.showEvents,
                showScreenshotBase = it.showScreenshotBase,
                showStructuredOverlay = it.showStructuredOverlay,
                useAppBackgroundColor = it.useAppBackgroundColor,
            )
        }
        loadJob = viewModelScope.launch {
            block(generation)
        }
    }

    private fun applyTimelineResult(
        generation: Long,
        sourceName: String,
        protection: ReplayFileProtection,
        result: Result<FullSnapshotTimeline>,
    ) {
        if (generation != loadGeneration) return
        result.fold(
            onSuccess = { loaded ->
                if (generation != loadGeneration) return@fold
                timeline = loaded
                resourcesById = loaded.resources.associateBy { it.id }
                clock.reset(loaded.durationMs)
                originMark = monotonic.markNow()
                val resolved = loaded.resolveAt(0).getOrNull()
                lastStructureRevision = resolved?.structureRevisionMs
                val analysis = loaded.buildTimelineAnalysis()
                _state.update {
                    it.copy(
                        loadState = PlayerLoadState.Ready(
                            durationMs = loaded.durationMs,
                            sourceName = sourceName,
                            screenWidthPx = loaded.header.screenWidthPx,
                            screenHeightPx = loaded.header.screenHeightPx,
                            protection = protection,
                        ),
                        positionMs = 0,
                        isPlaying = false,
                        isCompleted = false,
                        currentState = resolved?.state,
                        frameKind = resolved?.frameKind ?: ReplayFrameKind.None,
                        activeFullSnapshotTimestampMs = resolved?.activeFullSnapshotTimestampMs,
                        structureRevisionMs = resolved?.structureRevisionMs,
                        canGoPreviousFrame = loaded.previousFrameTimestamp(0) != null,
                        canGoNextFrame = loaded.nextFrameTimestamp(0) != null,
                        events = loaded.events,
                        timelineMarkers = analysis.markers,
                        nodeAppearances = analysis.nodeAppearances,
                        selectedEventIndex = null,
                        selectedNode = null,
                        unreachableNodeRefs = resolved?.state?.unreachableNodeRefs().orEmpty(),
                        resourceStates = emptyMap(),
                        recoveryWarning = resolved?.recoveryWarning,
                        skippedInvalidSnapshotMessage = resolved?.skippedInvalidSnapshotMessage,
                    )
                }
                ensureResourcesFor(resolved?.state)
            },
            onFailure = { error ->
                if (generation != loadGeneration) return@fold
                timeline = null
                resourcesById = emptyMap()
                lastStructureRevision = null
                clock.reset(0)
                _state.update {
                    it.copy(
                        loadState = PlayerLoadState.Failed(mapLoadError(error)),
                        positionMs = 0,
                        isPlaying = false,
                        isCompleted = false,
                        currentState = null,
                        frameKind = ReplayFrameKind.None,
                        activeFullSnapshotTimestampMs = null,
                        structureRevisionMs = null,
                        canGoPreviousFrame = false,
                        canGoNextFrame = false,
                        events = emptyList(),
                        timelineMarkers = emptyList(),
                        nodeAppearances = emptyMap(),
                        selectedEventIndex = null,
                        selectedNode = null,
                        unreachableNodeRefs = emptyList(),
                        resourceStates = emptyMap(),
                        recoveryWarning = null,
                        skippedInvalidSnapshotMessage = null,
                    )
                }
            },
        )
    }

    private fun play() {
        if (_state.value.loadState !is PlayerLoadState.Ready) return
        clock.play(nowRealtimeMs())
        _state.update { it.copy(isPlaying = clock.isPlaying, isCompleted = false) }
        ensurePlaybackLoop()
        publishPosition(clock.positionMs, force = true)
    }

    private fun pause() {
        clock.pause()
        playbackJob?.cancel()
        _state.update { it.copy(isPlaying = false) }
    }

    private fun stop() {
        clock.stop()
        playbackJob?.cancel()
        _state.update { it.copy(isPlaying = false, isCompleted = false) }
        publishPosition(0, force = true)
    }

    private fun stepFrame(previous: Boolean) {
        if (_state.value.loadState !is PlayerLoadState.Ready) return
        val loaded = timeline ?: return
        val target = if (previous) {
            loaded.previousFrameTimestamp(clock.positionMs)
        } else {
            loaded.nextFrameTimestamp(clock.positionMs)
        } ?: return
        pause()
        _state.update { it.copy(selectedEventIndex = null) }
        seekTo(target)
    }

    private fun jumpToEvent(eventIndex: Int) {
        if (_state.value.loadState !is PlayerLoadState.Ready) return
        val event = _state.value.events.getOrNull(eventIndex) ?: return
        pause()
        _state.update { it.copy(selectedEventIndex = eventIndex) }
        seekTo(event.timestampMs)
    }

    private fun seekTo(positionMs: Long) {
        if (_state.value.loadState !is PlayerLoadState.Ready) return
        clock.seekTo(positionMs)
        val completed = clock.positionMs >= clock.durationMs && clock.durationMs > 0
        _state.update {
            it.copy(
                isPlaying = clock.isPlaying,
                isCompleted = completed,
            )
        }
        if (!clock.isPlaying) {
            playbackJob?.cancel()
        }
        publishPosition(clock.positionMs, force = true)
    }

    private fun selectAtSource(x: Double, y: Double) {
        val hit = _state.value.currentState?.hitTest(x, y)
        _state.update { it.copy(selectedNode = hit?.ref) }
    }

    private fun ensurePlaybackLoop() {
        if (playbackJob?.isActive == true) return
        playbackJob = viewModelScope.launch {
            while (isActive && clock.isPlaying) {
                val tick = clock.tick(nowRealtimeMs())
                publishPosition(tick.positionMs)
                if (tick.completed) {
                    _state.update { it.copy(isPlaying = false, isCompleted = true) }
                    break
                }
                delay(PlayerSettings.PLAYBACK_TICK_MS)
            }
        }
    }

    private fun publishPosition(positionMs: Long, force: Boolean = false) {
        val loaded = timeline ?: return
        val prev = _state.value
        if (!force &&
            positionMs == prev.positionMs &&
            clock.isPlaying == prev.isPlaying
        ) {
            return
        }

        val resolved = loaded.resolveAt(positionMs).getOrNull()
        val revision = resolved?.structureRevisionMs
        val previousState = prev.currentState
        val replayState = if (
            resolved != null &&
            revision != null &&
            revision == lastStructureRevision &&
            previousState != null &&
            (previousState.nodes.isNotEmpty() || previousState.windows.isNotEmpty())
        ) {
            previousState.copy(
                timestampMs = positionMs,
                visibleEvents = loaded.eventsUpTo(positionMs),
                screenshotResourceId = resolved.state.screenshotResourceId,
                windows = resolved.state.windows,
            )
        } else {
            lastStructureRevision = revision
            resolved?.state
        }

        _state.update {
            val retainedSelection = it.selectedNode?.takeIf { ref ->
                replayState?.findNode(ref) != null
            }
            it.copy(
                positionMs = positionMs,
                isPlaying = clock.isPlaying,
                currentState = replayState,
                frameKind = resolved?.frameKind ?: ReplayFrameKind.None,
                activeFullSnapshotTimestampMs = resolved?.activeFullSnapshotTimestampMs,
                structureRevisionMs = resolved?.structureRevisionMs,
                canGoPreviousFrame = loaded.previousFrameTimestamp(positionMs) != null,
                canGoNextFrame = loaded.nextFrameTimestamp(positionMs) != null,
                selectedNode = retainedSelection,
                unreachableNodeRefs = if (it.showBounds) {
                    replayState?.unreachableNodeRefs().orEmpty()
                } else {
                    emptyList()
                },
                recoveryWarning = resolved?.recoveryWarning ?: it.recoveryWarning,
                skippedInvalidSnapshotMessage = resolved?.skippedInvalidSnapshotMessage,
            )
        }
        ensureResourcesFor(replayState)
    }

    private fun ensureResourcesFor(replayState: ReplayState?) {
        val loader = resourceLoader ?: return
        if (replayState == null) return

        val needed = LinkedHashSet<String>()
        replayState.screenshotResourceId?.let { needed += it }
        replayState.allNodeRefs()
            .map { (_, node) -> node }
            .mapNotNull { it.resourceId }
            .forEach { needed += it }

        // Cancel obsolete loads.
        val obsolete = resourceJobs.keys.filter { it !in needed }
        obsolete.forEach { id ->
            resourceJobs.remove(id)?.cancel()
        }

        needed.forEach { id ->
            val existing = _state.value.resourceStates[id]
            if (existing is ResourceLoadState.Ready || existing is ResourceLoadState.Loading) {
                return@forEach
            }
            if (resourceJobs[id]?.isActive == true) return@forEach

            val resource = resourcesById[id]
            if (resource == null) {
                _state.update {
                    it.copy(
                        resourceStates = it.resourceStates + (
                            id to ResourceLoadState.Failed("missing resource $id")
                            ),
                    )
                }
                return@forEach
            }

            _state.update {
                it.copy(resourceStates = it.resourceStates + (id to ResourceLoadState.Loading))
            }
            val generation = loadGeneration
            resourceJobs[id] = viewModelScope.launch(loadDispatcher) {
                val result = runCatching { loader.load(resource) }
                if (generation != loadGeneration) return@launch
                _state.update { current ->
                    val nextState = result.fold(
                        onSuccess = { ResourceLoadState.Ready(it) },
                        onFailure = {
                            ResourceLoadState.Failed(it.message ?: "load failed")
                        },
                    )
                    // Keep placeholder image available via Failed; canvas draws FAILED bitmap.
                    current.copy(resourceStates = current.resourceStates + (id to nextState))
                }
            }
        }
    }

    private fun cancelAllResourceJobs() {
        resourceJobs.values.forEach { it.cancel() }
        resourceJobs.clear()
    }

    private fun nowRealtimeMs(): Long = originMark.elapsedNow().inWholeMilliseconds

    private fun mapLoadError(error: Throwable): String = when {
        error.message?.contains("empty", ignoreCase = true) == true -> "Empty replay file"
        else -> ReplayCore.mapErrorMessage(error)
    }

    /** Events currently shown in the overlay for the active position. */
    fun visibleOverlayEvents() =
        EventWindow.filterVisible(
            events = timeline?.events.orEmpty(),
            positionMs = _state.value.positionMs,
        )

    fun placeholderImage() = ReplayPlaceholders.FAILED
}
