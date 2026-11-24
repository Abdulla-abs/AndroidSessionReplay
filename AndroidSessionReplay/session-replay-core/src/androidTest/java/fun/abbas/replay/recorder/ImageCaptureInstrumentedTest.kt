package `fun`.abbas.replay.recorder

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.util.Base64
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.recorder.api.ReplayImageMode
import `fun`.abbas.replay.recorder.api.ReplayEncoding
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayPrivacy
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.SceneSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.UpdateNode
import `fun`.abbas.replay.recorder.writer.model.WindowDiffFrame
import `fun`.abbas.replay.recorder.writer.protobuf.ProtoFramedDocumentCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import kotlinx.serialization.json.jsonObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ImageCaptureInstrumentedTest {
    @Test
    fun jsonCapturesBitmapThenInPlaceChangeAndClear() = verify(ReplayEncoding.JSON_V1)

    @Test
    fun protobufCapturesBitmapThenInPlaceChangeAndClear() = verify(ReplayEncoding.PROTOBUF_V1)

    @Test
    fun jsonObservesWithoutPixels() = verify(ReplayEncoding.JSON_V1, ReplayImageMode.OBSERVE_ONLY)

    @Test
    fun protobufObservesWithoutPixels() = verify(ReplayEncoding.PROTOBUF_V1, ReplayImageMode.OBSERVE_ONLY)

    @Test
    fun offOverridesLegacyCaptureSwitch() = verify(ReplayEncoding.JSON_V1, ReplayImageMode.OFF)

    @Test
    fun explicitCaptureSamplesPixels() = verify(ReplayEncoding.JSON_V1, ReplayImageMode.CAPTURE)

    private fun verify(encoding: ReplayEncoding, mode: ReplayImageMode? = null) {
        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
            lateinit var recorder: DefaultReplayRecorder
            lateinit var output: ReplayOutput
            lateinit var image: ImageView
            lateinit var parent: FrameLayout
            val changing = ColorDrawable(Color.BLUE)
            val first = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.RED)
            }
            val start = ArrayBlockingQueue<Result<Unit>>(1)
            val stop = ArrayBlockingQueue<Result<*>>(1)
            scenario.onActivity { activity ->
                image = ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageBitmap(first)
                }
                parent = FrameLayout(activity).apply {
                    addView(image, FrameLayout.LayoutParams(80, 80))
                }
                activity.setContentView(parent)
                recorder = DefaultReplayRecorder(
                    activity,
                    config = ReplayRecorderConfig(
                        encoding = encoding,
                        imageCaptureEnabled = true,
                        imageMode = mode,
                        fullSnapshotIntervalMs = 30_000,
                        minFreeDiskBytes = 1,
                    ),
                )
                val name = if (encoding == ReplayEncoding.JSON_V1) "image.replay" else "image.replay.pb"
                output = ReplayOutput(File(activity.cacheDir, "image-capture").apply { mkdirs() }, name)
                output.finalFile.delete()
                recorder.start(output) { start.add(it) }
            }
            try {
                checkNotNull(start.poll(15, TimeUnit.SECONDS)).getOrThrow()
                waitForIdlePoll()
                scenario.onActivity { image.setImageDrawable(changing) }
                waitForIdlePoll()
                scenario.onActivity { changing.color = Color.GREEN }
                waitForIdlePoll()
                scenario.onActivity { image.setImageDrawable(null) }
                waitForIdlePoll()
                scenario.onActivity { image.setImageBitmap(first) }
                waitForIdlePoll()
                scenario.onActivity {
                    ReplayPrivacy.set(parent, ReplayPrivacyMode.Mask)
                    image.setImageDrawable(ColorDrawable(Color.MAGENTA))
                }
                waitForIdlePoll()
                scenario.onActivity {
                    image.setImageDrawable(null)
                    ReplayPrivacy.clear(parent)
                }
                waitForIdlePoll()
                scenario.onActivity { recorder.stop { stop.add(it) } }
                checkNotNull(stop.poll(15, TimeUnit.SECONDS)).getOrThrow()

                val document = when (encoding) {
                    ReplayEncoding.VISUAL_V2 -> error("Visual streams are covered by VisualLiveInstrumentedTest")
                    ReplayEncoding.JSON_V1 -> ReplayJson.format.decodeFromString(
                        ReplayDocument.serializer(), output.finalFile.readText(),
                    )
                    ReplayEncoding.PROTOBUF_V1 -> output.finalFile.inputStream().use {
                        ProtoFramedDocumentCodec.decode(it)
                    }
                }
                val imageEvents = document.events.filter { it.type == "imageAppearanceChanged" }
                if (mode == ReplayImageMode.OFF || mode == ReplayImageMode.OBSERVE_ONLY) {
                    assertTrue(document.resources.isEmpty())
                    assertTrue(document.frames.filterIsInstance<SceneSnapshotFrame>().all { frame ->
                        frame.windows.all { window -> window.nodes.all { it.resourceId == null } }
                    })
                    if (mode == ReplayImageMode.OFF) {
                        assertTrue(imageEvents.isEmpty())
                    } else {
                        val changes = imageEvents.map { it.payload?.jsonObject?.get("change").toString().trim('"') }
                        assertTrue("appeared" in changes)
                        assertEquals(2, changes.count { it == "changed" })
                        assertTrue("cleared" in changes)
                        assertTrue("unavailable" in changes)
                    }
                    return
                }
                assertTrue(imageEvents.isNotEmpty())
                val colorsById = document.resources.associate { resource ->
                    val bytes = Base64.decode(resource.data, Base64.DEFAULT)
                    val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                    try {
                        val center = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
                        if (center == Color.RED) assertEquals(Color.TRANSPARENT, bitmap.getPixel(0, 0))
                        resource.id to center
                    } finally {
                        bitmap.recycle()
                    }
                }
                assertEquals(3, document.resources.size)
                assertEquals(setOf(Color.RED, Color.BLUE, Color.GREEN), colorsById.values.toSet())
                assertTrue(document.frames.zipWithNext().all { (a, b) -> a.timestampMs <= b.timestampMs })
                val imageResources = mutableMapOf<Pair<String, Long>, String?>()
                var sawReplacement = false
                var sawClear = false
                val colors = document.frames.flatMap { frame ->
                    when (frame) {
                        is SceneSnapshotFrame -> {
                            imageResources.clear()
                            for (window in frame.windows) {
                                for (node in window.nodes.filter { it.type == "image" }) {
                                    imageResources[window.id to node.id] = node.resourceId
                                }
                            }
                        }
                        is WindowDiffFrame -> {
                            for (op in frame.operations.filterIsInstance<UpdateNode>()) {
                                val key = frame.windowId to op.nodeId
                                assertTrue(key in imageResources)
                                val resourceId = op.changes.resourceId
                                if (op.changes.clearResourceId) {
                                    sawClear = true
                                    imageResources[key] = null
                                } else if (resourceId != null) {
                                    sawReplacement = sawReplacement ||
                                        (imageResources[key] != null && imageResources[key] != resourceId)
                                    imageResources[key] = resourceId
                                }
                            }
                        }
                        else -> Unit
                    }
                    imageResources.values.map { id -> id?.let(colorsById::getValue) }
                }
                assertTrue("expected a resource replacement delta", sawReplacement)
                assertTrue("expected a resource clear delta", sawClear)
                assertEquals(listOf(Color.RED, Color.BLUE, Color.GREEN), colors.filterNotNull().distinct())
                val lastGreen = colors.lastIndexOf(Color.GREEN)
                assertTrue(lastGreen >= 0 && colors.drop(lastGreen + 1).takeWhile { it != Color.RED }.contains(null))
                assertEquals(Color.RED, colors.lastOrNull { it != null })
                assertTrue(colors.isNotEmpty() && colors.last() == null)
            } finally {
                scenario.onActivity { recorder.release() }
                output.finalFile.delete()
            }
        }
    }

    private fun waitForIdlePoll() {
        Thread.sleep(1_400L)
    }
}
