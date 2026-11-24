package `fun`.abbas.replay.performance

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRecordingReader
import `fun`.abbas.replay.sdk.VisualRecording
import `fun`.abbas.replay.sdk.VisualRecordingResult
import `fun`.abbas.replay.sdk.VisualReplay
import `fun`.abbas.replay.sdk.VisualReplayConfig
import `fun`.abbas.replay.sdk.VisualStartResult
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 28)
class VisualImagePixelsInstrumentedTest {
    @Test
    fun deferredAndImmediateRasterizationMatchSoftwareCanvas() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "vsc3-image-pixels").toFile()
        val request = Intent(context, VisualBenchmarkActivity::class.java)
            .putExtra("scene", "list")
            .putExtra("skipLegacyRecorder", true)
        try {
            ActivityScenario.launch<VisualBenchmarkActivity>(request).use { scenario ->
                val laidOut = CountDownLatch(1)
                val views = ArrayList<ImageView>()
                scenario.onActivity { activity ->
                    val source = activity.assets.open("visual-benchmark/coffee.png").use(BitmapFactory::decodeStream)
                    checkNotNull(source)
                    check(!source.isMutable && source.allocationByteCount <= 2 * 1024 * 1024)
                    val mutable = checkNotNull(source.copy(Bitmap.Config.ARGB_8888, true))
                    activity.host.removeAllViews()
                    for ((index, bitmap) in listOf(source, mutable).withIndex()) {
                        val view = ImageView(activity).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            setPadding(13, 25, 41, 19)
                            cropToPadding = true
                            imageTintList = ColorStateList.valueOf(Color.CYAN)
                            imageAlpha = 173
                            setImageBitmap(bitmap)
                        }
                        views += view
                        activity.host.addView(view, FrameLayout.LayoutParams(400, 300).apply { topMargin = index * 300 })
                    }
                    views.last().addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> laidOut.countDown() }
                }
                assertTrue(laidOut.await(5, TimeUnit.SECONDS))
                val published = CountDownLatch(1)
                var result: VisualRecordingResult? = null
                val expected = ArrayList<Bitmap>()
                var recording: VisualRecording? = null
                scenario.onActivity { activity ->
                    expected += views.map(::softwareReference)
                    val started = VisualReplay.start(activity, VisualReplayConfig(outputDirectory = directory)) {
                        result = it
                        published.countDown()
                    } as VisualStartResult.Started
                    recording = started.recording.also { it.attach(activity.window) }
                }
                SystemClock.sleep(1_000)
                scenario.onActivity { checkNotNull(recording).stop() }
                assertTrue(published.await(10, TimeUnit.SECONDS))
                val file = (result as VisualRecordingResult.Published).file
                VisualRecordingReader.openForRecovery(file).use { reader ->
                    val scene = checkNotNull(reader.sceneAt(reader.durationMs))
                    val images = scene.windows.flatMap { it.elements }.sortedBy { it.bounds.top }
                        .mapNotNull { it.paint as? VisualPaint.Image }
                    assertEquals(expected.size, images.size)
                    for ((index, paint) in images.withIndex()) {
                        val png = reader.readPng(checkNotNull(paint.resource))
                        val actual = checkNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
                        assertTrue("Captured image ${index + 1} differs from the software canvas", expected[index].sameAs(actual))
                    }
                }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun softwareReference(view: ImageView): Bitmap {
        val bitmap = Bitmap.createBitmap(256, 192, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            scale(.64f, .64f)
            clipRect(view.paddingLeft, view.paddingTop, view.width - view.paddingRight, view.height - view.paddingBottom)
            translate(view.paddingLeft.toFloat(), view.paddingTop.toFloat())
            concat(view.imageMatrix)
            view.drawable.draw(this)
        }
        return bitmap
    }
}
