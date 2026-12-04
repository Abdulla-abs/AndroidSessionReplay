package `fun`.abbas.replay.sdk

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureCadenceTest {
    @Test fun idleUsesOneSecondFallback() {
        val cadence = CaptureCadence()
        assertTrue(cadence.shouldSample(0))
        for (time in 100L..900L step 100) assertFalse(cadence.shouldSample(time))
        assertTrue(cadence.shouldSample(1_000))
        assertFalse(cadence.shouldSample(1_100))
    }

    @Test fun changesResumeAtNextTickAndCoalesce() {
        val cadence = CaptureCadence()
        assertTrue(cadence.shouldSample(0))
        cadence.invalidate()
        cadence.invalidate()
        assertTrue(cadence.shouldSample(100))
        assertFalse(cadence.shouldSample(200))
        cadence.invalidate()
        assertTrue(cadence.shouldSample(300))
        assertFalse(cadence.shouldSample(1_200))
        assertTrue(cadence.shouldSample(1_300))
    }
}
