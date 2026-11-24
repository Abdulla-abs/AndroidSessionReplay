package `fun`.abbas.replay.recorder

import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.recorder.api.*
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.model.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class SceneCadenceInstrumentedTest {
    @Test fun staticWindowRetainsPeriodicCheckpoints() {
        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
            lateinit var recorder: DefaultReplayRecorder
            lateinit var output: ReplayOutput
            val started = ArrayBlockingQueue<Result<Unit>>(1)
            val stopped = ArrayBlockingQueue<Result<*>>(1)
            scenario.onActivity { activity ->
                activity.setContentView(TextView(activity).apply { text = "static-checkpoint" })
                recorder = DefaultReplayRecorder(activity, config = ReplayRecorderConfig(
                    encoding = ReplayEncoding.JSON_V1, imageMode = ReplayImageMode.CAPTURE,
                    sampleIntervalMs = 100, fullSnapshotIntervalMs = 1000, minFreeDiskBytes = 1,
                ))
                output = ReplayOutput(activity.cacheDir, "static-checkpoint.replay")
                recorder.start(output) { started.add(it) }
            }
            checkNotNull(started.poll(15, TimeUnit.SECONDS)).getOrThrow()
            Thread.sleep(3200)
            scenario.onActivity { recorder.stop { stopped.add(it) } }
            checkNotNull(stopped.poll(15, TimeUnit.SECONDS)).getOrThrow()
            val document = ReplayJson.format.decodeFromString(ReplayDocument.serializer(), output.finalFile.readText())
            val frames = document.frames.filterIsInstance<SceneSnapshotFrame>()
            assertTrue("Static periodic captures must survive decoupling", frames.count { it.timestampMs in 800L..3000L } >= 2)
        }
    }
    @Test fun pureTranslationIsCapturedWithoutImagePollOrPeriodicSnapshot() {
        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
            lateinit var recorder: DefaultReplayRecorder
            lateinit var label: TextView
            lateinit var output: ReplayOutput
            val started = ArrayBlockingQueue<Result<Unit>>(1)
            val stopped = ArrayBlockingQueue<Result<*>>(1)
            scenario.onActivity { activity ->
                label = TextView(activity).apply { text = "translation-only" }
                activity.setContentView(FrameLayout(activity).apply { addView(label, FrameLayout.LayoutParams(300,100)) })
                recorder = DefaultReplayRecorder(activity, config = ReplayRecorderConfig(
                    encoding = ReplayEncoding.JSON_V1, imageMode = ReplayImageMode.OFF,
                    sampleIntervalMs = 100, fullSnapshotIntervalMs = 30_000, minFreeDiskBytes = 1,
                ))
                output = ReplayOutput(activity.cacheDir, "translation-cadence.replay")
                recorder.start(output) { started.add(it) }
            }
            checkNotNull(started.poll(15, TimeUnit.SECONDS)).getOrThrow()
            try {
                for (x in listOf(0f,40f,80f,120f,160f)) {
                    scenario.onActivity { label.translationX = x }
                    Thread.sleep(250)
                }
            } finally {
                scenario.onActivity { recorder.stop { stopped.add(it) } }
                checkNotNull(stopped.poll(15, TimeUnit.SECONDS)).getOrThrow()
            }
            val document = ReplayJson.format.decodeFromString(ReplayDocument.serializer(), output.finalFile.readText())
            val positions = document.frames.filterIsInstance<SceneSnapshotFrame>().flatMap { it.windows }
                .flatMap { it.nodes }.filter { it.text == "translation-only" }.map { it.left }.distinct()
            assertTrue("Pure translation must not rely on image polling: $positions", positions.size >= 5)
            assertTrue(document.resources.isEmpty())
        }
    }
}
