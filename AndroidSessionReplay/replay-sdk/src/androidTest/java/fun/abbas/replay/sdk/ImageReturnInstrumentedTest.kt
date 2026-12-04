package `fun`.abbas.replay.sdk

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `fun`.abbas.replay.format.VisualEvent
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRecordingReader
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ImageReturnInstrumentedTest {
    @Test
    fun realRecordingBindsChangedPngAndSkipsPausedContent() {
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            val results = ArrayBlockingQueue<VisualRecordingResult>(1)
            lateinit var recording: VisualRecording
            lateinit var image: ImageView
            lateinit var directory: File
            var redCacheBytes = 0
            var samplesBeforeResume = 0L
            scenario.onActivity { activity ->
                directory = File(activity.cacheDir, "image-return-${System.nanoTime()}")
                image = ImageView(activity).apply { setImageDrawable(ColorDrawable(Color.RED)) }
                activity.setContentView(FrameLayout(activity).apply {
                    addView(image, FrameLayout.LayoutParams(96, 96))
                })
                recording = (VisualReplay.start(activity, VisualReplayConfig(
                    outputDirectory = directory, collectDiagnostics = true,
                ), results::offer) as VisualStartResult.Started).recording
                recording.attach(activity.window)
            }
            try {
                await(scenario, "initial red PNG binding") {
                    val stats = checkNotNull(recording.diagnostics())
                    stats.peakImageBindings > 0 && stats.peakImageCacheBytes > 0
                }
                scenario.onActivity {
                    redCacheBytes = checkNotNull(recording.diagnostics()).peakImageCacheBytes
                    recording.recordEvent("test:image-blue")
                    image.setImageDrawable(ColorDrawable(Color.BLUE))
                }
                // The second unique image enters the cache only after its binding is committed.
                await(scenario, "changed blue PNG binding") {
                    checkNotNull(recording.diagnostics()).peakImageCacheBytes > redCacheBytes
                }
                scenario.onActivity {
                    recording.recordEvent("test:blue-bound")
                    recording.pause()
                    image.setImageDrawable(ColorDrawable(Color.GREEN))
                    recording.recordEvent("test:paused-event-must-not-exist")
                }
                SystemClock.sleep(350)
                scenario.onActivity {
                    image.setImageDrawable(ColorDrawable(Color.RED))
                    samplesBeforeResume = checkNotNull(recording.diagnostics()).samples
                    recording.resume()
                }
                await(scenario, "resumed red PNG binding") {
                    val stats = checkNotNull(recording.diagnostics())
                    stats.samples > samplesBeforeResume && stats.reusedImageBindings > 0
                }
                scenario.onActivity { recording.recordEvent("test:red-resumed") }
            } finally {
                scenario.onActivity { if (!recording.isStopped) recording.stop() }
            }
            val result = results.poll(12, TimeUnit.SECONDS)
            assertTrue("Recording must finish: $result", result is VisualRecordingResult.Published)
            assertTrue("Exactly one terminal callback", results.isEmpty())
            val file = (result as VisualRecordingResult.Published).file
            VisualRecordingReader.open(file).use { reader ->
                val events = mutableListOf<VisualEvent>()
                reader.forEachEvent(events::add)
                assertFalse(events.any { it.name == "test:paused-event-must-not-exist" })
                val changedAt = events.single { it.name == "test:image-blue" }.timeMs
                val blueBoundAt = events.single { it.name == "test:blue-bound" }.timeMs
                val resumedAt = events.single { it.name == "test:red-resumed" }.timeMs
                assertEquals(events.single { it.name == "recording:stop" }.timeMs, reader.durationMs)
                val colors = HashMap<Long, Int>()
                fun colorAt(time: Long): Int? {
                    val resource = reader.sceneAt(time)?.windows.orEmpty().asSequence()
                        .flatMap { it.elements.asSequence() }
                        .mapNotNull { (it.paint as? VisualPaint.Image)?.resource }.singleOrNull()
                        ?: return null
                    return colors.getOrPut(resource) {
                        val png = reader.readPng(resource)
                        val bitmap = checkNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
                        try { bitmap.getPixel(bitmap.width / 2, bitmap.height / 2) }
                        finally { bitmap.recycle() }
                    }
                }
                var firstRed: Long? = null
                var firstBlue: Long? = null
                // A 1 ms scan reports first visible binding at recording timestamp precision.
                // This observes latency rather than imposing a device-dependent 100 ms bound.
                for (time in 0L..reader.durationMs) {
                    when (colorAt(time)) {
                        Color.RED -> if (firstRed == null) firstRed = time
                        Color.BLUE -> if (firstBlue == null) firstBlue = time
                        Color.GREEN -> fail("Paused green pixels entered the recording at $time ms")
                    }
                }
                assertNotNull("Initial red PNG must be readable", firstRed)
                assertNotNull("Changed blue PNG must be readable", firstBlue)
                assertTrue(checkNotNull(firstBlue) >= changedAt)
                assertTrue(checkNotNull(firstBlue) <= blueBoundAt)
                assertEquals(Color.BLUE, colorAt(blueBoundAt))
                assertEquals(Color.RED, colorAt(resumedAt))
                assertEquals(Color.RED, colorAt(reader.durationMs))
                val delay = checkNotNull(firstBlue) - changedAt
                Log.i("ImageReturnTest", "blueFirstBindingDelayMs=$delay firstRedMs=$firstRed")
                InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                    putLong("imageReturnFirstBlueBindingDelayMs", delay)
                    putLong("imageReturnFirstRedMs", checkNotNull(firstRed))
                })
            }
            // Only the isolated test output directory is removed, after writer termination.
            directory.listFiles()?.forEach { assertTrue(it.delete()) }
            assertTrue(directory.delete())
        }
    }

    private fun await(
        scenario: ActivityScenario<CaptureTestActivity>,
        description: String,
        ready: () -> Boolean,
    ) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        do {
            var done = false
            scenario.onActivity { done = ready() }
            if (done) return
            SystemClock.sleep(20)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Timed out waiting for $description")
    }
}
