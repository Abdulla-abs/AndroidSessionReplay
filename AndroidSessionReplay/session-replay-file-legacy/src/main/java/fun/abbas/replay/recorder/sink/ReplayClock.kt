package `fun`.abbas.replay.recorder.sink

/**
 * Time source for recorder/sink scheduling. Production uses [SystemReplayClock];
 * tests use [FakeReplayClock] to advance logical time without waiting.
 *
 * Do not inject a fake clock into real-device performance runs.
 */
interface ReplayClock {
    fun elapsedRealtimeMs(): Long
    fun wallClockMs(): Long
}

object SystemReplayClock : ReplayClock {
    override fun elapsedRealtimeMs(): Long = System.currentTimeMillis()
    override fun wallClockMs(): Long = System.currentTimeMillis()
}

class FakeReplayClock(
    var nowMs: Long = 0L,
) : ReplayClock {
    override fun elapsedRealtimeMs(): Long = nowMs
    override fun wallClockMs(): Long = nowMs

    fun advanceBy(deltaMs: Long) {
        require(deltaMs >= 0L) { "deltaMs must be >= 0" }
        nowMs += deltaMs
    }
}
