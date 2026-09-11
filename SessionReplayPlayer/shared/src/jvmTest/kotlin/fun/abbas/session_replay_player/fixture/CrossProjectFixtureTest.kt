package `fun`.abbas.session_replay_player.fixture

import kotlin.test.Test
import kotlin.test.assertTrue

class CrossProjectFixtureTest {
    private val runner = CrossProjectFixtureRunner()

    @Test
    fun committedV1FixturesPassDecoderTimelineAndExpected() {
        val ran = runner.runAllFromClasspath("fixtures/v1")
        val expected = listOf(
            "basic-view",
            "compose-controls",
            "diff-recovery",
            "diff-then-late-full",
            "full-then-diff",
            "mixed-view-compose",
            "pause-resume",
            "privacy-controls",
            "privacy-edit-text",
            "recycler-scroll",
            "screen-navigation",
            "screenshot-only",
            "transparent-overlay",
        )
        for (name in expected) {
            assertTrue(
                name in ran,
                "expected committed fixture $name under fixtures/v1; found=$ran",
            )
        }
        for (name in ran) {
            assertTrue(NAME_REGEX.matches(name), "invalid fixture dir name: $name")
        }
    }

    companion object {
        private val NAME_REGEX = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")
    }
}
