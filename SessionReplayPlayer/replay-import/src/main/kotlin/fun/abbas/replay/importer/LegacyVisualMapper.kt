package `fun`.abbas.replay.importer

import `fun`.abbas.replay.format.VisualElement
import `fun`.abbas.replay.format.VisualPaint
import `fun`.abbas.replay.format.VisualRect
import `fun`.abbas.replay.format.VisualScene
import `fun`.abbas.replay.format.VisualWindow
import `fun`.abbas.session_replay_player.replay.model.ReplayHeader
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayResource
import `fun`.abbas.session_replay_player.replay.model.ReplayState
import `fun`.abbas.session_replay_player.replay.resource.ReplayResourceLimits
import java.io.IOException
import java.util.ArrayDeque

internal const val TILE_SIZE = 256
private const val MAX_ELEMENTS = 16_384

internal data class ImageTile(val resource: String, val x: Int, val y: Int, val width: Int, val height: Int)
internal data class MappedScene(val scene: VisualScene, val tiles: Map<Long, ImageTile>)

/** Projects legacy canvas elements and captured backgrounds into recorded-pixel geometry. */
internal class LegacyVisualMapper(
    private val header: ReplayHeader,
    private val resources: Map<String, ReplayResource>,
) {
    private val windowIds = HashMap<String, Long>()
    private val imagePixelLimit = ReplayResourceLimits().maxPixels
    private var nextWindow = 3L
    private var nextElement = 1L
    private var previousIds = emptyMap<ElementKey, Long>()
    val unavailableResources = linkedSetOf<String>()
    var imagesWithoutReference = false
        private set
    var estimatedTextAppearance = false
        private set

    fun map(timeline: LegacyTimeline, time: Long): MappedScene {
        val single = timeline.singleTree(time)
        val root = single?.let { state -> state.rootIds.singleOrNull()?.let(state.nodes::get) }
        val decor = root?.takeIf { it.left == 0.0 && it.top == 0.0 && it.right >= 1 && it.bottom >= 1 }
        val width = decor?.right?.toInt() ?: header.screenWidthPx
        val height = decor?.bottom?.toInt() ?: header.screenHeightPx
        val viewport = VisualRect(0f, 0f, width.toFloat(), height.toFloat())
        val frame = Frame(viewport)
        val windows = ArrayList<VisualWindow>()
        val background = ArrayList<VisualElement>()
        frame.add(background, ElementKey(1), viewport, viewport, 1f, VisualPaint.Fill(-1))
        timeline.screenshotId?.let { frame.image(background, ElementKey(1, slot = 1), viewport, viewport, 1f, it) }
        if (single != null) {
            windows += VisualWindow(2, 1, viewport, frame.tree(2, single, 0f))
        }
        for ((snapshot, tree) in timeline.windows(time)) {
            if (!snapshot.visible) continue
            val id = windowIds.getOrPut(snapshot.id) { nextWindow++ }
            val bounds = rect(snapshot.left, snapshot.top, snapshot.right, snapshot.bottom)
            windows += VisualWindow(id, 1, bounds?.takeIf { it.right > it.left && it.bottom > it.top } ?: viewport,
                frame.tree(id, tree, snapshot.dimAmount.toFloat()))
        }
        if (windows.isEmpty()) {
            windows += VisualWindow(1, 1, viewport, background)
        } else {
            val first = windows.first()
            windows[0] = first.copy(elements = background + first.elements)
        }
        previousIds = frame.ids
        return MappedScene(VisualScene(width, height, windows), frame.tiles)
    }

    private inner class Frame(private val viewport: VisualRect) {
        val ids = HashMap<ElementKey, Long>()
        val tiles = LinkedHashMap<Long, ImageTile>()

        fun tree(window: Long, tree: ReplayState, dim: Float): List<VisualElement> {
            val out = ArrayList<VisualElement>()
            if (dim > 0f) add(out, ElementKey(window, slot = 3), viewport, viewport, dim.coerceAtMost(1f),
                VisualPaint.Fill(0xff000000.toInt()))
            val pending = ArrayDeque<Visit>()
            tree.rootIds.asReversed().forEach { pending.push(Visit(it, viewport, 1f)) }
            while (pending.isNotEmpty()) {
                val visit = pending.pop()
                val node = tree.nodes.getValue(visit.id)
                if (!node.visibility.equals("visible", ignoreCase = true)) continue
                val alpha = (visit.alpha * node.alpha.toFloat()).coerceIn(0f, 1f)
                if (alpha <= 0f) continue
                val bounds = rect(node.left, node.top, node.right, node.bottom)
                    ?: throw IOException("Node bounds exceed V3 coordinate range")
                val clip = bounds.intersect(visit.clip) ?: continue
                val key = ElementKey(window, node.id)
                if (node.type.equals("blocked", ignoreCase = true)) {
                    add(out, key, bounds, clip, alpha, VisualPaint.Redaction)
                    continue
                }
                node.backgroundColorArgb?.let { add(out, key, bounds, clip, alpha, VisualPaint.Fill(it.toInt())) }
                when (node.type.lowercase()) {
                    "button" -> {
                        add(out, key.copy(slot = 1), bounds, clip, alpha, VisualPaint.Fill(0xff90caf9.toInt()))
                        text(out, key, node.text, bounds, clip, alpha, 0xff000000.toInt())
                    }
                    "text" -> text(out, key, node.text, bounds, clip, alpha, 0xff000000.toInt())
                    "edittext" -> {
                        add(out, key.copy(slot = 1), bounds, clip, alpha * 0.55f, VisualPaint.Fill(0xffe3f2fd.toInt()))
                        text(out, key, node.text, bounds, clip, alpha, 0xff1565c0.toInt())
                    }
                    "image" -> image(out, key.copy(slot = 2), bounds, clip, alpha, node.resourceId)
                }
                for (child in node.children.asReversed()) pending.push(Visit(child, clip, alpha))
            }
            return out
        }

        private fun text(
            out: MutableList<VisualElement>, key: ElementKey, text: String?, bounds: VisualRect,
            clip: VisualRect, alpha: Float, color: Int,
        ) {
            if (text.isNullOrEmpty()) return
            estimatedTextAppearance = true
            val size = minOf((12 * header.density).toFloat().coerceAtLeast(1f), bounds.bottom - bounds.top)
            for ((index, line) in text.lineSequence().withIndex()) {
                val baseline = size * (1 + index * 1.2f)
                if (baseline > bounds.bottom - bounds.top) break
                if (line.isNotEmpty()) add(out, key.copy(slot = 4, part = index), bounds, clip, alpha,
                    VisualPaint.Text(line, color, size, baseline, 0f, false, false))
            }
        }

        fun image(
            out: MutableList<VisualElement>, key: ElementKey, bounds: VisualRect, clip: VisualRect,
            alpha: Float, id: String?,
        ) {
            val resource = id?.let(resources::get)
            if (resource?.data == null) {
                if (id == null) imagesWithoutReference = true else unavailableResources += id
                add(out, key, bounds, clip, alpha, VisualPaint.Image(null))
                return
            }
            if (resource.width.toLong() * resource.height > imagePixelLimit) {
                throw IOException("Image dimensions exceed the historical resource limit")
            }
            var part = 0
            for (y in 0 until resource.height step TILE_SIZE) for (x in 0 until resource.width step TILE_SIZE) {
                val w = minOf(TILE_SIZE, resource.width - x)
                val h = minOf(TILE_SIZE, resource.height - y)
                val tileBounds = VisualRect(
                    scaled(bounds.left, bounds.right, x, resource.width),
                    scaled(bounds.top, bounds.bottom, y, resource.height),
                    scaled(bounds.left, bounds.right, x + w, resource.width),
                    scaled(bounds.top, bounds.bottom, y + h, resource.height),
                )
                val element = add(out, key.copy(part = part++), tileBounds, clip, alpha, VisualPaint.Image(null))
                tiles[element] = ImageTile(resource.id, x, y, w, h)
            }
        }

        fun add(
            out: MutableList<VisualElement>, key: ElementKey, bounds: VisualRect, clip: VisualRect,
            alpha: Float, paint: VisualPaint,
        ): Long {
            if (ids.size >= MAX_ELEMENTS) throw IOException("Imported scene exceeds the V3 element limit")
            val id = previousIds[key] ?: nextElement++
            check(ids.put(key, id) == null)
            out += VisualElement(id, bounds, alpha, listOf(clip), paint)
            return id
        }
    }

    private data class Visit(val id: Long, val clip: VisualRect, val alpha: Float)
    private data class ElementKey(val window: Long, val node: Long? = null, val slot: Int = 0, val part: Int = 0)
}

private fun rect(left: Double, top: Double, right: Double, bottom: Double): VisualRect? {
    val values = listOf(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
    return if (values.all(Float::isFinite)) VisualRect(values[0], values[1], values[2], values[3]) else null
}

private fun VisualRect.intersect(other: VisualRect): VisualRect? {
    val x = maxOf(left, other.left)
    val y = maxOf(top, other.top)
    val r = minOf(right, other.right)
    val b = minOf(bottom, other.bottom)
    return if (r > x && b > y) VisualRect(x, y, r, b) else null
}

private fun scaled(start: Float, end: Float, value: Int, total: Int): Float =
    (start.toDouble() + (end.toDouble() - start) * value / total).toFloat()
