package `fun`.abbas.replay.recorder

import android.app.AlertDialog
import android.content.Context
import android.view.View
import android.widget.PopupWindow
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.recorder.api.RecorderState
import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.api.ReplayRecorderConfig
import `fun`.abbas.replay.recorder.writer.model.SceneSnapshotFrame
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayWindowSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Multi-window attach/dismiss coverage for the SceneSnapshot recording path.
 */
@RunWith(AndroidJUnit4::class)
class MultiWindowRecordingInstrumentedTest {

    @Test
    fun activityDialogPopup_attachDismiss_writesSceneFrames() {
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()
        val stopLatch = CountDownLatch(1)
        val stopResult = AtomicReference<Result<*>>()

        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                recorderRef.set(
                    DefaultReplayRecorder(
                        activity = activity,
                        config = ReplayRecorderConfig(
                            sampleIntervalMs = 50L,
                            fullSnapshotIntervalMs = 200L,
                            maxDurationMs = 30_000L,
                            maxFileBytes = 2L * 1024L * 1024L,
                            minFreeDiskBytes = 1L,
                        ),
                    ),
                )
                val dir = File(activity.cacheDir, "core-multi-window").also {
                    if (it.exists()) it.deleteRecursively()
                    it.mkdirs()
                }
                outputRef.set(ReplayOutput(dir, "multi-window.replay"))
            }

            assertTrue(startRecorderBlocking(recorderRef.get(), outputRef.get()).isSuccess)

            scenario.onActivity { activity ->
                val dialog = AlertDialog.Builder(activity)
                    .setTitle("Confirm")
                    .setMessage("ok")
                    .create()
                dialog.show()
                val dialogBinding = recorderRef.get().attachDialog(dialog, "ConfirmDialog").getOrThrow()

                val content = TextView(activity).apply { text = "popup" }
                val popup = PopupWindow(content, 200, 100, true)
                popup.showAsDropDown(activity.findViewById(android.R.id.content))
                val popupBinding = recorderRef.get().attachPopup(popup, "ActionPopup").getOrThrow()

                assertTrue(dialogBinding.windowId.startsWith("dialog:"))
                assertTrue(popupBinding.windowId.startsWith("popup:"))

                dialog.dismiss()
                dialogBinding.detach()
                popup.dismiss()
                popupBinding.detach()
            }

            Thread.sleep(300L)

            scenario.onActivity {
                assertEquals(RecorderState.Recording, recorderRef.get().state)
                recorderRef.get().stop { result ->
                    stopResult.set(result)
                    stopLatch.countDown()
                }
            }
            assertTrue(stopLatch.await(15, TimeUnit.SECONDS))
            assertTrue(stopResult.get()!!.isSuccess)

            val file = outputRef.get().finalFile
            assertTrue(file.exists())
            val document = ReplayJson.format.decodeFromString(
                ReplayDocument.serializer(),
                file.readText(Charsets.UTF_8),
            )
            val scenes = document.frames.filterIsInstance<SceneSnapshotFrame>()
            assertTrue("expected scene frames, got ${document.frames.map { it::class.simpleName }}", scenes.isNotEmpty())
            assertTrue(scenes.any { scene -> scene.windows.any { it.windowType == "dialog" } })
            assertTrue(scenes.any { scene -> scene.windows.any { it.windowType == "popup" } })

