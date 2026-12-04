package `fun`.abbas.replay.sdk

import android.animation.ObjectAnimator
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.PopupWindow
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualEndReason
import `fun`.abbas.replay.format.VisualFormatRevision
import `fun`.abbas.replay.format.VisualRecordingReader
import `fun`.abbas.replay.format.VisualRecordingWriter
import `fun`.abbas.replay.format.VisualScene
import `fun`.abbas.replay.recorder.api.ReplayPrivacy
import `fun`.abbas.replay.recorder.api.ReplayPrivacyMode
import java.nio.file.Files
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeCaptureInstrumentedTest {
    @Test
    fun stableImagesSkipWorkButRedrawAndMutationRefreshThem() {
        withImage { _, host, capture, binding ->
            fun observe() = capture.observe(listOf(binding), 4096, 4096)
            fun acceptAt(time: Long): Long {
                val job = checkNotNull(capture.nextImage(time))
                try { assertTrue(capture.accept(job.id, job.revision)) }
                finally { job.pixels.discard() }
                return job.revision
            }
            observe()
            val original = acceptAt(0)
            observe()
            assertNull(capture.nextImage(1_000))
            assertNull(capture.nextImage(9_999))
            assertNull(capture.nextImage(10_000))
            capture.invalidateImages()
            assertNull(capture.nextImage(10_100))
            assertNull(capture.nextImage(11_000))
            val image = host.getChildAt(0) as ImageView
            (image.drawable as android.graphics.drawable.ColorDrawable).color = Color.BLUE
            observe()
            assertNotEquals(original, acceptAt(11_001))
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.RED)
            image.setImageBitmap(bitmap)
            observe()
            val before = acceptAt(11_002)
            bitmap.eraseColor(Color.GREEN)
            observe()
            assertNotEquals(before, acceptAt(11_003))
            // An opaque shader cannot use the plain bitmap fast path.
            (image.drawable as android.graphics.drawable.BitmapDrawable).paint.shader =
                android.graphics.LinearGradient(0f, 0f, 8f, 8f, Color.RED, Color.BLUE,
                    android.graphics.Shader.TileMode.CLAMP)
            observe()
            acceptAt(11_004)
            capture.invalidateImages()
            val pending = checkNotNull(capture.nextImage(12_004))
            try {
                capture.invalidateImages()
                assertTrue(capture.accept(pending.id, pending.revision))
            } finally { pending.pixels.discard() }
            // A redraw while the worker was busy must not be lost on acceptance.
            acceptAt(13_004)
        }
    }

    @Test
    fun idleSamplingBacksOffAndRedrawResumesWithoutWaitingForFallback() {
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            val results = ArrayBlockingQueue<VisualRecordingResult>(1)
            lateinit var recording: VisualRecording
            lateinit var view: View
            scenario.onActivity { activity ->
                view = View(activity).apply { setBackgroundColor(Color.RED) }
                activity.setContentView(view)
                recording = (VisualReplay.start(activity, VisualReplayConfig(
                    captureImages = false, collectDiagnostics = true,
                ), results::offer) as VisualStartResult.Started).recording
                recording.attach(activity.window)
            }
            try {
                SystemClock.sleep(1_500)
                var before = 0L
                scenario.onActivity { before = checkNotNull(recording.diagnostics()).samples }
                SystemClock.sleep(2_100)
                scenario.onActivity {
                    val count = checkNotNull(recording.diagnostics()).samples - before
                    assertTrue("Idle samples: $count", count in 2L..3L)
                    view.setBackgroundColor(Color.BLUE)
                    before = checkNotNull(recording.diagnostics()).samples
                }
                SystemClock.sleep(300)
                scenario.onActivity {
                    assertTrue(checkNotNull(recording.diagnostics()).samples > before)
                }
            } finally {
                scenario.onActivity { recording.stop() }
            }
            val result = results.poll(10, TimeUnit.SECONDS)
            assertTrue(result is VisualRecordingResult.Published)
            VisualRecordingReader.open((result as VisualRecordingResult.Published).file).use { reader ->
                assertTrue(checkNotNull(reader.sceneAt(reader.durationMs)).windows.flatMap { it.elements }
                    .any { it.paint == VisualPaint.Fill(Color.BLUE) })
            }
        }
    }

    @Test
    fun pauseRetainsTimeRejectsEventsAndStopWhilePausedPublishes() {
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            val directory = Files.createTempDirectory("vsc3-pause").toFile()
            val results = ArrayBlockingQueue<VisualRecordingResult>(1)
            lateinit var recording: VisualRecording
            lateinit var view: View
            scenario.onActivity { activity ->
                view = View(activity).apply { setBackgroundColor(Color.RED) }
                activity.setContentView(view)
                recording = (VisualReplay.start(activity, VisualReplayConfig(
                    outputDirectory = directory, captureImages = false, collectDiagnostics = true,
                ), results::offer) as VisualStartResult.Started).recording
                recording.attach(activity.window)
            }
            await(scenario) { checkNotNull(recording.diagnostics()).samples >= 2 }
            var pausedSamples = 0L
            scenario.onActivity {
                recording.pause()
                recording.pause()
                pausedSamples = checkNotNull(recording.diagnostics()).samples
                view.setBackgroundColor(Color.BLUE)
                recording.recordEvent("must-not-exist")
            }
            SystemClock.sleep(350)
            scenario.onActivity {
                assertEquals(pausedSamples, checkNotNull(recording.diagnostics()).samples)
                view.setBackgroundColor(Color.GREEN)
                recording.resume()
                recording.resume()
            }
            await(scenario) { checkNotNull(recording.diagnostics()).samples > pausedSamples }
            scenario.onActivity {
                recording.recordEvent("touch:down", """{"x":12.5,"y":24.0}""")
                recording.recordEvent("resampled")
                recording.pause()
                recording.stop()
                recording.stop()
                assertTrue(recording.isStopped)
                // A stopped session must never be scheduled again.
                try { recording.resume(); throw AssertionError("Resumed stopped recording") }
                catch (_: IllegalStateException) { }
            }
            val result = results.poll(10, TimeUnit.SECONDS)
            assertTrue(result is VisualRecordingResult.Published)
            assertTrue(results.isEmpty())
            VisualRecordingReader.open((result as VisualRecordingResult.Published).file).use { reader ->
                val events = mutableListOf<`fun`.abbas.replay.format.VisualEvent>()
                reader.forEachEvent(events::add)
                assertFalse(events.any { it.name == "must-not-exist" })
                assertEquals(2, events.count { it.name == "recording:pause" })
                assertEquals(1, events.count { it.name == "recording:resume" })
                assertEquals(1, events.count { it.name == "recording:stop" })
                assertEquals(events.single { it.name == "recording:stop" }.timeMs, reader.durationMs)
                assertEquals("""{"x":12.5,"y":24.0}""", events.single { it.name == "touch:down" }.payloadJson)
                val pause = events.first { it.name == "recording:pause" }
                val resume = events.single { it.name == "recording:resume" }
                assertTrue(resume.timeMs - pause.timeMs >= 350)
                val time = events.single { it.name == "resampled" }.timeMs
                assertTrue(checkNotNull(reader.sceneAt(time)).windows.flatMap { it.elements }
                    .any { it.paint == VisualPaint.Fill(Color.GREEN) })
                for (at in 0..reader.durationMs step 20) {
                    assertFalse(reader.sceneAt(at)?.windows.orEmpty().flatMap { it.elements }
                        .any { it.paint == VisualPaint.Fill(Color.BLUE) })
                }
            }
        }
    }

    @Test
    fun paddingClipMatchesCanvasForModernAndKitKatCapturePaths() {
        val width = 112
        val height = 96
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            lateinit var parent: FrameLayout
            scenario.onActivity { activity ->
                parent = FrameLayout(activity).apply {
                    setPadding(24, 16, 24, 16)
                    addView(View(activity).apply { setBackgroundColor(Color.RED) },
                        FrameLayout.LayoutParams(88, 40).apply {
                            leftMargin = -16
                            topMargin = -8
                        })
                }
                activity.setContentView(parent, FrameLayout.LayoutParams(width, height))
            }
            await(scenario) { parent.getChildAt(0).isLaidOut }
            scenario.onActivity { activity ->
                val origin = IntArray(2).also(parent::getLocationOnScreen)
                val binding = CaptureWindow(activity.window, 1, 1)
                val deviceSdk = android.os.Build.VERSION.SDK_INT
                // On modern Android, the adb test invocation must allow access to the old framework field.
                val exerciseKitKat = InstrumentationRegistry.getArguments().getString("exerciseKitKatPadding") == "true"
                val sdkLevels = if (exerciseKitKat) listOf(deviceSdk, 19, 20).distinct() else listOf(deviceSdk)
                for (sdkInt in sdkLevels) {
                    val capture = NativeSceneCapture(captureImages = false, sdkInt = sdkInt)
                    // Toggle the same container without relayout to verify the flag is read live.
                    for (clip in listOf(true, false, true)) {
                        parent.setClipToPadding(clip)
                        val scene = capture.observe(listOf(binding), 4096, 4096).scene
                        val reference = readPixels(width, height) { parent.draw(this) }
                        assertEquals(if (clip) Color.TRANSPARENT else Color.RED, reference[12 * width + 12])
                        assertEquals(Color.RED, reference[24 * width + 32])
                        val element = scene.windows.single().elements.single { it.paint == VisualPaint.Fill(Color.RED) }
                        val actual = readPixels(width, height) {
                            translate(-origin[0].toFloat(), -origin[1].toFloat())
                            for (rect in element.clips) clipRect(rect.left, rect.top, rect.right, rect.bottom)
                            val bounds = element.bounds
                            drawRect(bounds.left, bounds.top, bounds.right, bounds.bottom,
                                Paint().apply { color = Color.RED })
                        }
                        assertArrayEquals("capture API $sdkInt, clipToPadding=$clip", reference, actual)
                    }
                }
            }
        }
    }

    @Test
    fun popupShowDismissAndReshowPreserveIdentityAndReplayStacking() {
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            val fileDirectory = Files.createTempDirectory("vsc3-popup").toFile()
            val result = ArrayBlockingQueue<VisualRecordingResult>(1)
            lateinit var host: View
            lateinit var recording: VisualRecording
            lateinit var red: PopupWindow
            lateinit var blue: PopupWindow
            lateinit var firstRedBinding: VisualRecording.WindowBinding
            var cleanup: (() -> Unit)? = null
            var dismissCalls = 0
            try {
                scenario.onActivity { activity ->
                    host = View(activity).apply { setBackgroundColor(Color.GREEN) }
                    activity.setContentView(host)
                    fun popup(color: Int) = PopupWindow(View(activity).apply {
                        setBackgroundColor(color)
                    }, 120, 100, false).apply {
                        animationStyle = 0
                        enterTransition = null
                        exitTransition = null
                    }
                    red = popup(Color.RED)
                    blue = popup(Color.BLUE)
                    recording = (VisualReplay.start(activity, VisualReplayConfig(outputDirectory = fileDirectory,
                        captureImages = false, collectDiagnostics = true)) { result.add(it) }
                        as VisualStartResult.Started).recording
                    recording.attach(activity.window)
                    cleanup = {
                        red.dismiss()
                        blue.dismiss()
                        recording.stop()
                    }
                }
                await(scenario) { host.isLaidOut }
                fun phase(name: String, action: (CaptureTestActivity) -> Unit) {
                    var samples = 0L
                    scenario.onActivity {
                        samples = checkNotNull(recording.diagnostics()).samples
                        action(it)
                    }
                    // Two samples also allow the new popup root to finish its first layout.
                    await(scenario) { checkNotNull(recording.diagnostics()).samples >= samples + 2 }
                    scenario.onActivity { recording.recordEvent(name) }
                }
                fun show(popup: PopupWindow, activity: CaptureTestActivity): VisualRecording.WindowBinding {
                    popup.showAtLocation(host, Gravity.TOP or Gravity.LEFT, 50, 120)
                    val binding = recording.attachPopup(popup, activity.window)
                    popup.setOnDismissListener {
                        dismissCalls++
                        binding.detach()
                    }
                    return binding
                }
                phase("shown") {
                    firstRedBinding = show(red, it)
                    show(blue, it)
                }
                phase("dismissed") { red.dismiss() }
                phase("reshown") {
                    show(red, it)
                    firstRedBinding.detach()
                    firstRedBinding.bringToFront()
                }
                phase("secure") { it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) }
                phase("unsecured") { it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
                scenario.onActivity {
                    assertEquals(1, dismissCalls)
                    recording.stop()
                }
                val outcome = result.poll(10, TimeUnit.SECONDS)
                assertTrue("Recording result: $outcome", outcome is VisualRecordingResult.Published)
                VisualRecordingReader.openForRecovery((outcome as VisualRecordingResult.Published).file).use { reader ->
                    val times = mutableMapOf<String, Long>()
                    reader.forEachEvent { times[it.name] = it.timeMs }
                    fun scene(name: String) = checkNotNull(reader.sceneAt(times.getValue(name)))
                    val (activity, firstRed, firstBlue) = scene("shown").windows
                    assertEquals(3, scene("shown").windows.size)
                    assertEquals(listOf(activity, firstBlue), scene("dismissed").windows)
                    val reshown = scene("reshown").windows
                    assertEquals(3, reshown.size)
                    assertEquals(listOf(activity, firstBlue), reshown.take(2))
                    assertEquals(firstRed.id, reshown.last().id)
                    assertEquals(firstRed.generation + 1, reshown.last().generation)
                    assertTrue(scene("secure").windows.isEmpty())
                    val unsecure = scene("unsecured").windows
                    assertEquals(reshown.map { it.id to it.generation }, unsecure.map { it.id to it.generation })

                    val x = firstBlue.bounds.left + 20
                    val y = firstBlue.bounds.top + 20
                    for ((name, expected) in listOf("reshown" to Color.RED, "dismissed" to Color.BLUE,
                        "shown" to Color.BLUE, "secure" to Color.TRANSPARENT, "unsecured" to Color.RED)) {
                        val pixels = readPixels(1, 1) {
                            translate(-x, -y)
                            val paint = Paint()
                            for (window in scene(name).windows) for (element in window.elements) {
                                val fill = element.paint as? VisualPaint.Fill ?: continue
                                val saved = save()
                                for (clip in element.clips) clipRect(clip.left, clip.top, clip.right, clip.bottom)
                                paint.color = fill.argb
                                val b = element.bounds
                                drawRect(b.left, b.top, b.right, b.bottom, paint)
                                restoreToCount(saved)
                            }
                        }
                        assertEquals("Replay overlap at $name", expected, pixels.single())
                    }
                }
            } finally {
                scenario.onActivity {
                    it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    cleanup?.invoke()
                }
                fileDirectory.deleteRecursively()
            }
        }
    }

    @Test
    fun animatedTranslationClipsAndAlphaMatchNativeDrawingAtTheSameSample() {
        val width = 144
        val height = 112
        val duration = 400L
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            lateinit var host: FrameLayout
            lateinit var ancestor: FrameLayout
            lateinit var child: View
            scenario.onActivity { activity ->
                host = FrameLayout(activity).apply { clipChildren = true }
                ancestor = FrameLayout(activity).apply {
                    setPadding(12, 8, 16, 12)
                    clipBounds = Rect(4, 4, 76, 66)
                }
                child = View(activity).apply { setBackgroundColor(Color.RED) }
                ancestor.addView(child, FrameLayout.LayoutParams(42, 40).apply {
                    leftMargin = -22
                    topMargin = 4
                })
                host.addView(ancestor, FrameLayout.LayoutParams(104, 84).apply {
                    leftMargin = 8
                    topMargin = 8
                })
                activity.setContentView(host, FrameLayout.LayoutParams(width, height))
            }
            await(scenario) { child.isLaidOut }
            val samples = mutableListOf<AnimationSample>()
            scenario.onActivity { activity ->
                val capture = NativeSceneCapture(false)
                val binding = CaptureWindow(activity.window, 1, 1)
                val origin = IntArray(2).also(host::getLocationOnScreen)
                val animators = listOf(
                    ObjectAnimator.ofFloat(ancestor, View.TRANSLATION_X, 0f, 36f),
                    ObjectAnimator.ofFloat(ancestor, View.ALPHA, 1f, 0f),
                    ObjectAnimator.ofFloat(child, View.TRANSLATION_X, 0f, 64f),
                    ObjectAnimator.ofFloat(child, View.TRANSLATION_Y, 0f, 16f),
                    ObjectAnimator.ofFloat(child, View.ALPHA, 1f, .5f),
                )
                try {
                    for (animator in animators) {
                        animator.duration = duration
                        animator.interpolator = LinearInterpolator()
                    }
                    for (time in 0L..duration step 50L) {
                        // Seeking applies every property before the observation. Both draws see the same frame.
                        for (animator in animators) animator.currentPlayTime = time
                        val scene = capture.observe(listOf(binding), 4096, 4096).scene
                        val reference = readPixels(width, height) { host.draw(this) }
                        samples += AnimationSample(time, scene, reference, origin[0], origin[1])
                    }
                } finally {
                    animators.forEach(ObjectAnimator::cancel)
                    capture.clear()
                }
            }

            val file = Files.createTempFile("vsc3-native-animation", ".vsc3").toFile()
            try {
                VisualRecordingWriter(file, 64 * 1024).use { writer ->
                    for (sample in samples) writer.appendScene(sample.time, sample.scene)
                    writer.finish(VisualEndReason.Stopped)
                }
                VisualRecordingReader.openForRecovery(file).use { reader ->
                    for (sample in samples.reversed()) {
                        val decoded = checkNotNull(reader.sceneAt(sample.time))
                        assertEquals("scene at ${sample.time} ms", sample.scene, decoded)
                        val actual = readPixels(width, height) {
                            translate(-sample.left.toFloat(), -sample.top.toFloat())
                            for (element in decoded.windows.flatMap { it.elements }) {
                                if (element.paint != VisualPaint.Fill(Color.RED)) continue
                                val saved = save()
                                for (clip in element.clips) clipRect(clip.left, clip.top, clip.right, clip.bottom)
                                val b = element.bounds
                                drawRect(b.left, b.top, b.right, b.bottom, Paint().apply {
                                    color = Color.RED
                                    alpha = (255 * element.alpha + .5f).toInt()
                                })
                                restoreToCount(saved)
                            }
                        }
                        val expected = sample.pixels
                        assertArrayEquals("visible footprint at ${sample.time} ms",
                            BooleanArray(expected.size) { Color.alpha(expected[it]) != 0 },
                            BooleanArray(actual.size) { Color.alpha(actual[it]) != 0 })
                        for (index in expected.indices) {
                            assertEquals("alpha at ${sample.time} ms (${index % width}, ${index / width})",
                                Color.alpha(expected[index]).toFloat(), Color.alpha(actual[index]).toFloat(), 1f)
                        }
                    }
                }
                val visibleCounts = samples.map { sample -> sample.pixels.count { Color.alpha(it) != 0 } }
                assertTrue("Animation must move through the clip", visibleCounts.distinct().size >= 4)
                assertEquals(0, visibleCounts.last())
                assertTrue(visibleCounts.first() > 0)
            } finally {
                file.delete()
            }
        }
    }

    private data class AnimationSample(
        val time: Long,
        val scene: VisualScene,
        val pixels: IntArray,
        val left: Int,
        val top: Int,
    )

    private fun readPixels(width: Int, height: Int, draw: Canvas.() -> Unit): IntArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bitmap).draw()
            return IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun recycledListRowRejectsOldImageWhileNewImageIsPending() {
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            lateinit var list: ListView
            lateinit var adapter: BaseAdapter
            var color = Color.RED
            var reused = false
            scenario.onActivity { activity ->
                list = ListView(activity)
                adapter = object : BaseAdapter() {
                    override fun getCount() = 1
                    override fun getItem(position: Int) = color
                    override fun getItemId(position: Int) = position.toLong()
                    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                        val row = (convertView as? ImageView) ?: ImageView(activity).apply {
                            layoutParams = android.widget.AbsListView.LayoutParams(-1, 100)
                        }
                        if (color == Color.BLUE) reused = convertView === row
                        row.setImageDrawable(android.graphics.drawable.ColorDrawable(color))
                        return row
                    }
                }
                list.adapter = adapter
                activity.setContentView(list)
            }
            await(scenario) { list.getChildAt(0)?.isLaidOut == true }
            lateinit var row: View
            lateinit var capture: NativeSceneCapture
            lateinit var binding: CaptureWindow
            lateinit var initial: CapturedScene
            lateinit var old: NativeSceneCapture.ImageJob
            scenario.onActivity {
                row = list.getChildAt(0)
                capture = NativeSceneCapture(true)
                binding = CaptureWindow(it.window, 1, 1)
                initial = capture.observe(listOf(binding), 4096, 4096)
                old = checkNotNull(capture.nextImage(0))
                color = Color.BLUE
                adapter.notifyDataSetChanged()
            }
            try {
                await(scenario) { reused && list.getChildAt(0) === row }
                scenario.onActivity {
                    val rebound = capture.observe(listOf(binding), 4096, 4096)
                    assertOnlyNewImageIsCommitted(capture, initial, rebound, old, Color.BLUE)
                }
            } finally {
                scenario.onActivity {
                    old.pixels.discard()
                    capture.clear()
                }
            }
        }
    }

    @Test
    fun reattachingSameViewAndDrawableInvalidatesImageFromPreviousAttachment() {
        withImage { _, host, capture, binding ->
            val image = host.getChildAt(0) as ImageView
            val drawable = image.drawable
            val initial = capture.observe(listOf(binding), 4096, 4096)
            val old = checkNotNull(capture.nextImage(0))
            try {
                host.removeView(image)
                assertFalse(image.isAttachedToWindow)
                host.addView(image)
                assertTrue(image.isAttachedToWindow)
                assertTrue(image.drawable === drawable)
                // There is no scene observation between detach, reattach and the late result.
                assertFalse(capture.accept(old.id, old.revision))
                val rebound = capture.observe(listOf(binding), 4096, 4096)
                assertOnlyNewImageIsCommitted(capture, initial, rebound, old, Color.RED, oldAlreadyRejected = true)
            } finally {
                old.pixels.discard()
            }
        }
    }

    private fun assertOnlyNewImageIsCommitted(
        capture: NativeSceneCapture,
        initial: CapturedScene,
        rebound: CapturedScene,
        old: NativeSceneCapture.ImageJob,
        expectedColor: Int,
        oldAlreadyRejected: Boolean = false,
    ) {
        val fresh = checkNotNull(capture.nextImage(1))
        val file = Files.createTempFile("vsc3-rebound", ".vsc3").toFile()
        try {
            assertNotEquals(old.revision, fresh.revision)
            VisualRecordingWriter(file, 64 * 1024, revision = VisualFormatRevision.V2).use { writer ->
                val scenes = SceneWriter(writer)
                val stale = old.pixels.prepare(scenes)
                scenes.observe(0, initial)
                scenes.observe(10, rebound)
                if (!oldAlreadyRejected && capture.accept(old.id, old.revision)) {
                    scenes.bind(20, old.id, old.revision, stale)
                    error("Accepted pixels from an obsolete image task")
                }
                val current = fresh.pixels.prepare(scenes)
                assertTrue(capture.accept(fresh.id, fresh.revision))
                assertEquals(0, capture.imagesInFlight)
                scenes.bind(30, fresh.id, fresh.revision, current)
                writer.finish(VisualEndReason.Stopped)
            }
            VisualRecordingReader.openForRecovery(file).use { reader ->
                fun imageAt(time: Long) = checkNotNull(reader.sceneAt(time)).windows.flatMap { it.elements }
                    .mapNotNull { it.paint as? VisualPaint.Image }.single()
                assertEquals(3L, reader.commitCount)
                assertNull(imageAt(0).resource)
                assertNull(imageAt(20).resource)
                val png = reader.readPng(checkNotNull(imageAt(30).resource))
                val bitmap = checkNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
                try {
                    assertEquals(expectedColor, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
                } finally {
                    bitmap.recycle()
                }
            }
        } finally {
            fresh.pixels.discard()
            file.delete()
        }
    }

    @Test
    fun ancestorPrivacyAndSecureWindowRejectAlreadyCapturedImages() {
        withImage { activity, host, capture, binding ->
            fun observe() = capture.observe(listOf(binding), 4096, 4096).scene
            var now = 0L
            for (mode in listOf(ReplayPrivacyMode.Mask, ReplayPrivacyMode.Block)) {
                observe()
                val job = checkNotNull(capture.nextImage(now))
                try {
                    ReplayPrivacy.set(host, mode)
                    // Do not sample again before accepting the result.
                    assertFalse(capture.accept(job.id, job.revision))
                    val paints = observe().windows.flatMap { it.elements }.map { it.paint }
                    assertTrue(VisualPaint.Redaction in paints)
                    assertFalse(paints.any { it is VisualPaint.Image })
                    assertNull(capture.nextImage(now))
                } finally {
                    job.pixels.discard()
                    ReplayPrivacy.clear(host)
                }
                now += 1_001
            }
            observe()
            val job = checkNotNull(capture.nextImage(now))
            try {
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                assertFalse(capture.accept(job.id, job.revision))
                assertTrue(observe().windows.isEmpty())
                assertNull(capture.nextImage(now))
            } finally {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                job.pixels.discard()
            }
            observe()
            val fresh = checkNotNull(capture.nextImage(now))
            try {
                assertNotEquals(job.revision, fresh.revision)
                assertTrue(capture.accept(fresh.id, fresh.revision))
                assertEquals(0, capture.imagesInFlight)
            } finally {
                fresh.pixels.discard()
            }
        }
    }

    @Test
    fun transparentAncestorRejectsInFlightImageBeforeTheNextSample() {
        withImage { _, host, capture, binding ->
            capture.observe(listOf(binding), 4096, 4096)
            val job = checkNotNull(capture.nextImage(0))
            try {
                host.alpha = 0f
                assertFalse(capture.accept(job.id, job.revision))
            } finally {
                job.pixels.discard()
            }
        }
    }

    @Test
    fun capturePreservesAncestorClipsAndMultipliesAlpha() {
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            lateinit var outer: FrameLayout
            lateinit var inner: FrameLayout
            scenario.onActivity { activity ->
                outer = FrameLayout(activity).apply {
                    alpha = .5f
                    setPadding(20, 20, 20, 20)
                    clipBounds = Rect(0, 0, 85, 95)
                }
                inner = FrameLayout(activity).apply { alpha = .5f }
                val fill = View(activity).apply { setBackgroundColor(Color.RED) }
                inner.addView(fill, FrameLayout.LayoutParams(100, 100))
                outer.addView(inner, FrameLayout.LayoutParams(100, 100).apply {
                    leftMargin = -20
                    topMargin = -20
                })
                activity.setContentView(outer, FrameLayout.LayoutParams(120, 120))
            }
            await(scenario) { outer.isLaidOut }
            scenario.onActivity { activity ->
                val capture = NativeSceneCapture(false)
                val binding = CaptureWindow(activity.window, 1, 1)
                val origin = IntArray(2).also(outer::getLocationOnScreen)
                val element = capture.observe(listOf(binding), 4096, 4096).scene.windows.single()
                    .elements.single { it.paint == VisualPaint.Fill(Color.RED) }
                assertEquals(.25f, element.alpha, 0f)
                // View.draw() skips the root View's own alpha. Apply it to a layer as the parent would.
                val reference = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
                Canvas(reference).apply {
                    val layer = saveLayerAlpha(0f, 0f, 120f, 120f, 128)
                    clipRect(0, 0, 85, 95)
                    outer.draw(this)
                    restoreToCount(layer)
                }
                val rendered = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
                Canvas(rendered).apply {
                    translate(-origin[0].toFloat(), -origin[1].toFloat())
                    for (clip in element.clips) clipRect(clip.left, clip.top, clip.right, clip.bottom)
                    val b = element.bounds
                    drawRect(b.left, b.top, b.right, b.bottom, Paint().apply {
                        color = Color.RED
                        alpha = 64
                    })
                }
                assertEquals(64f, Color.alpha(reference.getPixel(30, 30)).toFloat(), 1f)
                for (y in 0 until 120) for (x in 0 until 120) {
                    assertEquals("alpha at ($x, $y)", Color.alpha(reference.getPixel(x, y)).toFloat(),
                        Color.alpha(rendered.getPixel(x, y)).toFloat(), 1f)
                }
            }
        }
    }

    @Test
    fun dialogReorderAndReattachKeepWindowIdentityButAdvanceGeneration() {
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            lateinit var dialog: Dialog
            lateinit var label: View
            lateinit var recording: VisualRecording
            lateinit var activityBinding: VisualRecording.WindowBinding
            lateinit var oldBinding: VisualRecording.WindowBinding
            val result = ArrayBlockingQueue<VisualRecordingResult>(1)
            val directory = Files.createTempDirectory("vsc3-window-test").toFile()
            var stopRecording: (() -> Unit)? = null
            var dismissDialog: (() -> Unit)? = null
            try {
                scenario.onActivity { activity ->
                    activity.setContentView(View(activity))
                    label = View(activity).apply { setBackgroundColor(Color.MAGENTA) }
                    dialog = Dialog(activity).apply { setContentView(label); show() }
                    dismissDialog = dialog::dismiss
                }
                await(scenario) { label.isLaidOut && it.window.decorView.isLaidOut }
                scenario.onActivity {
                    recording = (VisualReplay.start(it, VisualReplayConfig(outputDirectory = directory,
                        captureImages = false, collectDiagnostics = true)) { outcome -> result.add(outcome) }
                        as VisualStartResult.Started).recording
                    stopRecording = recording::stop
                    activityBinding = recording.attach(it.window)
                    oldBinding = recording.attach(checkNotNull(dialog.window))
                }
                fun phase(name: String, action: (CaptureTestActivity) -> Unit) {
                    var samples = 0L
                    scenario.onActivity {
                        samples = checkNotNull(recording.diagnostics()).samples
                        action(it)
                    }
                    await(scenario) { checkNotNull(recording.diagnostics()).samples > samples }
                    scenario.onActivity { recording.recordEvent(name) }
                }
                phase("attached") {}
                phase("reordered") { activityBinding.bringToFront() }
                phase("detached") { oldBinding.detach() }
                phase("reattached") {
                    recording.attach(checkNotNull(dialog.window))
                    activityBinding.bringToFront()
                    oldBinding.detach()
                    oldBinding.bringToFront()
                }
                scenario.onActivity { recording.stop(); dialog.dismiss() }
                val published = result.poll(10, TimeUnit.SECONDS)
                assertTrue("Recording result: $published", published is VisualRecordingResult.Published)
                VisualRecordingReader.openForRecovery((published as VisualRecordingResult.Published).file).use { reader ->
                    val times = mutableMapOf<String, Long>()
                    reader.forEachEvent { times[it.name] = it.timeMs }
                    fun windows(phase: String) = checkNotNull(reader.sceneAt(times.getValue(phase))).windows
                    val (activity, original) = windows("attached")
                    assertTrue(original.elements.any { it.paint == VisualPaint.Fill(Color.MAGENTA) })
                    assertEquals(listOf(original, activity), windows("reordered"))
                    assertEquals(listOf(activity), windows("detached"))
                    val (renewed, unchanged) = windows("reattached")
                    assertEquals(activity, unchanged)
                    assertEquals(original.id, renewed.id)
                    assertEquals(original.generation + 1, renewed.generation)
                    val originalFill = original.elements.single { it.paint == VisualPaint.Fill(Color.MAGENTA) }
                    val renewedFill = renewed.elements.single { it.paint == VisualPaint.Fill(Color.MAGENTA) }
                    assertNotEquals(originalFill.id, renewedFill.id)
                }
            } finally {
                scenario.onActivity {
                    stopRecording?.invoke()
                    dismissDialog?.invoke()
                }
                directory.deleteRecursively()
            }
        }
    }

    private fun withImage(
        run: (CaptureTestActivity, FrameLayout, NativeSceneCapture, CaptureWindow) -> Unit,
    ) {
        ActivityScenario.launch(CaptureTestActivity::class.java).use { scenario ->
            lateinit var host: FrameLayout
            lateinit var image: ImageView
            scenario.onActivity { activity ->
                image = ImageView(activity).apply { setImageDrawable(android.graphics.drawable.ColorDrawable(Color.RED)) }
                host = FrameLayout(activity).apply {
                    addView(image, FrameLayout.LayoutParams(100, 100))
                }
                activity.setContentView(host)
            }
            await(scenario) { image.isLaidOut }
            scenario.onActivity { activity ->
                val capture = NativeSceneCapture(true)
                try {
                    run(activity, host, capture, CaptureWindow(activity.window, 1, 1))
                } finally {
                    capture.clear()
                }
            }
        }
    }

    private fun await(scenario: ActivityScenario<CaptureTestActivity>, ready: (CaptureTestActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        do {
            var done = false
            scenario.onActivity { done = ready(it) }
            if (done) return
            SystemClock.sleep(20)
        } while (SystemClock.uptimeMillis() < deadline)
        error("Timed out waiting for layout or recording sample")
    }
}
