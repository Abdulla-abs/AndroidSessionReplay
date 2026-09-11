package `fun`.abbas.replay.recorder.api

import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReplayPrivacyRoundTripInstrumentedTest {

    @Test
    fun set_and_modeOf_roundTrip_allModes_and_clear() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val view = View(context)
        val key = `fun`.abbas.replay.recorder.apibase.R.id.replay_privacy_mode

        assertNotEquals(0, key)
        assertEquals(ReplayPrivacyMode.Default, ReplayPrivacy.modeOf(view))

        for (mode in ReplayPrivacyMode.entries) {
            ReplayPrivacy.set(view, mode)
            assertEquals(mode, view.getTag(key))
            assertEquals(mode, ReplayPrivacy.modeOf(view))
        }

        ReplayPrivacy.clear(view)
        assertEquals(null, view.getTag(key))
        assertEquals(ReplayPrivacyMode.Default, ReplayPrivacy.modeOf(view))
    }
}
