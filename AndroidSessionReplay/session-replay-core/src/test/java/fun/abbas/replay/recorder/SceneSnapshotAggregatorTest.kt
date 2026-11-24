package `fun`.abbas.replay.recorder

import `fun`.abbas.replay.recorder.internal.SceneSnapshotAggregator
import `fun`.abbas.replay.recorder.writer.model.ReplayWindowSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneSnapshotAggregatorTest {
    @Test fun imageSourceCannotResurrectReplacedOrDetachedScene() {
        val emitted = mutableListOf<List<ReplayWindowSnapshot>>()
        val aggregator = SceneSnapshotAggregator(16) { _, snapshots -> emitted += snapshots }
        val first = Any(); val next = Any()
        aggregator.accept(window("activity", 0, "old"), 0, source = first)
        aggregator.flush()
        aggregator.accept(window("activity", 0, "new"), 20, source = next)
        assertTrue(!aggregator.isCurrentSource("activity", first))
        assertTrue(aggregator.isCurrentSource("activity", next))
        aggregator.flush()
        assertEquals("old", emitted[0].single().name)
        assertEquals("new", emitted[1].single().name)
        aggregator.onDetach("activity", 30)
        assertTrue(!aggregator.isCurrentSource("activity", next))
    }
    @Test
    fun coalescesWindowsInSameTimeBucket() {
        val emitted = mutableListOf<List<ReplayWindowSnapshot>>()
        val aggregator = SceneSnapshotAggregator(16) { _, snapshots -> emitted += snapshots }
        aggregator.accept(window("activity", 0), 100)
        aggregator.accept(window("dialog", 1), 108)
        aggregator.flush()
        assertEquals(listOf("activity", "dialog"), emitted.single().map { it.id })
    }

    @Test
    fun reusesMissingWindowsFromPreviousScene() {
        val emitted = mutableListOf<List<ReplayWindowSnapshot>>()
        val aggregator = SceneSnapshotAggregator(16) { _, snapshots -> emitted += snapshots }
        aggregator.accept(window("activity", 0, name = "a0"), 0)
        aggregator.accept(window("dialog", 1, name = "d0"), 0)
        aggregator.flush()
        aggregator.accept(window("activity", 0, name = "a1"), 20)
        aggregator.flush()
        assertEquals(2, emitted.size)
        assertEquals(setOf("activity", "dialog"), emitted[1].map { it.id }.toSet())
        assertEquals("a1", emitted[1].first { it.id == "activity" }.name)
        assertEquals("d0", emitted[1].first { it.id == "dialog" }.name)
    }

    @Test
    fun attachAndDetachFlushImmediately() {
        val emitted = mutableListOf<Pair<Long, List<String>>>()
        val aggregator = SceneSnapshotAggregator(16) { ts, snapshots ->
            emitted += ts to snapshots.map { it.id }
        }
        aggregator.onAttach(window("activity", 0), 10)
        aggregator.onAttach(window("dialog", 1), 20)
        aggregator.onDetach("dialog", 30)
        assertEquals(listOf("activity"), emitted[0].second)
        assertEquals(listOf("activity", "dialog"), emitted[1].second)
        assertEquals(listOf("activity"), emitted[2].second)
        assertTrue(emitted.map { it.first }.containsAll(listOf(10L, 20L, 30L)))
    }

    @Test
    fun flushUsesLatestTimestampInBucket() {
        val emitted = mutableListOf<Long>()
        val aggregator = SceneSnapshotAggregator(16) { ts, _ -> emitted += ts }
        aggregator.accept(window("activity", 0), 1)
        aggregator.accept(window("dialog", 1), 10)
        aggregator.accept(window("activity", 0, name = "a2"), 15)
        aggregator.flush()
        assertEquals(listOf(15L), emitted)
    }

    @Test
    fun crossBucketUsesLatestPerBucket() {
        val emitted = mutableListOf<Long>()
        val aggregator = SceneSnapshotAggregator(16) { ts, _ -> emitted += ts }
        aggregator.accept(window("activity", 0), 0)
        aggregator.accept(window("dialog", 1), 8)
        aggregator.accept(window("activity", 0, name = "next"), 20)
        aggregator.flush()
        assertEquals(listOf(8L, 20L), emitted)
    }

    @Test
    fun outOfOrderTimestampStaysInBucketAndKeepsLatest() {
        val emitted = mutableListOf<Long>()
        val aggregator = SceneSnapshotAggregator(16) { ts, _ -> emitted += ts }
        aggregator.accept(window("activity", 0), 10)
        aggregator.accept(window("dialog", 1), 5)
        aggregator.flush()
        assertEquals(listOf(10L), emitted)
    }

    @Test
    fun eventAlignedTimestampSurvivesAttachThenAccept() {
        val emitted = mutableListOf<Pair<Long, List<String>>>()
        val aggregator = SceneSnapshotAggregator(16) { ts, snapshots ->
            emitted += ts to snapshots.map { it.id }
        }
        aggregator.onAttach(window("activity", 0), 50)
        aggregator.accept(window("activity", 0, name = "tick"), 50)
        aggregator.flush()
        assertEquals(listOf(50L, 50L), emitted.map { it.first })
        assertEquals(listOf("activity"), emitted[1].second)
    }

    private fun window(id: String, zIndex: Int, name: String = id) = ReplayWindowSnapshot(
        id = id,
        name = name,
        zIndex = zIndex,
        windowType = if (id == "dialog") "dialog" else "activity",
    )
}
