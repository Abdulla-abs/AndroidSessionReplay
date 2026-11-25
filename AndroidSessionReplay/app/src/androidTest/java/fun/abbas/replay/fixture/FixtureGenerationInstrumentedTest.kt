package `fun`.abbas.replay.fixture

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.LegacyComposeControlsActivity
import `fun`.abbas.replay.LegacyMainActivity as MainActivity
import `fun`.abbas.replay.LegacyMixedViewComposeActivity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class FixtureGenerationInstrumentedTest {

    @Test
    fun generateBasicViewFixture() {
        val scenario = FixtureScenarios.basicView
        val outputDir = FixtureUiDriver.prepareOutputDir(scenario.name)

        ActivityScenario.launch<MainActivity>(FixtureUiDriver.fixtureLaunchIntent(scenario.name)).use {
            FixtureUiDriver.clickStart()
            // Allow initial Full Snapshot + OnPreDraw settle.
            FixtureUiDriver.awaitMs(400)
            FixtureUiDriver.bumpText()
            FixtureUiDriver.awaitMs(350)
            FixtureUiDriver.scrollDemoList()
            FixtureUiDriver.awaitMs(400)
            FixtureUiDriver.bumpText()
            FixtureUiDriver.awaitMs(350)
            FixtureUiDriver.clickStopAndAwait()
        }

        FixtureUiDriver.finalizeArtifacts(scenario, outputDir)
        assertArtifacts(outputDir, scenario.name)
    }

    @Test
    fun generatePauseResumeFixture() {
        val scenario = FixtureScenarios.pauseResume
        val outputDir = FixtureUiDriver.prepareOutputDir(scenario.name)

        ActivityScenario.launch<MainActivity>(FixtureUiDriver.fixtureLaunchIntent(scenario.name)).use {
            FixtureUiDriver.clickStart()
            FixtureUiDriver.awaitMs(500)
            FixtureUiDriver.clickPause()
            // Pause window: ordinary frames must not keep growing from UI ticks (auto-tick off).
            FixtureUiDriver.awaitMs(800)
            FixtureUiDriver.clickResume()
            FixtureUiDriver.awaitMs(500)
            FixtureUiDriver.clickStopAndAwait()
        }

        FixtureUiDriver.finalizeArtifacts(scenario, outputDir)
        assertArtifacts(outputDir, scenario.name)
    }

    @Test
    fun generatePrivacyEditTextFixture() {
        val scenario = FixtureScenarios.privacyEditText
        val outputDir = FixtureUiDriver.prepareOutputDir(scenario.name)

        ActivityScenario.launch<MainActivity>(FixtureUiDriver.fixtureLaunchIntent(scenario.name)).use {
            FixtureUiDriver.clickStart()
            FixtureUiDriver.awaitMs(300)
            FixtureUiDriver.typePlainAndPassword(
                plain = "plain-secret-value",
                password = "secret-password",
            )
            FixtureUiDriver.awaitMs(500)
            FixtureUiDriver.clickStopAndAwait()
        }

        FixtureUiDriver.finalizeArtifacts(scenario, outputDir)
        assertArtifacts(outputDir, scenario.name)

        val replayText = File(outputDir, "${scenario.name}.replay").readText(Charsets.UTF_8)
        assertTrue(
            "PrivacyFailed: plaintext password leaked into replay",
            !replayText.contains("secret-password"),
        )
        assertTrue(
            "PrivacyFailed: plaintext edit text leaked into replay",
            !replayText.contains("plain-secret-value"),
        )
    }

    @Test
    fun generatePrivacyControlsFixture() {
        val scenario = FixtureScenarios.privacyControls
        val outputDir = FixtureUiDriver.prepareOutputDir(scenario.name)

        ActivityScenario.launch<MainActivity>(FixtureUiDriver.fixtureLaunchIntent(scenario.name)).use {
            FixtureUiDriver.clickStart()
            FixtureUiDriver.awaitMs(300)
            FixtureUiDriver.typePlainAndPassword(
                plain = "SECRET_EDIT_TEXT_9F31",
                password = "SECRET_PASSWORD_7A22",
            )
            FixtureUiDriver.awaitMs(600)
            FixtureUiDriver.clickStopAndAwait()
        }

        FixtureUiDriver.finalizeArtifacts(scenario, outputDir)
        assertArtifacts(outputDir, scenario.name)

        val replayText = File(outputDir, "${scenario.name}.replay").readText(Charsets.UTF_8)
        for (secret in listOf(
            "SECRET_EDIT_TEXT_9F31",
            "SECRET_PASSWORD_7A22",
            "SECRET_BLOCKED_CHILD_4C18",
            "BlockedChildSecret",
            "MaskedAccountName",
        )) {
            assertTrue("PrivacyFailed: leaked $secret", !replayText.contains(secret))
        }
        assertTrue(
            "ContractFailed: privacy-controls missing blocked type",
            replayText.contains("\"type\":\"blocked\"") || replayText.contains("\"type\": \"blocked\""),
        )
    }

    @Test
    fun generateRecyclerScrollFixture() {
        val scenario = FixtureScenarios.recyclerScroll
        val outputDir = FixtureUiDriver.prepareOutputDir(scenario.name)

        ActivityScenario.launch<MainActivity>(FixtureUiDriver.fixtureLaunchIntent(scenario.name)).use {
            FixtureUiDriver.clickStart()
            FixtureUiDriver.awaitMs(500)
            FixtureUiDriver.scrollDemoListDeep()
            FixtureUiDriver.awaitMs(800)
            FixtureUiDriver.clickStopAndAwait()
        }

        FixtureUiDriver.finalizeArtifacts(scenario, outputDir)
        assertArtifacts(outputDir, scenario.name)
    }

    @Test
    fun generateScreenNavigationFixture() {
        val scenario = FixtureScenarios.screenNavigation
        val outputDir = FixtureUiDriver.prepareOutputDir(scenario.name)

        ActivityScenario.launch<MainActivity>(FixtureUiDriver.fixtureLaunchIntent(scenario.name)).use {
            FixtureUiDriver.clickStart()
            FixtureUiDriver.awaitMs(500)
            FixtureUiDriver.openDetailScreen()
            FixtureUiDriver.awaitMs(700)
            FixtureUiDriver.backFromDetail()
            FixtureUiDriver.awaitMs(700)
            FixtureUiDriver.clickStopAndAwait()
        }

        FixtureUiDriver.finalizeArtifacts(scenario, outputDir)
        assertArtifacts(outputDir, scenario.name)
    }

    @Test
    fun generateComposeControlsFixture() {
        val scenario = FixtureScenarios.composeControls
        val outputDir = FixtureUiDriver.prepareOutputDir(scenario.name)

        ActivityScenario.launch<LegacyComposeControlsActivity>(
            FixtureUiDriver.fixtureLaunchIntent(
                activityClass = LegacyComposeControlsActivity::class.java,
                scenarioName = scenario.name,
                seedSecrets = true,
            ),
        ).use {
            FixtureUiDriver.clickStart()
            FixtureUiDriver.awaitMs(500)
            FixtureUiDriver.bumpComposeText()
            FixtureUiDriver.awaitMs(700)
            FixtureUiDriver.clickStopAndAwait()
        }

        FixtureUiDriver.finalizeArtifacts(scenario, outputDir)
        assertArtifacts(outputDir, scenario.name)

        val replayText = File(outputDir, "${scenario.name}.replay").readText(Charsets.UTF_8)
        for (secret in listOf(
            "SECRET_EDIT_TEXT_9F31",
            "SECRET_PASSWORD_7A22",
            "ComposeBlockedSecret",
            "ComposeMaskedName",
        )) {
            assertTrue("PrivacyFailed: leaked $secret", !replayText.contains(secret))
        }
        assertTrue(replayText.contains("ComposePublicAlias"))
        assertTrue(
            replayText.contains("\"type\":\"blocked\"") || replayText.contains("\"type\": \"blocked\""),
        )
    }

    @Test
    fun generateMixedViewComposeFixture() {
        val scenario = FixtureScenarios.mixedViewCompose
        val outputDir = FixtureUiDriver.prepareOutputDir(scenario.name)

        ActivityScenario.launch<LegacyMixedViewComposeActivity>(
            FixtureUiDriver.fixtureLaunchIntent(
                activityClass = LegacyMixedViewComposeActivity::class.java,
                scenarioName = scenario.name,
            ),
        ).use {
            FixtureUiDriver.clickStart()
            FixtureUiDriver.awaitMs(700)
            FixtureUiDriver.clickStopAndAwait()
        }

        FixtureUiDriver.finalizeArtifacts(scenario, outputDir)
        assertArtifacts(outputDir, scenario.name)

        val replayText = File(outputDir, "${scenario.name}.replay").readText(Charsets.UTF_8)
        assertTrue(!replayText.contains("MixedBlockedSecret"))
        assertTrue(replayText.contains("ViewSidePublic"))
        assertTrue(replayText.contains("ComposeUnderView"))
    }

    private fun assertArtifacts(outputDir: File, name: String) {
        assertTrue(File(outputDir, "$name.replay").exists())
        assertTrue(File(outputDir, "manifest.json").exists())
        assertTrue(File(outputDir, "expected.json").exists())
        val summaryFile = File(outputDir, "summary.json")
        assertTrue(summaryFile.exists())
        val summary = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
        }.decodeFromString(FixtureGenerationSummary.serializer(), summaryFile.readText(Charsets.UTF_8))
        assertTrue("summary.runId must be present", summary.runId.isNotBlank())
        assertTrue("summary.generatedAtMs must be set", summary.generatedAtMs > 0L)
        assertTrue("summary.deviceFingerprint must be set", summary.deviceFingerprint.isNotBlank())
        assertTrue(
            "summary.replaySha256 invalid",
            summary.replaySha256.matches(Regex("^[a-f0-9]{64}$")),
        )
        assertTrue("summary.recorderVersion must be set", summary.recorderVersion.isNotBlank())
        val replayBytes = File(outputDir, "$name.replay").readBytes()
        assertTrue(
            "summary.replaySha256 must match replay bytes",
            summary.replaySha256 == FixtureArtifactBuilder.sha256Hex(replayBytes),
        )
    }
}
