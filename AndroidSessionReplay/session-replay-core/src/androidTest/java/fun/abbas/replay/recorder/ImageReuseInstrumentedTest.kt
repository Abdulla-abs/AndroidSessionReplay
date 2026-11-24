package `fun`.abbas.replay.recorder

import android.graphics.Bitmap
import android.graphics.Color
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.recorder.capture.image.*
import `fun`.abbas.replay.recorder.api.*
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageReuseInstrumentedTest {
    @Test fun isolatedPollRejectsReboundAndPrivateCandidatesWithoutTreeCapture() {
        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
            lateinit var root: LinearLayout
            lateinit var view: ImageView
            val capture = ImageCapture(ImageCaptureBudget())
            scenario.onActivity { activity ->
                root = LinearLayout(activity)
                view = ImageView(activity).apply { setImageDrawable(android.graphics.drawable.ColorDrawable(Color.RED)) }
                root.addView(view, LinearLayout.LayoutParams(80,80)); activity.setContentView(root)
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                fun discover(): Map<Long, ImageReference> {
                    val refs = linkedMapOf<Long, ImageReference>()
                    capture.observe(view, 1L, refs)
                    capture.finish(root, refs, false, { 0L }, { true })
                    return refs
                }
                val first = discover()
                val batch = capture.poll(root, first, { 1L }, { true })
                assertEquals(1, batch.samples.size)
                assertEquals(Color.RED, batch.samples.single().bitmap!!.getPixel(40,40))
                batch.samples.forEach { it.release() }
                view.setImageDrawable(android.graphics.drawable.ColorDrawable(Color.BLUE))
                assertTrue(capture.poll(root, first, { 2L }, { true }).samples.isEmpty())
                assertFalse(first.getValue(1L).valid)
                val second = discover()
                ReplayPrivacy.set(root, ReplayPrivacyMode.Mask)
                assertTrue(capture.poll(root, second, { 3L }, { true }).samples.isEmpty())
                assertFalse(second.getValue(1L).valid)
                ReplayPrivacy.clear(root)
                val third = discover()
                val fresh = capture.poll(root, third, { 4L }, { true })
                assertEquals(1, fresh.samples.size)
                fresh.samples.forEach { it.release() }
                capture.stop()
            }
        }
    }
    @Test fun prioritizesMissingImagesWithoutConflatingTintAndInvalidatesMutationAndPrivacy() {
        ActivityScenario.launch(CoreTestActivity::class.java).use { scenario ->
            lateinit var root: LinearLayout
            lateinit var views: List<ImageView>
            val a=Bitmap.createBitmap(40,40,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
            val b=Bitmap.createBitmap(40,40,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
            val capture=ImageCapture(ImageCaptureBudget())
            scenario.onActivity { activity ->
                root=LinearLayout(activity)
                views=List(3) { index -> ImageView(activity).apply { setImageBitmap(if(index==2) b else a);root.addView(this,LinearLayout.LayoutParams(80,80)) } }
                views[1].drawable.setTint(Color.YELLOW)
                activity.setContentView(root)
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            scenario.onActivity {
                fun collect(): CapturedImages {
                    val refs=linkedMapOf<Long,ImageReference>()
                    views.forEachIndexed { i,v -> capture.observe(v,i.toLong(),refs) }
                    return capture.finish(root,refs,true,{ 0L },{ true })
                }
                // Model the writer's publication after validation/durable commit.
                fun publish(batch: CapturedImages,id: String) { batch.samples.forEach { it.reference.resourceId=id;it.release() } }
                val first=collect();assertEquals(2,first.samples.size)
                assertEquals(Color.RED,first.samples[0].bitmap!!.getPixel(40,40))
                assertEquals(Color.YELLOW,first.samples[1].bitmap!!.getPixel(40,40))
                first.samples[0].reference.resourceId="red"
                first.samples[1].reference.resourceId="tinted-red"
                first.samples.forEach { it.release() }
                val second=collect();assertEquals("red",second.references[0L]?.resourceId);assertEquals("tinted-red",second.references[1L]?.resourceId)
                assertEquals(1,second.samples.size);publish(second,"blue")
                views[1].setImageDrawable(android.graphics.drawable.BitmapDrawable(root.resources,a).apply { setTint(Color.CYAN) })
                val tinted=collect();assertNull(tinted.references[1L]?.resourceId);assertEquals(1,tinted.samples.size)
                assertEquals(Color.CYAN,tinted.samples[0].bitmap!!.getPixel(40,40));publish(tinted,"cyan")
                views[1].setImageBitmap(b)
                val reused=collect();assertNull(reused.references[1L]?.resourceId);assertEquals(1,reused.samples.size);publish(reused,"blue")
                b.eraseColor(Color.GREEN)
                val changed=collect();assertNull(changed.references[1L]?.resourceId);assertNull(changed.references[2L]?.resourceId);publish(changed,"green")
                views[0].setPadding(2,2,2,2)
                val padded=collect();assertNull(padded.references[0L]?.resourceId);publish(padded,"padded-red")
                val oldReference=padded.references[0L]!!
                ReplayPrivacy.set(root,ReplayPrivacyMode.Mask)
                capture.finish(root,emptyMap(),true,{ 0L },{ true }).samples.forEach { it.release() }
                ReplayPrivacy.clear(root)
                val afterPrivacy=collect()
                assertFalse(oldReference.valid)
                assertTrue(afterPrivacy.references.values.all { it.resourceId==null })
                afterPrivacy.samples.forEach { it.release() }
                capture.stop()
            }
        }
    }
}
