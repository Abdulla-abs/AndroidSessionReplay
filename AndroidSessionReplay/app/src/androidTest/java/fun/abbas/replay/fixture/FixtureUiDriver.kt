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
import `fun`.abbas.replay.MainActivity
import `fun`.abbas.replay.R
import org.hamcrest.Matchers.containsString
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Shared Espresso helpers for fixture generation against the visible demo UI.
 */
object FixtureUiDriver {
    fun fixtureLaunchIntent(scenarioName: String): Intent {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_USE_EXTERNAL_FILES, true)
            putExtra(MainActivity.EXTRA_REPLAY_SUBDIR, "fixtures/$scenarioName")
            putExtra(MainActivity.EXTRA_REPLAY_FILE_NAME, "$scenarioName.replay")
            putExtra(MainActivity.EXTRA_AUTO_TICK, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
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
     * Copies fixture artifacts to Download/asr-fixtures/<name>/ via MediaStore.
     * Survives package uninstall and is readable by `adb pull`.
     */
    fun mirrorToPublicPullDir(outputDir: File, scenarioName: String) {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val resolver = context.contentResolver
        val relativePath = "Download/asr-fixtures/$scenarioName"

        // Hard wipe: MediaStore delete alone can leave stale names and cause "(1)" duplicates.
        shell("rm -rf /sdcard/Download/asr-fixtures/$scenarioName")
        shell("rm -rf /storage/emulated/0/Download/asr-fixtures/$scenarioName")
        deleteMediaStoreDownloads(resolver, scenarioName)

        val files = outputDir.listFiles()?.filter { it.isFile }.orEmpty()
        require(files.isNotEmpty()) { "GenerationFailed: nothing to mirror from ${outputDir.absolutePath}" }
        for (file in files) {
            val mime = when {
                file.name.endsWith(".json") -> "application/json"
                // Keep .replay extension; application/json makes MediaStore append .json.
                file.name.endsWith(".replay") -> "application/octet-stream"
                else -> "application/octet-stream"
            }
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime)
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("GenerationFailed: MediaStore insert failed for ${file.name}")
            resolver.openOutputStream(uri)?.use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
            } ?: error("GenerationFailed: cannot open MediaStore stream for ${file.name}")
            values.clear()
            values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
    }

    private fun deleteMediaStoreDownloads(
        resolver: android.content.ContentResolver,
        scenarioName: String,
    ) {
        val projection = arrayOf(android.provider.MediaStore.Downloads._ID)
        resolver.query(
            android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            projection,
            "${android.provider.MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("%asr-fixtures/$scenarioName%"),
            null,
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Downloads._ID)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                resolver.delete(
                    android.content.ContentUris.withAppendedId(
                        android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        id,
                    ),
                    null,
                    null,
                )
            }
        }
    }

    private fun shell(command: String) {
        val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        pfd.use { descriptor ->
            java.io.FileInputStream(descriptor.fileDescriptor).use { input ->
                input.readBytes()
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
