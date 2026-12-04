package `fun`.abbas.replay.sdk

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import `fun`.abbas.replay.format.VisualElement
import `fun`.abbas.replay.format.VisualPaint
import org.junit.Assert.*
import org.junit.Test

class CaptureTraversalInstrumentedTest {
    @Test fun unclippedOffscreenParentStillCapturesVisibleChild() {
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            lateinit var host: FrameLayout
            lateinit var parent: FrameLayout
            lateinit var child: View
            scenario.onActivity { activity ->
                host = FrameLayout(activity).apply { clipChildren = false; clipToPadding = false }
                parent = FrameLayout(activity).apply { clipChildren = false; clipToPadding = false }
                child = View(activity).apply { setBackgroundColor(Color.RED) }
                parent.addView(child, FrameLayout.LayoutParams(48, 40))
                host.addView(parent, FrameLayout.LayoutParams(64, 64))
                activity.setContentView(host)
            }
            awaitLayout(scenario) { child.isLaidOut }
            scenario.onActivity { activity ->
                parent.translationX = host.width + 200f
                child.translationX = 20f - parent.translationX
                val capture = NativeSceneCapture(false)
                val binding = CaptureWindow(activity.window, 1, 1)
                try {
                    val element = capture.observe(listOf(binding), 4096, 4096).scene.windows
                        .flatMap { it.elements }.single { it.paint == VisualPaint.Fill(Color.RED) }
                    val location = IntArray(2).also(child::getLocationOnScreen)
                    assertEquals(location[0].toFloat(), element.bounds.left, 0f)
                    assertTrue("Visible child must survive offscreen parent", intersects(element))
                    assertTrue(binding.viewIds.containsKey(child))
                    assertFalse("The offscreen parent is not itself visible", binding.viewIds.containsKey(parent))
                } finally { capture.clear(); binding.clearViewIds() }
            }
        }
    }

    @Test fun nestedClipBoundsAndPaddingMatchCanvas() {
        val width = 160
        val height = 120
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            lateinit var host: FrameLayout
            lateinit var child: View
            scenario.onActivity { activity ->
                host = FrameLayout(activity)
                val nested = FrameLayout(activity).apply {
                    clipBounds = Rect(4, 5, 90, 70)
                    setPadding(12, 8, 16, 12)
                    clipToPadding = true
                }
                child = View(activity).apply { setBackgroundColor(Color.RED) }
                nested.addView(child, FrameLayout.LayoutParams(100, 80).apply {
                    leftMargin = -4; topMargin = -2
                })
                host.addView(nested, FrameLayout.LayoutParams(120, 90).apply {
                    leftMargin = 8; topMargin = 10
                })
                activity.setContentView(host, FrameLayout.LayoutParams(width, height))
            }
            awaitLayout(scenario) { child.isLaidOut }
            scenario.onActivity { activity ->
                val capture = NativeSceneCapture(false)
                val binding = CaptureWindow(activity.window, 1, 1)
                try {
                    val element = capture.observe(listOf(binding), 4096, 4096).scene.windows
                        .flatMap { it.elements }.single { it.paint == VisualPaint.Fill(Color.RED) }
                    val origin = IntArray(2).also(host::getLocationOnScreen)
                    val expected = pixels(width, height) { host.draw(this) }
                    val actual = pixels(width, height) {
                        translate(-origin[0].toFloat(), -origin[1].toFloat())
                        for (clip in element.clips) clipRect(clip.left, clip.top, clip.right, clip.bottom)
                        drawRect(element.bounds.left, element.bounds.top, element.bounds.right,
                            element.bounds.bottom, Paint().apply { color = Color.RED })
                    }
                    assertTrue("Reference must contain visible pixels", expected.any { it == Color.RED })
                    assertTrue("Reference must contain clipped pixels", expected.any { it == Color.TRANSPARENT })
                    assertArrayEquals(expected, actual)
                } finally { capture.clear(); binding.clearViewIds() }
            }
        }
    }

    @Test fun clipSnapshotsSurviveSiblingsAndLaterObservations() {
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            lateinit var first: View
            lateinit var second: View
            scenario.onActivity { activity ->
                val host = FrameLayout(activity)
                first = View(activity).apply {
                    setBackgroundColor(Color.RED); clipBounds = Rect(3, 4, 45, 46)
                }
                second = View(activity).apply {
                    setBackgroundColor(Color.BLUE); clipBounds = Rect(8, 9, 40, 42)
                }
                host.addView(first, FrameLayout.LayoutParams(60, 60))
                host.addView(second, FrameLayout.LayoutParams(60, 60).apply { leftMargin = 80 })
                activity.setContentView(host)
            }
            awaitLayout(scenario) { second.isLaidOut }
            scenario.onActivity { activity ->
                val capture = NativeSceneCapture(false)
                val binding = CaptureWindow(activity.window, 1, 1)
                try {
                    fun elements() = capture.observe(listOf(binding), 4096, 4096).scene.windows.flatMap { it.elements }
                    val original = elements()
                    val red = original.single { it.paint == VisualPaint.Fill(Color.RED) }
                    val blue = original.single { it.paint == VisualPaint.Fill(Color.BLUE) }
                    val redSnapshot = red.clips.toList()
                    val blueSnapshot = blue.clips.toList()
                    assertNotEquals(redSnapshot, blueSnapshot)
                    assertTrue(intersects(red)); assertTrue(intersects(blue))
                    first.clipBounds = Rect(12, 13, 25, 26)
                    val changed = elements().single { it.paint == VisualPaint.Fill(Color.RED) }
                    assertNotEquals(redSnapshot, changed.clips)
                    assertEquals("Queued scene must retain its own clips", redSnapshot, red.clips)
                    assertEquals("Sibling clip stack must also remain detached", blueSnapshot, blue.clips)
                } finally { capture.clear(); binding.clearViewIds() }
            }
        }
    }

    @Test fun recycledIdentityMapsKeepIdsAndReleaseRemovedViews() {
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            lateinit var host: FrameLayout
            lateinit var child: View
            scenario.onActivity { activity ->
                host = FrameLayout(activity)
                child = View(activity).apply { setBackgroundColor(Color.RED) }
                host.addView(child, FrameLayout.LayoutParams(60, 60))
                activity.setContentView(host)
            }
            awaitLayout(scenario) { child.isLaidOut }
            scenario.onActivity { activity ->
                val capture = NativeSceneCapture(false)
                val binding = CaptureWindow(activity.window, 1, 1)
                val firstMap = binding.viewIds
                val secondMap = binding.spareViewIds
                try {
                    fun observe() = capture.observe(listOf(binding), 4096, 4096)
                    observe()
                    val id = checkNotNull(binding.viewIds[child])
                    assertSame(secondMap, binding.viewIds)
                    assertTrue(binding.spareViewIds.isEmpty())
                    observe()
                    assertEquals(id, binding.viewIds[child])
                    assertSame(firstMap, binding.viewIds)
                    assertTrue(binding.spareViewIds.isEmpty())
                    host.removeView(child)
                    observe()
                    assertFalse(binding.viewIds.containsKey(child))
                    assertFalse(binding.spareViewIds.containsKey(child))
                    activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    assertTrue(observe().scene.windows.isEmpty())
                    assertTrue(binding.viewIds.isEmpty())
                    assertTrue(binding.spareViewIds.isEmpty())
                } finally {
                    activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    capture.clear(); binding.clearViewIds()
                }
            }
        }
    }

    private fun awaitLayout(scenario: ActivityScenario<CaptureTestActivity>, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5000
        while (SystemClock.uptimeMillis() < deadline) {
            var complete = false
            scenario.onActivity { complete = ready() }
            if (complete) return
            SystemClock.sleep(20)
        }
        throw AssertionError("Layout did not complete")
    }

    private fun pixels(width: Int, height: Int, draw: Canvas.() -> Unit): IntArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            Canvas(bitmap).draw()
            IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
        } finally { bitmap.recycle() }
    }

    private fun intersects(element: VisualElement): Boolean {
        var left = element.bounds.left; var top = element.bounds.top
        var right = element.bounds.right; var bottom = element.bounds.bottom
        for (clip in element.clips) {
            left = maxOf(left, clip.left); top = maxOf(top, clip.top)
            right = minOf(right, clip.right); bottom = minOf(bottom, clip.bottom)
        }
        return right > left && bottom > top
    }
}
