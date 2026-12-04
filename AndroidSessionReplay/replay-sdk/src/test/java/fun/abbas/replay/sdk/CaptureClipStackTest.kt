package `fun`.abbas.replay.sdk

import `fun`.abbas.replay.format.VisualRect
import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class CaptureClipStackTest {
    @Test fun intersectionsMatchFullChainAcrossPushAndRestore() {
        val random = Random(81)
        val stack = CaptureClipStack()
        val reference = ArrayList<VisualRect>()
        repeat(2000) {
            if (reference.size >= 100 || (reference.isNotEmpty() && random.nextBoolean())) {
                val depth = random.nextInt(reference.size + 1)
                stack.restore(depth)
                while (reference.size > depth) reference.removeAt(reference.lastIndex)
            } else {
                val x = random.nextInt(200).toFloat(); val y = random.nextInt(200).toFloat()
                val rect = VisualRect(x, y, x + random.nextInt(150), y + random.nextInt(150))
                stack.push(rect); reference.add(rect)
            }
            val target = VisualRect(30f, 20f, 120f, 140f)
            var l = target.left; var t = target.top; var r = target.right; var b = target.bottom
            for (clip in reference) {
                l = maxOf(l, clip.left); t = maxOf(t, clip.top)
                r = minOf(r, clip.right); b = minOf(b, clip.bottom)
            }
            assertEquals(r > l && b > t, stack.intersects(target))
            assertEquals(reference, stack.snapshot())
        }
    }

    @Test fun snapshotsSurviveSiblingAndNextCaptureChanges() {
        val stack = CaptureClipStack()
        val root = VisualRect(0f, 0f, 200f, 200f)
        stack.push(root)
        val first = stack.snapshot()
        assertSame(first, stack.snapshot())
        stack.push(VisualRect(10f, 20f, 60f, 70f))
        val nested = stack.snapshot()
        stack.restore(1)
        stack.push(VisualRect(80f, 90f, 140f, 150f))
        stack.restore(0)
        stack.push(VisualRect(1f, 1f, 2f, 2f))
        assertEquals(listOf(root), first)
        assertEquals(listOf(root, VisualRect(10f, 20f, 60f, 70f)), nested)
    }
}