            scenario.onActivity { recorderRef.get().release() }
        }
    }

    @Test
    fun dialog_oldBindingDetach_doesNotKillReattachedSession() {
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()
        val stopLatch = CountDownLatch(1)
        val stopResult = AtomicReference<Result<*>>()

        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                recorderRef.set(
                    DefaultReplayRecorder(
                        activity = activity,
                        config = ReplayRecorderConfig(
                            sampleIntervalMs = 50L,
                            fullSnapshotIntervalMs = 200L,
                            maxDurationMs = 30_000L,
                            maxFileBytes = 2L * 1024L * 1024L,
                            minFreeDiskBytes = 1L,
                        ),
                    ),
                )
                val dir = File(activity.cacheDir, "core-multi-window-binding-token").also {
                    if (it.exists()) it.deleteRecursively()
                    it.mkdirs()
                }
                outputRef.set(ReplayOutput(dir, "binding-token.replay"))
            }

            assertTrue(startRecorderBlocking(recorderRef.get(), outputRef.get()).isSuccess)

            scenario.onActivity { activity ->
                val dialog = AlertDialog.Builder(activity)
                    .setTitle("Confirm")
                    .setMessage("ok")
                    .create()
                dialog.show()
                val first = recorderRef.get().attachDialog(dialog, "ConfirmDialog").getOrThrow()
                val second = recorderRef.get().attachDialog(dialog, "ConfirmDialog").getOrThrow()
                assertEquals(first.windowId, second.windowId)

                // Stale handle must not tear down the re-attached session.
                first.detach()
            }

            Thread.sleep(300L)

            scenario.onActivity {
                recorderRef.get().stop { result ->
                    stopResult.set(result)
                    stopLatch.countDown()
                }
            }
            assertTrue(stopLatch.await(15, TimeUnit.SECONDS))
            assertTrue(stopResult.get()!!.isSuccess)

            val document = ReplayJson.format.decodeFromString(
                ReplayDocument.serializer(),
                outputRef.get().finalFile.readText(Charsets.UTF_8),
            )
            val scenes = document.frames.filterIsInstance<SceneSnapshotFrame>()
            assertTrue(
                "dialog session must survive stale binding.detach()",
                scenes.any { scene -> scene.windows.any { it.windowType == "dialog" } },
            )

            scenario.onActivity { activity ->
                // Explicit detach still required for Dialog (no auto root-detach).
                // Binding already invalidated by stop — must not throw.
                recorderRef.get().release()
            }
        }
    }

    @Test
    fun popup_dismissWithoutDetach_autoCleansAfterDeferredConfirm() {
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()
        val stopLatch = CountDownLatch(1)

        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                recorderRef.set(
                    DefaultReplayRecorder(
                        activity = activity,
                        config = ReplayRecorderConfig(
                            sampleIntervalMs = 50L,
                            fullSnapshotIntervalMs = 200L,
                            maxDurationMs = 30_000L,
                            maxFileBytes = 2L * 1024L * 1024L,
                            minFreeDiskBytes = 1L,
                        ),
                    ),
                )
                val dir = File(activity.cacheDir, "core-multi-window-popup-auto").also {
                    if (it.exists()) it.deleteRecursively()
                    it.mkdirs()
                }
                outputRef.set(ReplayOutput(dir, "popup-auto.replay"))
            }

            assertTrue(startRecorderBlocking(recorderRef.get(), outputRef.get()).isSuccess)

            scenario.onActivity { activity ->
                val content = TextView(activity).apply { text = "popup" }
                val popup = PopupWindow(content, 200, 100, true)
                popup.showAsDropDown(activity.findViewById(android.R.id.content))
                recorderRef.get().attachPopup(popup, "ActionPopup").getOrThrow()
                // Host forgets detach — Popup should auto-clean after deferred confirm.
                popup.dismiss()
            }

            Thread.sleep(300L)

            scenario.onActivity {
                recorderRef.get().stop { stopLatch.countDown() }
            }
            assertTrue(stopLatch.await(15, TimeUnit.SECONDS))
            scenario.onActivity { recorderRef.get().release() }
        }
    }

    @Test
    fun dialog_reattachSameInstance_andDetachAfterStop_areSafe() {
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()
        val stopLatch = CountDownLatch(1)
        val bindingRef = AtomicReference<`fun`.abbas.replay.recorder.api.ReplayWindowBinding>()

        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                recorderRef.set(
                    DefaultReplayRecorder(
                        activity = activity,
                        config = ReplayRecorderConfig(
                            sampleIntervalMs = 50L,
                            fullSnapshotIntervalMs = 200L,
                            maxDurationMs = 30_000L,
                            maxFileBytes = 2L * 1024L * 1024L,
                            minFreeDiskBytes = 1L,
                        ),
                    ),
                )
                val dir = File(activity.cacheDir, "core-multi-window-rebind").also {
                    if (it.exists()) it.deleteRecursively()
                    it.mkdirs()
                }
                outputRef.set(ReplayOutput(dir, "rebind.replay"))
            }

            assertTrue(startRecorderBlocking(recorderRef.get(), outputRef.get()).isSuccess)

            scenario.onActivity { activity ->
                val dialog = AlertDialog.Builder(activity)
                    .setTitle("Confirm")
                    .setMessage("ok")
                    .create()
                dialog.show()
                val first = recorderRef.get().attachDialog(dialog, "ConfirmDialog").getOrThrow()
                val second = recorderRef.get().attachDialog(dialog, "ConfirmDialog").getOrThrow()
                assertEquals(first.windowId, second.windowId)
                bindingRef.set(second)

                dialog.dismiss()
                // Dialog requires explicit detach (no auto root-detach).
                second.detach()
                first.detach()
            }

            Thread.sleep(200L)

            scenario.onActivity {
                recorderRef.get().stop { stopLatch.countDown() }
            }
            assertTrue(stopLatch.await(15, TimeUnit.SECONDS))

            scenario.onActivity {
                bindingRef.get().detach()
                bindingRef.get().detach()
                recorderRef.get().release()
            }
        }
    }

    @Test
    fun activityIds_areInstanceScoped() {
        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val a = `fun`.abbas.replay.recorder.internal.WindowDescriptor.forActivity(activity, 0)
                val b = `fun`.abbas.replay.recorder.internal.WindowDescriptor.forActivity(activity, 1)
                assertEquals(a.id, b.id)
                assertTrue(a.id.contains(System.identityHashCode(activity).toString()))
                assertTrue(a.id.startsWith("activity:"))
            }
        }
    }

    /**
     * Regression: PopupWindow content can measure 0×0 on the attach frame; the next
     * layout pass must produce a scene window with real bounds (see WindowCaptureSession
     * deferred post-capture + OnPreDraw).
     */
    @Test
    fun popup_firstFrameZeroSize_nextFrameHasValidBounds() {
        val recorderRef = AtomicReference<DefaultReplayRecorder>()
        val outputRef = AtomicReference<ReplayOutput>()
        val stopLatch = CountDownLatch(1)
        val stopResult = AtomicReference<Result<*>>()
        val allowRealSize = AtomicBoolean(false)

        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                recorderRef.set(
                    DefaultReplayRecorder(
                        activity = activity,
                        config = ReplayRecorderConfig(
                            sampleIntervalMs = 40L,
                            fullSnapshotIntervalMs = 120L,
                            maxDurationMs = 30_000L,
                            maxFileBytes = 2L * 1024L * 1024L,
                            minFreeDiskBytes = 1L,
                        ),
                    ),
                )
                val dir = File(activity.cacheDir, "core-multi-window-popup-zero").also {
                    if (it.exists()) it.deleteRecursively()
                    it.mkdirs()
                }
                outputRef.set(ReplayOutput(dir, "popup-zero.replay"))
            }

            assertTrue(startRecorderBlocking(recorderRef.get(), outputRef.get()).isSuccess)

            scenario.onActivity { activity ->
                val content = DeferredSizeTextView(activity, allowRealSize).apply {
                    text = "deferred-popup"
                }
                val popup = PopupWindow(content, 240, 120, true)
                popup.showAsDropDown(activity.findViewById(android.R.id.content))
                // Attach while content still reports 0×0 (first scene may be zero-sized).
                recorderRef.get().attachPopup(popup, "DeferredPopup").getOrThrow()

                // Unlock real measure after the attach + deferred zero-size captures.
                // update() is required because a 0×0 measure pass can collapse the
                // PopupWindow layout params; requestLayout alone would stay at 0×0.
                content.post {
                    allowRealSize.set(true)
                    popup.update(240, 120)
                    content.requestLayout()
                }
            }

            Thread.sleep(700L)

            scenario.onActivity {
                recorderRef.get().stop { result ->
                    stopResult.set(result)
                    stopLatch.countDown()
                }
            }
            assertTrue(stopLatch.await(15, TimeUnit.SECONDS))
            val stopped = stopResult.get()
            assertTrue(
                "stop failed: ${stopped?.exceptionOrNull()}",
                stopped != null && stopped.isSuccess,
            )

            val document = ReplayJson.format.decodeFromString(
                ReplayDocument.serializer(),
                outputRef.get().finalFile.readText(Charsets.UTF_8),
            )
            val popupWindows = document.frames
                .filterIsInstance<SceneSnapshotFrame>()
                .flatMap { it.windows }
                .filter { it.windowType == "popup" }
            val sizeSummary = popupWindows.joinToString { w ->
                "${w.width().toInt()}x${w.height().toInt()}"
            }

            assertTrue(
                "expected popup windows in scene frames (frames=${document.frames.map { it::class.simpleName }})",
                popupWindows.isNotEmpty(),
            )
            assertTrue(
                "expected at least one zero-sized popup frame before layout; sizes=[$sizeSummary]",
                popupWindows.any { it.isZeroSized() },
            )
            assertTrue(
                "expected a later popup frame with valid bounds after layout; sizes=[$sizeSummary]",
                popupWindows.any { !it.isZeroSized() && it.width() >= 100.0 && it.height() >= 50.0 },
            )

            scenario.onActivity { recorderRef.get().release() }
        }
    }

    private fun ReplayWindowSnapshot.width(): Double = right - left

    private fun ReplayWindowSnapshot.height(): Double = bottom - top

    private fun ReplayWindowSnapshot.isZeroSized(): Boolean =
        width() <= 0.0 || height() <= 0.0

    /**
     * Measures 0×0 until [allowRealSize] flips, so attach-time capture can observe
     * the Popup zero-size race deterministically.
     */
    private class DeferredSizeTextView(
        context: Context,
        private val allowRealSize: AtomicBoolean,
    ) : TextView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (!allowRealSize.get()) {
                setMeasuredDimension(0, 0)
                return
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private fun startRecorderBlocking(
        recorder: DefaultReplayRecorder,
        output: ReplayOutput,
    ): Result<Unit> {
        val latch = CountDownLatch(1)
        val result = AtomicReference<Result<Unit>>()
        Thread {
            result.set(recorder.start(output))
            latch.countDown()
        }.start()
        assertTrue(latch.await(15, TimeUnit.SECONDS))
        return result.get()!!
    }
}
