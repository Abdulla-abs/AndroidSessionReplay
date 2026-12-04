package `fun`.abbas.replay.sdk

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** Reproducible SDK workload, not a replacement for the TV business-scene benchmark. */
class CapturePerformanceInstrumentedTest {
    @Test fun activeAndIdleCaptureProbe() {
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            lateinit var host: FrameLayout
            lateinit var recording: VisualRecording
            val results = ArrayBlockingQueue<VisualRecordingResult>(1)
            scenario.onActivity { activity ->
                host = FrameLayout(activity)
                repeat(80) { index ->
                    host.addView(TextView(activity).apply {
                        text = "Replay performance row $index stable text"
                        textSize = 14f
                    }, FrameLayout.LayoutParams(600, 24).apply {
                        leftMargin = index % 2 * 620; topMargin = index / 2 * 24
                    })
                }
                repeat(20) { index ->
                    val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.rgb(index * 10, 80, 120))
                    host.addView(ImageView(activity).apply { setImageBitmap(bitmap) },
                        FrameLayout.LayoutParams(64, 64).apply { leftMargin = index * 64; topMargin = 980 })
                }
                activity.setContentView(host)
                recording = (VisualReplay.start(activity, VisualReplayConfig(collectDiagnostics = true), results::offer)
                    as VisualStartResult.Started).recording
                recording.attach(activity.window)
            }
            try {
                SystemClock.sleep(1_500)
                for (phase in listOf("active", "idle")) {
                    var cpu = 0L
                    var allocated = 0L
                    var gc = 0L
                    scenario.onActivity {
                        cpu = Debug.threadCpuTimeNanos()
                        allocated = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()
                        gc = Debug.getRuntimeStat("art.gc.gc-count").toLong()
                    }
                    val start = SystemClock.uptimeMillis()
                    repeat(60) { tick ->
                        if (phase == "active") scenario.onActivity {
                            host.translationX = if (tick % 2 == 0) 0f else 2f
                            host.getChildAt(tick % 80).isSelected = tick % 2 == 0
                            host.invalidate()
                        }
                        SystemClock.sleep(100)
                    }
                    scenario.onActivity {
                        val elapsed = SystemClock.uptimeMillis() - start
                        val cpuMs = (Debug.threadCpuTimeNanos() - cpu) / 1_000_000.0
                        val bytes = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong() - allocated
                        val collections = Debug.getRuntimeStat("art.gc.gc-count").toLong() - gc
                        val message = "PROBE phase=$phase elapsedMs=$elapsed mainCpuMs=$cpuMs allocatedBytes=$bytes gc=$collections stats=${recording.diagnostics()}\n"
                        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString("stream", message) })
                    }
                }
            } finally { scenario.onActivity { recording.stop() } }
            val result = results.poll(10, TimeUnit.SECONDS)
            assertTrue("$result", result is VisualRecordingResult.Published)
        }
    }
}
