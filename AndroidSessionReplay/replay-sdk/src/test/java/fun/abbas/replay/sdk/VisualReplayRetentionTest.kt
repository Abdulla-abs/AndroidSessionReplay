package `fun`.abbas.replay.sdk

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VisualReplayRetentionTest {
    @get:Rule val folder = TemporaryFolder()
    private fun file(name: String, time: Long, size: Int = 10) = folder.newFile(name).apply {
        writeBytes(ByteArray(size)); assertTrue(setLastModified(time))
    }

    @Test fun protectsUnacknowledgedAndPendingFilesAndNeverDeletes() {
        val collected = file("replay-collected.vsc3", 1_000)
        val uncollected = file("replay-uncollected.vsc3", 1_000)
        val pending = file("replay-active.vsc3.pending", 1_000)
        val unrelated = file("other.txt", 1_000)
        val plan = VisualReplayRetention.plan(folder.root,
            setOf(collected.name, pending.name, unrelated.name, "../replay-outside.vsc3"),
            VisualReplayRetentionPolicy(maxFiles = 0), 10_000)
        assertEquals(listOf(collected), plan.deletionCandidates)
        listOf(collected, uncollected, pending, unrelated).forEach { assertTrue(it.exists()) }
    }

    @Test fun ageCountAndByteLimitsKeepNewestAcknowledgedPrefix() {
        val old = file("replay-old.vsc3", 1_000)
        val middle = file("replay-middle.vsc3.enc", 5_000)
        val newest = file("replay-new.vsc3", 9_000)
        val names = setOf(old.name, middle.name, newest.name)
        fun plan(policy: VisualReplayRetentionPolicy) = VisualReplayRetention.plan(folder.root, names, policy, 10_000)
        assertEquals(listOf(old), plan(VisualReplayRetentionPolicy(maxAgeMillis = 6_000)).deletionCandidates)
        assertEquals(listOf(old, middle), plan(VisualReplayRetentionPolicy(maxFiles = 1)).deletionCandidates)
        val limited = plan(VisualReplayRetentionPolicy(maxTotalBytes = 15))
        assertEquals(listOf(old, middle), limited.deletionCandidates)
        assertEquals(1, limited.retainedAcknowledgedFiles)
        assertEquals(10L, limited.retainedAcknowledgedBytes)
    }
}
