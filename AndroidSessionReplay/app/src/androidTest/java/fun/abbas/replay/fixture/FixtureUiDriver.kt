package `fun`.abbas.replay.fixture

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.swipeUp
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import `fun`.abbas.replay.LegacyComposeControlsActivity
import `fun`.abbas.replay.LegacyMainActivity as MainActivity
import `fun`.abbas.replay.LegacyMixedViewComposeActivity
import `fun`.abbas.replay.R
import `fun`.abbas.replay.recorder.SessionReplayTestSupport
import org.hamcrest.Matchers.containsString
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Shared Espresso helpers for fixture generation against the visible demo UI.
 */
object FixtureUiDriver {
    fun fixtureLaunchIntent(scenarioName: String): Intent =
        fixtureLaunchIntent(MainActivity::class.java, scenarioName)

    fun fixtureLaunchIntent(
        activityClass: Class<out android.app.Activity>,
        scenarioName: String,
        seedSecrets: Boolean = false,
    ): Intent {
        // Fixtures remain JSON Format v1 even when the Demo app defaults to PROTOBUF_V1.
        SessionReplayTestSupport.install(SessionReplayTestSupport.jsonDemoConfig())
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        return Intent(context, activityClass).apply {
            putExtra(MainActivity.EXTRA_USE_EXTERNAL_FILES, true)
            putExtra(MainActivity.EXTRA_REPLAY_SUBDIR, "fixtures/$scenarioName")
            putExtra(MainActivity.EXTRA_REPLAY_FILE_NAME, "$scenarioName.replay")
            putExtra(MainActivity.EXTRA_PLAINTEXT_RECORDING, true)
            putExtra(MainActivity.EXTRA_AUTO_TICK, false)
            if (activityClass == LegacyComposeControlsActivity::class.java) {
                putExtra(LegacyComposeControlsActivity.EXTRA_USE_EXTERNAL_FILES, true)
                putExtra(LegacyComposeControlsActivity.EXTRA_REPLAY_SUBDIR, "fixtures/$scenarioName")
                putExtra(LegacyComposeControlsActivity.EXTRA_REPLAY_FILE_NAME, "$scenarioName.replay")
                putExtra(LegacyComposeControlsActivity.EXTRA_PLAINTEXT_RECORDING, true)
                putExtra(LegacyComposeControlsActivity.EXTRA_SEED_SECRETS, seedSecrets)
            }
            if (activityClass == LegacyMixedViewComposeActivity::class.java) {
                putExtra(LegacyMixedViewComposeActivity.EXTRA_USE_EXTERNAL_FILES, true)
                putExtra(LegacyMixedViewComposeActivity.EXTRA_REPLAY_SUBDIR, "fixtures/$scenarioName")
                putExtra(LegacyMixedViewComposeActivity.EXTRA_REPLAY_FILE_NAME, "$scenarioName.replay")
                putExtra(LegacyMixedViewComposeActivity.EXTRA_PLAINTEXT_RECORDING, true)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
    }

    fun bumpComposeText() {
        onView(withId(R.id.btnBumpComposeText)).perform(click())
        waitForIdle()
    }

    fun prepareOutputDir(scenarioName: String): File {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = context.getExternalFilesDir(null)
            ?: error("GenerationFailed: external files dir unavailable")
        val dir = File(root, "fixtures/$scenarioName")
        if (dir.exists()) {
            dir.listFiles()?.forEach { child ->
                if (child.isFile) child.delete()
            }
        } else {
            dir.mkdirs()
        }
        return dir
    }

    fun clickStart() {
        onView(withId(R.id.btnStart)).perform(click())
        waitForIdle()
        waitUntil(5_000) { statusContains("Recording") }
    }

    fun clickPause() {
        onView(withId(R.id.btnPause)).perform(click())
        waitForIdle()
        waitUntil(5_000) { statusContains("Paused") }
    }

    fun clickResume() {
        onView(withId(R.id.btnResume)).perform(click())
        waitForIdle()
        waitUntil(5_000) { statusContains("Recording") }
    }

    fun clickStopAndAwait() {
        onView(withId(R.id.btnStop)).perform(click())
        waitForIdle()
        waitUntil(20_000) { statusContains("Stopped") }
    }

    fun bumpText() {
        onView(withId(R.id.btnBumpText)).perform(click())
        waitForIdle()
    }

    fun scrollDemoList() {
        onView(withId(R.id.demoList)).perform(swipeUp())
        waitForIdle()
        onView(withId(R.id.demoList)).perform(swipeUp())
        waitForIdle()
    }

    /** Deeper scroll for recycler-scroll fixtures so later items enter the tree. */
    fun scrollDemoListDeep() {
        repeat(6) {
            onView(withId(R.id.demoList)).perform(swipeUp())
            waitForIdle()
            awaitMs(120)
        }
    }

    fun openDetailScreen() {
        onView(withId(R.id.btnOpenDetail)).perform(click())
        waitForIdle()
        waitUntil(5_000) {
            try {
                onView(withId(R.id.detailTitle)).check(matches(withText(containsString("Detail"))))
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    fun backFromDetail() {
        onView(withId(R.id.btnBackHome)).perform(click())
        waitForIdle()
        waitUntil(5_000) {
            try {
                onView(withId(R.id.homeTitle)).check(matches(withText(containsString("Home"))))
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    fun typePlainAndPassword(plain: String, password: String) {
        onView(withId(R.id.plainInput)).perform(replaceText(plain), closeSoftKeyboard())
        onView(withId(R.id.passwordInput)).perform(replaceText(password), closeSoftKeyboard())
        waitForIdle()
    }

    fun awaitMs(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            waitForIdle()
            Thread.sleep(50)
        }
        waitForIdle()
    }

    fun finalizeArtifacts(scenario: FixtureScenario, outputDir: File) {
        val replayFile = File(outputDir, "${scenario.name}.replay")
        waitUntil(15_000) { replayFile.exists() && replayFile.length() > 0L }
        val document = FixtureArtifactBuilder.decodeAndValidate(replayFile)
        val freshness = FixtureFreshness(
            deviceFingerprint = android.os.Build.FINGERPRINT,
        )
        FixtureArtifactBuilder.writeArtifacts(
            outputDir = outputDir,
            scenario = scenario,
            document = document,
            replayFileName = replayFile.name,
            freshness = freshness,
        )
        // Survive post-test uninstall so host `adb pull` can promote fixtures.
        mirrorToPublicPullDir(outputDir, scenario.name)
    }

    /**
     * Copies fixture artifacts to Download/asr-fixtures/<name>/.
     * Survives post-test uninstall and is readable by host `adb pull`.
     * API 29+ uses MediaStore.Downloads; older devices use legacy filesystem paths.
     */
    fun mirrorToPublicPullDir(outputDir: File, scenarioName: String) {
        val files = outputDir.listFiles()?.filter { it.isFile }.orEmpty()
        require(files.isNotEmpty()) { "GenerationFailed: nothing to mirror from ${outputDir.absolutePath}" }

        shell("rm -rf /sdcard/Download/asr-fixtures/$scenarioName")
        shell("rm -rf /storage/emulated/0/Download/asr-fixtures/$scenarioName")

        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val context = ApplicationProvider.getApplicationContext<android.content.Context>()
            MediaStoreFixtureMirror.mirror(context, files, scenarioName)
        } else {
            mirrorViaLegacyFilesystem(files, scenarioName)
        }
    }

    private fun mirrorViaLegacyFilesystem(files: List<File>, scenarioName: String) {
        ensureLegacyStoragePermission()
        val destDir = File("/sdcard/Download/asr-fixtures/$scenarioName")
        if (!destDir.exists() && !destDir.mkdirs()) {
            shell("mkdir -p ${destDir.absolutePath}")
        }
        require(destDir.exists() || destDir.mkdirs()) {
            "GenerationFailed: cannot create ${destDir.absolutePath} on API ${android.os.Build.VERSION.SDK_INT}"
        }
        for (file in files) {
            val target = File(destDir, file.name)
            file.inputStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            require(target.exists() && target.length() > 0L) {
                "GenerationFailed: legacy File copy failed for ${file.name} " +
                    "(${file.length()} bytes) -> ${target.absolutePath}"
            }
        }
    }

    private fun ensureLegacyStoragePermission() {
        if (android.os.Build.VERSION.SDK_INT !in 23..28) return
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        ui.grantRuntimePermission(context.packageName, android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        ui.grantRuntimePermission(context.packageName, android.Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun shell(command: String): String {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return pfd.use { descriptor ->
            java.io.FileInputStream(descriptor.fileDescriptor).use { input ->
                input.readBytes().toString(Charsets.UTF_8)
            }
        }
    }

    private fun statusContains(fragment: String): Boolean = try {
        onView(withId(R.id.statusText)).check(matches(withText(containsString(fragment))))
        true
    } catch (_: Throwable) {
        false
    }

    private fun waitForIdle() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (condition()) return
            waitForIdle()
            Thread.sleep(50)
        }
        error("GenerationFailed: timed out after ${timeoutMs}ms waiting for condition")
    }
}
