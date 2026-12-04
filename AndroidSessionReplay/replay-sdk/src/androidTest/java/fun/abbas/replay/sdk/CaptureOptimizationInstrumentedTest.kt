package `fun`.abbas.replay.sdk

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.recorder.api.ReplayPrivacy
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

class CaptureOptimizationInstrumentedTest {
    @Test fun reusedBoringLayoutAlignmentInvalidatesTextCache() {
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            lateinit var text: TextView
            scenario.onActivity { activity ->
                text = TextView(activity).apply { this.text = "Alignment" }
                activity.setContentView(FrameLayout(activity).apply {
                    addView(text, FrameLayout.LayoutParams(400, 100))
                })
            }
            SystemClock.sleep(300)
            scenario.onActivity { activity ->
                val capture = NativeSceneCapture(false)
                val fresh = NativeSceneCapture(false)
                val binding = CaptureWindow(activity.window, 1, 1)
                fun paints(c: NativeSceneCapture) = c.observe(listOf(binding), 4096, 4096)
                    .scene.windows.flatMap { it.elements }.mapNotNull { it.paint as? VisualPaint.Text }
                try {
                    paints(capture)
                    val layout = text.layout as android.text.BoringLayout
                    val metrics = checkNotNull(android.text.BoringLayout.isBoring(layout.text, text.paint))
                    layout.replaceOrMake(layout.text, text.paint, layout.width,
                        android.text.Layout.Alignment.ALIGN_OPPOSITE, 1f, 0f, metrics, text.includeFontPadding)
                    assertSame(layout, text.layout)
                    assertEquals("Cached capture must match fresh capture after layout reuse",
                        paints(fresh), paints(capture))
                    metrics.width += 20
                    layout.replaceOrMake(layout.text, text.paint, layout.width,
                        android.text.Layout.Alignment.ALIGN_OPPOSITE, 1f, 0f, metrics, text.includeFontPadding)
                    fresh.clear()
                    assertEquals("Same alignment with changed line metrics must also invalidate",
                        paints(fresh), paints(capture))
                } finally { capture.clear(); fresh.clear() }
            }
        }
    }

    @Test fun textCacheTracksContentStylePrivacyAndClear() {
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            lateinit var text: TextView
            scenario.onActivity { activity ->
                text = TextView(activity).apply { this.text = "Original"; setTextColor(Color.RED) }
                activity.setContentView(text)
            }
            SystemClock.sleep(300)
            scenario.onActivity { activity ->
                val stats = CapturePerformance()
                val capture = NativeSceneCapture(false, performance = stats)
                val binding = CaptureWindow(activity.window, 1, 1)
                fun observe() = capture.observe(listOf(binding), 4096, 4096).scene
                try {
                    val first = observe()
                    assertEquals(first, observe())
                    assertTrue(stats.textCacheHits > 0)
                    assertTrue(capture.cachedTextCount > 0)
                    text.setTextColor(Color.BLUE)
                    val changed = observe().windows.flatMap { it.elements }.mapNotNull { it.paint as? VisualPaint.Text }
                    assertTrue(changed.any { it.argb == Color.BLUE })
                    val cachedBeforeMask = capture.cachedTextCount
                    ReplayPrivacy.set(text, ReplayPrivacyMode.Mask)
                    assertFalse(observe().windows.flatMap { it.elements }.any { (it.paint as? VisualPaint.Text)?.text == "Original" })
                    assertEquals(cachedBeforeMask - 1, capture.cachedTextCount)
                    ReplayPrivacy.clear(text)
                    observe()
                    assertTrue(capture.cachedTextCount > 0)
                } finally { ReplayPrivacy.clear(text); capture.clear() }
                assertEquals(0, capture.cachedTextCount)
                assertEquals(0, capture.imageCandidateCount)
            }
        }
    }

    @Test fun slowSceneDefersWorkWithoutStarvingImages() {
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            lateinit var recording: VisualRecording
            lateinit var host: FrameLayout
            val results = ArrayBlockingQueue<VisualRecordingResult>(1)
            scenario.onActivity { activity ->
                host = FrameLayout(activity).apply {
                    addView(ImageView(activity).apply { setImageDrawable(ColorDrawable(Color.RED)) },
                        FrameLayout.LayoutParams(100, 100))
                }
                activity.setContentView(host)
                val slow = VisualViewAdapter { view, _ ->
                    if (view === host) SystemClock.sleep(15)
                    null
                }
                recording = (VisualReplay.start(activity, VisualReplayConfig(
                    captureBudgetMs = 1, collectDiagnostics = true, adapters = listOf(slow),
                ), results::offer) as VisualStartResult.Started).recording
                recording.attach(activity.window)
            }
            try {
                SystemClock.sleep(1_800)
                scenario.onActivity {
                    val stats = checkNotNull(recording.diagnostics())
                    val perf = checkNotNull(stats.performance)
                    assertTrue(perf.budgetOverruns > 0)
                    assertTrue(perf.maxSceneNanos >= 15_000_000)
                    assertTrue("Image jobs must not starve: $stats", perf.imageJobs > 0)
                    assertTrue(stats.samples < 18)
                }
            } finally { scenario.onActivity { recording.stop() } }
            assertTrue(results.poll(10, TimeUnit.SECONDS) is VisualRecordingResult.Published)
        }
    }
}
