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
    private val bucketMs: Long = 16L,
    private val emit: (timestampMs: Long, windows: List<ReplayWindowSnapshot>) -> Unit,
) {
    private val lastKnown = LinkedHashMap<String, ReplayWindowSnapshot>()
    private val pending = LinkedHashMap<String, ReplayWindowSnapshot>()
    private var bucketStart = Long.MIN_VALUE
    private var bucketLatest = Long.MIN_VALUE

    init {
        require(bucketMs > 0L)
    }

    fun accept(snapshot: ReplayWindowSnapshot, timestampMs: Long) {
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
    }

    /** Attach starts a new scene immediately so the player can seek to the attach instant. */
    fun onAttach(snapshot: ReplayWindowSnapshot, timestampMs: Long) {
        flush()
        pending[snapshot.id] = snapshot
        bucketStart = timestampMs
        bucketLatest = timestampMs
        flush()
    }

    /** Detach removes the window and immediately emits the remaining scene. */
    fun onDetach(windowId: String, timestampMs: Long) {
        flush()
        lastKnown.remove(windowId)
        pending.remove(windowId)
        bucketStart = timestampMs
        bucketLatest = timestampMs
        if (lastKnown.isNotEmpty()) {
            emit(timestampMs, lastKnown.values.toList())
        } else {
            emit(timestampMs, emptyList())
        }
        bucketStart = Long.MIN_VALUE
        bucketLatest = Long.MIN_VALUE
    }

    fun flush() {
        if (pending.isEmpty() && bucketStart == Long.MIN_VALUE) return
        if (pending.isEmpty() && lastKnown.isEmpty()) {
            bucketStart = Long.MIN_VALUE
            bucketLatest = Long.MIN_VALUE
            return
        }
        val merged = LinkedHashMap(lastKnown)
        for ((id, snap) in pending) {
            merged[id] = snap
        }
        if (merged.isEmpty()) {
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
        emit(timestamp, merged.values.toList())
        lastKnown.clear()
        lastKnown.putAll(merged)
        pending.clear()
        bucketStart = Long.MIN_VALUE
        bucketLatest = Long.MIN_VALUE
    }
}
