package `fun`.abbas.session_replay_player.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import `fun`.abbas.session_replay_player.player.EventWindow
import `fun`.abbas.session_replay_player.player.model.PlayerLoadState
import `fun`.abbas.session_replay_player.player.model.PlayerUiState
import `fun`.abbas.session_replay_player.player.renderer.ReplayCoordinateMapper
import `fun`.abbas.session_replay_player.player.scrollDeltaOrNull
import `fun`.abbas.session_replay_player.player.sourcePointOrNull
import `fun`.abbas.session_replay_player.replay.model.ReplayEvent
import `fun`.abbas.session_replay_player.replay.model.ReplayNodeRef
import `fun`.abbas.session_replay_player.replay.model.ReplayState
import `fun`.abbas.session_replay_player.replay.model.findNode
import `fun`.abbas.session_replay_player.replay.resource.ReplayPlaceholders
import `fun`.abbas.session_replay_player.replay.resource.ResourceLoadState
import kotlin.math.roundToInt
@Composable
fun ReplayCanvas(
    state: PlayerUiState,
    modifier: Modifier = Modifier,
    onSelectAtSource: (Double, Double) -> Unit = { _, _ -> },
) {
    val ready = state.loadState as? PlayerLoadState.Ready
    val replayState = state.currentState
    val textMeasurer = rememberTextMeasurer()

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF1E1E1E))
            .testTag(PlayerUiTags.CANVAS),
    ) {
        if (ready == null || replayState == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = when (val load = state.loadState) {
                        is PlayerLoadState.Loading -> "Loading…"
                        is PlayerLoadState.Failed -> load.message
                        else -> "Open a .replay file to begin"
                    },
                    color = Color(0xFFCCCCCC),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            return@BoxWithConstraints
        }

        val viewportW = constraints.maxWidth.toFloat()
        val viewportH = constraints.maxHeight.toFloat()
        val sourceWidth = replayState.renderViewportWidth ?: ready.screenWidthPx
        val sourceHeight = replayState.renderViewportHeight ?: ready.screenHeightPx
        val mapper = remember(sourceWidth, sourceHeight, viewportW, viewportH) {
            ReplayCoordinateMapper(
                sourceWidth = sourceWidth.toFloat(),
                sourceHeight = sourceHeight.toFloat(),
                viewportWidth = viewportW,
                viewportHeight = viewportH,
            )
        }

        val overlayEvents = remember(replayState.visibleEvents, state.positionMs, state.showEvents) {
            if (state.showEvents) {
                EventWindow.filterVisible(replayState.visibleEvents, state.positionMs)
            } else {
                emptyList()
            }
        }

        val imageBitmaps = remember(state.resourceStates) {
            state.resourceStates.mapValues { (_, loadState) ->
                when (loadState) {
                    is ResourceLoadState.Ready -> loadState.image.toComposeImageBitmap()
                    is ResourceLoadState.Failed -> ReplayPlaceholders.FAILED.toComposeImageBitmap()
                    else -> null
                }
            }
        }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(mapper, sourceWidth, sourceHeight) {
                    detectTapGestures { offset ->
                        val source = mapper.sourcePosition(offset)
                        onSelectAtSource(source.x, source.y)
                    }
                },
        ) {
            drawRect(
                color = Color.White,
                topLeft = Offset(mapper.offsetX, mapper.offsetY),
                size = Size(mapper.contentWidth, mapper.contentHeight),
            )

            if (state.showScreenshotBase) {
                val shotId = replayState.screenshotResourceId
                val shotBitmap = shotId?.let { imageBitmaps[it] }
                if (shotBitmap != null) {
                    drawImage(
                        image = shotBitmap,
                        dstOffset = IntOffset(
                            mapper.offsetX.roundToInt(),
                            mapper.offsetY.roundToInt(),
                        ),
                        dstSize = IntSize(
                            mapper.contentWidth.roundToInt(),
                            mapper.contentHeight.roundToInt(),
                        ),
                        filterQuality = FilterQuality.Low,
                    )
                } else if (shotId != null) {
                    drawRect(
                        color = Color(0xFF37474F),
                        topLeft = Offset(mapper.offsetX, mapper.offsetY),
                        size = Size(mapper.contentWidth, mapper.contentHeight),
                    )
                }
            }

            if (state.showStructuredOverlay) {
                if (replayState.windows.isEmpty()) {
                    drawNodeTree(
                        replayState = replayState,
                        mapper = mapper,
                        showBounds = state.showBounds,
                        useAppBackgroundColor = state.useAppBackgroundColor,
                        selectedNode = state.selectedNode,
                        textMeasurer = textMeasurer,
                        imageBitmaps = imageBitmaps,
                    )
                } else {
                    replayState.windows.asSequence().filter { it.visible }.sortedBy { it.zIndex }.forEach { window ->
                        if (window.dimAmount > 0.0) drawRect(Color.Black.copy(alpha = window.dimAmount.toFloat()))
                        val roots = window.nodes.filter { it.parentId == null }.map { it.id }
                        drawNodeTree(
                            replayState = ReplayState(
                                replayState.timestampMs,
                                window.name,
                                window.nodes.associateBy { it.id },
                                roots,
                                replayState.visibleEvents,
                                null,
                            ),
                            mapper = mapper,
                            showBounds = state.showBounds,
                            useAppBackgroundColor = state.useAppBackgroundColor,
                            selectedNode = state.selectedNode?.takeIf { it.windowId == window.id },
                            windowId = window.id,
                            textMeasurer = textMeasurer,
                            imageBitmaps = imageBitmaps,
                        )
                    }
                }
            } else if (state.showBounds || state.selectedNode != null) {
                // Bounds-only / selection highlight when structured overlay is hidden.
                if (replayState.windows.isEmpty()) {
                    drawNodeTree(
                        replayState = replayState,
                        mapper = mapper,
                        showBounds = state.showBounds,
                        useAppBackgroundColor = state.useAppBackgroundColor,
                        selectedNode = state.selectedNode,
                        textMeasurer = textMeasurer,
                        imageBitmaps = emptyMap(),
                        boundsOnly = true,
                    )
                } else {
                    replayState.windows.asSequence().filter { it.visible }.sortedBy { it.zIndex }.forEach { window ->
                        val roots = window.nodes.filter { it.parentId == null }.map { it.id }
                        drawNodeTree(
                            replayState = ReplayState(
                                replayState.timestampMs,
                                window.name,
                                window.nodes.associateBy { it.id },
                                roots,
                                emptyList(),
                                null,
                            ),
                            mapper = mapper,
                            showBounds = state.showBounds,
                            useAppBackgroundColor = state.useAppBackgroundColor,
                            selectedNode = state.selectedNode?.takeIf { it.windowId == window.id },
                            windowId = window.id,
                            textMeasurer = textMeasurer,
                            imageBitmaps = emptyMap(),
                            boundsOnly = true,
                        )
                    }
                }
            }

            if (state.showEvents) {
                drawEventOverlay(overlayEvents, mapper)
            }

            if (state.showBounds) {
                state.unreachableNodeRefs.forEach { ref ->
                    val node = replayState.findNode(ref) ?: return@forEach
                    val rect = mapper.mapRect(node)
                    drawRect(
                        color = Color(0x66FF0000),
                        topLeft = Offset(rect.left, rect.top),
                        size = Size(rect.width, rect.height),
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawNodeTree(
    replayState: ReplayState,
    mapper: ReplayCoordinateMapper,
    showBounds: Boolean,
    useAppBackgroundColor: Boolean,
    selectedNode: ReplayNodeRef?,
    textMeasurer: TextMeasurer,
    imageBitmaps: Map<String, androidx.compose.ui.graphics.ImageBitmap?>,
    boundsOnly: Boolean = false,
    windowId: String? = null,
) {
    val visited = HashSet<Long>()
    val selectedNodeId = selectedNode
        ?.takeIf { it.windowId == windowId }
        ?.nodeId

    fun drawNode(
        id: Long,
        depth: Int,
        ancestorAlpha: Float,
        clipLeft: Float,
        clipTop: Float,
        clipRight: Float,
        clipBottom: Float,
    ) {
        if (depth > MAX_DRAW_DEPTH) return
        if (!visited.add(id)) return
        val node = replayState.nodes[id] ?: return
        if (!node.visibility.equals("visible", ignoreCase = true)) return

        val effectiveAlpha = (ancestorAlpha * node.alpha.toFloat()).coerceIn(0f, 1f)
        if (effectiveAlpha <= 0f) return

        val rect = mapper.mapRect(node)
        val left = maxOf(rect.left, clipLeft)
        val top = maxOf(rect.top, clipTop)
        val right = minOf(rect.right, clipRight)
        val bottom = minOf(rect.bottom, clipBottom)
        if (right <= left || bottom <= top) return

        clipRect(left = left, top = top, right = right, bottom = bottom) {
            if (!boundsOnly) {
                node.backgroundColorArgb?.takeIf { useAppBackgroundColor }?.let { argb ->
                    val color = Color(argb.toInt())
                    drawRect(
                        color = color.copy(alpha = color.alpha * effectiveAlpha),
                        topLeft = Offset(rect.left, rect.top),
                        size = Size(rect.width, rect.height),
                    )
                }
                when (node.type.lowercase()) {
                    // Structural hosts: recurse only; optional backgroundColorArgb above.
                    "container", "recyclerView", "view" -> Unit
                    "button" -> {
                        drawRect(
                            color = Color(0xFF90CAF9).copy(alpha = effectiveAlpha),
                            topLeft = Offset(rect.left, rect.top),
                            size = Size(rect.width, rect.height),
                        )
                        node.text?.let { label ->
                            drawNodeText(
                                label,
                                rect,
                                Color.Black.copy(alpha = effectiveAlpha),
                                textMeasurer,
                            )
                        }
                    }
                    "text" -> {
                        node.text?.let { label ->
                            drawNodeText(
                                label,
                                rect,
                                Color.Black.copy(alpha = effectiveAlpha),
                                textMeasurer,
                            )
                        }
                    }
                    "editText" -> {
                        drawRect(
                            color = Color(0xFFE3F2FD).copy(alpha = effectiveAlpha * 0.55f),
                            topLeft = Offset(rect.left, rect.top),
                            size = Size(rect.width, rect.height),
                        )
                        drawRect(
                            color = Color(0xFF90CAF9).copy(alpha = effectiveAlpha),
                            topLeft = Offset(rect.left, rect.top),
                            size = Size(rect.width, rect.height),
                            style = Stroke(width = 1f),
                        )
                        node.text?.let { label ->
                            drawNodeText(
                                label,
                                rect,
                                Color(0xFF1565C0).copy(alpha = effectiveAlpha),
                                textMeasurer,
                            )
                        }
                    }
                    "image" -> {
                        val bitmap = node.resourceId?.let { imageBitmaps[it] }
                        if (bitmap != null) {
                            drawImage(
                                image = bitmap,
                                dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                                dstSize = IntSize(
                                    rect.width.roundToInt().coerceAtLeast(1),
                                    rect.height.roundToInt().coerceAtLeast(1),
                                ),
                                alpha = effectiveAlpha,
                                filterQuality = FilterQuality.Low,
                            )
                        } else {
                            drawRect(
                                color = Color(0xFFCE93D8).copy(alpha = effectiveAlpha * 0.5f),
                                topLeft = Offset(rect.left, rect.top),
                                size = Size(rect.width, rect.height),
                            )
                            drawRect(
                                color = Color(0xFF8E24AA).copy(alpha = effectiveAlpha),
                                topLeft = Offset(rect.left, rect.top),
                                size = Size(rect.width, rect.height),
                                style = Stroke(
                                    width = 1.5f,
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
                                ),
                            )
                            drawNodeText(
                                if (node.resourceId != null) "img…" else "image",
                                rect,
                                Color(0xFF4A148C).copy(alpha = effectiveAlpha),
                                textMeasurer,
                            )
                        }
                    }
                    "blocked" -> {
                        drawBlockedPlaceholder(rect, effectiveAlpha, textMeasurer)
                    }
                    else -> Unit
                }
            }

            if (showBounds || node.id == selectedNodeId) {
                val isSelected = node.id == selectedNodeId
                val boundColor =
                    if (isSelected) Color(0xFF00E5FF) else Color(0xFF4CAF50)
                if (isSelected) {
                    drawRect(
                        color = Color(0x3300E5FF),
                        topLeft = Offset(rect.left, rect.top),
                        size = Size(rect.width, rect.height),
                    )
                }
                drawRect(
                    color = boundColor.copy(alpha = 0.9f * effectiveAlpha),
                    topLeft = Offset(rect.left, rect.top),
                    size = Size(rect.width, rect.height),
                    style = Stroke(width = if (isSelected) 2.5f else 1f),
                )
                if (showBounds || isSelected) {
                    val labelType =
                        if (node.type.equals("blocked", ignoreCase = true)) "blocked" else node.type
                    drawNodeText(
                        "#${node.id} $labelType",
                        rect,
                        boundColor.copy(alpha = effectiveAlpha),
                        textMeasurer,
                        yOffset = -14f,
                    )
                }
            }

            node.children.forEach { childId ->
                drawNode(
                    id = childId,
                    depth = depth + 1,
                    ancestorAlpha = effectiveAlpha,
                    clipLeft = left,
                    clipTop = top,
                    clipRight = right,
                    clipBottom = bottom,
                )
            }
        }
    }

    replayState.rootIds.forEach { rootId ->
        drawNode(
            id = rootId,
            depth = 0,
            ancestorAlpha = 1f,
            clipLeft = Float.NEGATIVE_INFINITY,
            clipTop = Float.NEGATIVE_INFINITY,
            clipRight = Float.POSITIVE_INFINITY,
            clipBottom = Float.POSITIVE_INFINITY,
        )
    }
}

private const val MAX_DRAW_DEPTH = 256

private fun DrawScope.drawBlockedPlaceholder(
    rect: androidx.compose.ui.geometry.Rect,
    effectiveAlpha: Float,
    textMeasurer: TextMeasurer,
) {
    drawRect(
        color = Color(0xFF546E7A).copy(alpha = effectiveAlpha * 0.85f),
        topLeft = Offset(rect.left, rect.top),
        size = Size(rect.width, rect.height),
    )
    clipRect(left = rect.left, top = rect.top, right = rect.right, bottom = rect.bottom) {
        val hatch = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
        val step = 14f
        var x = rect.left - rect.height
        while (x < rect.right) {
            drawLine(
                color = Color(0xFF37474F).copy(alpha = effectiveAlpha * 0.7f),
                start = Offset(x, rect.bottom),
                end = Offset(x + rect.height, rect.top),
                strokeWidth = 1.5f,
                pathEffect = hatch,
            )
            x += step
        }
    }
    drawRect(
        color = Color(0xFF263238).copy(alpha = effectiveAlpha),
        topLeft = Offset(rect.left, rect.top),
        size = Size(rect.width, rect.height),
        style = Stroke(width = 1.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))),
    )
    drawNodeText(
        "Blocked",
        rect,
        Color(0xFFECEFF1).copy(alpha = effectiveAlpha),
        textMeasurer,
    )
}

private fun DrawScope.drawNodeText(
    text: String,
    rect: androidx.compose.ui.geometry.Rect,
    color: Color,
    textMeasurer: TextMeasurer,
    yOffset: Float = 2f,
) {
    val layout = textMeasurer.measure(
        text = text,
        style = TextStyle(color = color, fontSize = 12.sp),
    )
    drawText(
        textLayoutResult = layout,
        topLeft = Offset(rect.left + 4f, rect.top + yOffset),
    )
}

private fun DrawScope.drawEventOverlay(
    events: List<ReplayEvent>,
    mapper: ReplayCoordinateMapper,
) {
    events.forEach { event ->
        when (event.type.lowercase()) {
            "click" -> {
                val point = event.sourcePointOrNull() ?: return@forEach
                val mapped = mapper.mapPoint(point.x, point.y)
                drawCircle(color = Color(0x55FF5722), radius = 28f, center = mapped)
                drawCircle(color = Color(0xFFFF5722), radius = 8f, center = mapped)
            }
            "touchdown", "touch_down", "touchup", "touch_up" -> {
                val point = event.sourcePointOrNull() ?: return@forEach
                val mapped = mapper.mapPoint(point.x, point.y)
                val color =
                    if (event.type.contains("down", ignoreCase = true)) Color(0xFF2196F3)
                    else Color(0xFF4CAF50)
                drawCircle(color = color.copy(alpha = 0.85f), radius = 6f, center = mapped)
            }
            "scroll" -> {
                val point = event.sourcePointOrNull() ?: return@forEach
                val delta = event.scrollDeltaOrNull()
                val start = mapper.mapPoint(point.x, point.y)
                val end = if (delta != null) {
                    mapper.mapPoint(point.x + delta.x, point.y + delta.y)
                } else {
                    Offset(start.x, start.y - 40f)
                }
                drawLine(color = Color(0xFFFFC107), start = start, end = end, strokeWidth = 3f)
                drawCircle(color = Color(0xFFFFC107), radius = 5f, center = end)
            }
        }
    }
}
