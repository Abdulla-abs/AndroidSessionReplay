package `fun`.abbas.replay.recorder.internal

import `fun`.abbas.replay.recorder.writer.model.ReplayWindowSnapshot

/**
 * Coalesces per-window snapshots into scene frames on the writer thread.
 *
 * Contract:
 * - Same time bucket: dedupe by windowId (last write wins)
 * - Missing windows in a bucket reuse [lastKnown]
 * - [onAttach] / [onDetach] flush immediately
 * - [flush] before stop emits the merged scene
 * - Emitted scene timestamp is the **latest** snapshot timestamp accepted in the
 *   bucket (not bucket start), so Player seek aligns with the last sampled state
 */
internal class SceneSnapshotAggregator(
    private val bucketMs: Long,
    private val emit: (timestampMs: Long, windows: List<ReplayWindowSnapshot>, forceFull: Boolean) -> Unit,
) {
    constructor(
        bucketMs: Long = 16L,
        emit: (timestampMs: Long, windows: List<ReplayWindowSnapshot>) -> Unit,
    ) : this(bucketMs, { timestampMs, windows, _ -> emit(timestampMs, windows) })

    private val lastKnown = LinkedHashMap<String, ReplayWindowSnapshot>()
    private val pending = LinkedHashMap<String, ReplayWindowSnapshot>()
    private val sources = HashMap<String, Any>()
    private var bucketStart = Long.MIN_VALUE
    private var bucketLatest = Long.MIN_VALUE
    private var forceFull = false

    init {
        require(bucketMs > 0L)
    }

    fun accept(snapshot: ReplayWindowSnapshot, timestampMs: Long, requireFull: Boolean = false, source: Any? = null) {
        if (bucketStart == Long.MIN_VALUE) {
            bucketStart = timestampMs
            bucketLatest = timestampMs
        } else if (timestampMs - bucketStart >= bucketMs) {
            flush()
            bucketStart = timestampMs
            bucketLatest = timestampMs
        } else if (timestampMs > bucketLatest) {
            bucketLatest = timestampMs
        }
        pending[snapshot.id] = snapshot
        if (source != null) sources[snapshot.id] = source
        forceFull = forceFull || requireFull
    }

    fun isCurrentSource(windowId: String, source: Any): Boolean = sources[windowId] === source

    fun acceptIfChanged(snapshot: ReplayWindowSnapshot, timestampMs: Long, source: Any? = null) {
        if ((pending[snapshot.id] ?: lastKnown[snapshot.id]) != snapshot) {
            accept(snapshot, timestampMs, source = source)
        } else if (source != null) {
            sources[snapshot.id] = source
        }
    }

    /** Attach starts a new scene immediately so the player can seek to the attach instant. */
    fun onAttach(snapshot: ReplayWindowSnapshot, timestampMs: Long, source: Any? = null) {
        flush()
        accept(snapshot, timestampMs, requireFull = true, source = source)
        flush()
    }

    /** Detach removes the window and immediately emits the remaining scene. */
    fun onDetach(windowId: String, timestampMs: Long) {
        flush()
        lastKnown.remove(windowId)
        pending.remove(windowId)
        sources.remove(windowId)
        emit(timestampMs, lastKnown.values.toList(), true)
    }

    fun flush() {
        if (pending.isEmpty() && bucketStart == Long.MIN_VALUE) return
        if (pending.isEmpty() && lastKnown.isEmpty()) {
            bucketStart = Long.MIN_VALUE
            bucketLatest = Long.MIN_VALUE
            return
        }
        for ((id, snap) in pending) {
            lastKnown[id] = snap
        }
        if (lastKnown.isEmpty()) {
            pending.clear()
            bucketStart = Long.MIN_VALUE
            bucketLatest = Long.MIN_VALUE
            return
        }
        val timestamp = when {
            bucketLatest != Long.MIN_VALUE -> bucketLatest
            bucketStart != Long.MIN_VALUE -> bucketStart
            else -> 0L
        }
        emit(timestamp, lastKnown.values.toList(), forceFull)
        forceFull = false
        pending.clear()
        bucketStart = Long.MIN_VALUE
        bucketLatest = Long.MIN_VALUE
    }
}
