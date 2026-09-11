package `fun`.abbas.replay.recorder.writer.protobuf

import `fun`.abbas.replay.protocol.ProtocolConstants
import `fun`.abbas.replay.protocol.v1.AddNode as ProtoAddNode
import `fun`.abbas.replay.protocol.v1.ChunkType
import `fun`.abbas.replay.protocol.v1.DiffFrame as ProtoDiffFrame
import `fun`.abbas.replay.protocol.v1.DiffOperation as ProtoDiffOperation
import `fun`.abbas.replay.protocol.v1.FullFrame
import `fun`.abbas.replay.protocol.v1.NodeChanges as ProtoNodeChanges
import `fun`.abbas.replay.protocol.v1.RemoveNode as ProtoRemoveNode
import `fun`.abbas.replay.protocol.v1.ReplayContainerHeader
import `fun`.abbas.replay.protocol.v1.ReplayEventPayload
import `fun`.abbas.replay.protocol.v1.ReplayFramePayload
import `fun`.abbas.replay.protocol.v1.ReplayNode as ProtoReplayNode
import `fun`.abbas.replay.protocol.v1.ReplayResourcePayload
import `fun`.abbas.replay.protocol.v1.SceneFrame as ProtoSceneFrame
import `fun`.abbas.replay.protocol.v1.ScreenshotFrame as ProtoScreenshotFrame
import `fun`.abbas.replay.protocol.v1.SetChildren as ProtoSetChildren
import `fun`.abbas.replay.protocol.v1.SetRootIds as ProtoSetRootIds
import `fun`.abbas.replay.protocol.v1.UpdateNode as ProtoUpdateNode
import `fun`.abbas.replay.protocol.v1.WindowDiffFrame as ProtoWindowDiffFrame
import `fun`.abbas.replay.protocol.v1.WindowSnapshot as ProtoWindowSnapshot
import `fun`.abbas.replay.recorder.writer.ReplayJson
import `fun`.abbas.replay.recorder.writer.ReplayWriterValidator
import `fun`.abbas.replay.recorder.writer.model.AddNode
import `fun`.abbas.replay.recorder.writer.model.DiffOperation
import `fun`.abbas.replay.recorder.writer.model.DiffSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.NodeChanges
import `fun`.abbas.replay.recorder.writer.model.RemoveNode
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import `fun`.abbas.replay.recorder.writer.model.ReplayWindowSnapshot
import `fun`.abbas.replay.recorder.writer.model.SceneSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ScreenshotFrame
import `fun`.abbas.replay.recorder.writer.model.SetChildren
import `fun`.abbas.replay.recorder.writer.model.SetRootIds
import `fun`.abbas.replay.recorder.writer.model.UnknownDiffOperation
import `fun`.abbas.replay.recorder.writer.model.UpdateNode
import `fun`.abbas.replay.recorder.writer.model.WindowDiffFrame
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.serializer
/**
 * Bidirectional mapping between Format v1 [ReplayDocument] models and protobuf payloads.
 * Framed file IO is handled by [ProtoFramedDocumentCodec] / protocol [fun.abbas.replay.protocol.ProtoChunkWriter].
 */
object ProtoDocumentMapper {

    data class ProtoDocumentParts(
        val header: ReplayContainerHeader,
        val frames: List<ReplayFramePayload>,
        val events: List<ReplayEventPayload>,
        val resources: List<ReplayResourcePayload>,
    )

    fun toProtoParts(
        document: ReplayDocument,
        runId: String = "",
    ): ProtoDocumentParts {
        require(document.format == ReplayWriterValidator.FORMAT) {
            "expected JSON format ${ReplayWriterValidator.FORMAT}, got ${document.format}"
        }
        require(
            document.version == ReplayWriterValidator.VERSION_V1 ||
                document.version == ReplayWriterValidator.VERSION_V2,
        ) {
            "expected JSON version ${ReplayWriterValidator.VERSION_V1} or " +
                "${ReplayWriterValidator.VERSION_V2}, got ${document.version}"
        }
        return ProtoDocumentParts(
            header = document.header.toProto(runId = runId),
            frames = document.frames.map { it.toProto() },
            events = document.events.map { it.toProto() },
            resources = document.resources.map { it.toProto() },
        )
    }

    fun toReplayDocument(parts: ProtoDocumentParts): ReplayDocument {
        require(parts.header.getFormat() == ProtocolConstants.FORMAT) {
            "expected protobuf format ${ProtocolConstants.FORMAT}, got ${parts.header.getFormat()}"
        }
        require(parts.header.getVersion() == ProtocolConstants.VERSION) {
            "expected protobuf version ${ProtocolConstants.VERSION}, got ${parts.header.getVersion()}"
        }
        val frames = parts.frames.map { it.toModel() }
        return ReplayDocument(
            format = ReplayWriterValidator.FORMAT,
            version = ReplayWriterValidator.VERSION,
            header = parts.header.toModel(),
            frames = frames,
            events = parts.events.map { it.toModel() },
            resources = parts.resources.map { it.toModel() },
        )
    }

    fun chunkTypeFor(frame: ReplayFrame): ChunkType = when (frame) {
        is FullSnapshotFrame -> ChunkType.FULL_SNAPSHOT
        is SceneSnapshotFrame -> ChunkType.SCENE_SNAPSHOT
        is DiffSnapshotFrame -> ChunkType.DIFF_FRAME
        is WindowDiffFrame -> ChunkType.DIFF_FRAME
        is ScreenshotFrame -> ChunkType.SCREENSHOT_FRAME
    }
}

fun ReplayHeader.toProto(runId: String = ""): ReplayContainerHeader =
    ReplayContainerHeader.newBuilder()
        .setFormat(ProtocolConstants.FORMAT)
        .setVersion(ProtocolConstants.VERSION)
        .setCreatedAtMs(createdAtMs)
        .setScreenWidthPx(screenWidthPx)
        .setScreenHeightPx(screenHeightPx)
        .setDensity(density)
        .setOrientation(orientation)
        .setRecorderVersion(recorderVersion)
        .setRunId(runId)
        .setContainerVersion(ProtocolConstants.CONTAINER_VERSION)
        .setProtocolVersion(ProtocolConstants.PROTOCOL_VERSION)
        .build()

fun ReplayContainerHeader.toModel(): ReplayHeader =
    ReplayHeader(
        createdAtMs = createdAtMs,
        screenWidthPx = screenWidthPx,
        screenHeightPx = screenHeightPx,
        density = density,
        orientation = orientation,
        recorderVersion = recorderVersion,
    )

fun ReplayFrame.toProto(): ReplayFramePayload {
    val builder = ReplayFramePayload.newBuilder().setTimestampMs(timestampMs)
    when (this) {
        is FullSnapshotFrame -> {
            screenId?.let { builder.setScreenId(it) }
            windowId?.let { builder.setWindowId(it) }
            builder.setFull(
                FullFrame.newBuilder()
                    .addAllNodes(nodes.map { it.toProto() })
                    .build(),
            )
        }
        is DiffSnapshotFrame -> {
            builder.setDiff(
                ProtoDiffFrame.newBuilder()
                    .addAllOperations(operations.map { it.toProto() })
                    .build(),
            )
        }
        is WindowDiffFrame -> {
            builder.setWindowDiff(
                ProtoWindowDiffFrame.newBuilder()
                    .setWindowId(windowId)
                    .addAllOperations(operations.map { it.toProto() })
                    .build(),
            )
        }
        is ScreenshotFrame -> {
            builder.setScreenshot(
                ProtoScreenshotFrame.newBuilder()
                    .setResourceId(resourceId)
                    .setSourceWidthPx(sourceWidthPx)
                    .setSourceHeightPx(sourceHeightPx)
                    .build(),
            )
        }
        is SceneSnapshotFrame -> {
            builder.setScene(
                ProtoSceneFrame.newBuilder()
                    .addAllWindows(windows.map { it.toProto() })
                    .build(),
            )
        }
    }
    return builder.build()
}

fun ReplayFramePayload.toModel(): ReplayFrame {
    return when (kindCase) {
        ReplayFramePayload.KindCase.FULL -> FullSnapshotFrame(
            timestampMs = timestampMs,
            screenId = if (hasScreenId()) screenId else null,
            windowId = if (hasWindowId()) windowId else null,
            nodes = full.nodesList.map { it.toModel() },
        )
        ReplayFramePayload.KindCase.DIFF -> DiffSnapshotFrame(
            timestampMs = timestampMs,
            operations = diff.operationsList.map { it.toModel() },
        )
        ReplayFramePayload.KindCase.SCREENSHOT -> ScreenshotFrame(
            timestampMs = timestampMs,
            resourceId = screenshot.resourceId,
            sourceWidthPx = screenshot.sourceWidthPx,
            sourceHeightPx = screenshot.sourceHeightPx,
        )
        ReplayFramePayload.KindCase.SCENE -> SceneSnapshotFrame(
            timestampMs = timestampMs,
            windows = scene.windowsList.map { it.toModel() },
        )
        ReplayFramePayload.KindCase.WINDOW_DIFF -> WindowDiffFrame(
            timestampMs = timestampMs,
            windowId = windowDiff.windowId,
            operations = windowDiff.operationsList.map { it.toModel() },
        )
        ReplayFramePayload.KindCase.KIND_NOT_SET, null ->
            error("ReplayFramePayload.kind is not set")
    }
}

fun ReplayWindowSnapshot.toProto(): ProtoWindowSnapshot =
    ProtoWindowSnapshot.newBuilder()
        .setId(id)
        .setName(name)
        .setWindowType(windowType)
        .setZIndex(zIndex)
        .setVisible(visible)
        .setLeft(left)
        .setTop(top)
        .setRight(right)
        .setBottom(bottom)
        .setDimAmount(dimAmount)
        .addAllNodes(nodes.map { it.toProto() })
        .build()

fun ProtoWindowSnapshot.toModel(): ReplayWindowSnapshot =
    ReplayWindowSnapshot(
        id = id,
        name = name.ifEmpty { id },
        windowType = windowType.ifEmpty { "other" },
        zIndex = zIndex,
        visible = visible,
        left = left,
        top = top,
        right = right,
        bottom = bottom,
        dimAmount = dimAmount,
        nodes = nodesList.map { it.toModel() },
    )

fun ReplayNode.toProto(): ProtoReplayNode {
    val builder = ProtoReplayNode.newBuilder()
        .setId(id)
        .setType(type)
        .setLeft(left)
        .setTop(top)
        .setRight(right)
        .setBottom(bottom)
        .setVisibility(visibility)
        .setAlpha(alpha)
        .addAllChildren(children)
    parentId?.let { builder.setParentId(it) }
    text?.let { builder.setText(it) }
    resourceId?.let { builder.setResourceId(it) }
    return builder.build()
}

fun ProtoReplayNode.toModel(): ReplayNode =
    ReplayNode(
        id = id,
        parentId = if (hasParentId()) parentId else null,
        type = type,
        left = left,
        top = top,
        right = right,
        bottom = bottom,
        visibility = visibility,
        alpha = alpha,
        text = if (hasText()) text else null,
        children = childrenList,
        resourceId = if (hasResourceId()) resourceId else null,
    )

fun DiffOperation.toProto(): ProtoDiffOperation {
    val builder = ProtoDiffOperation.newBuilder()
    when (this) {
        is AddNode -> builder.setAdd(ProtoAddNode.newBuilder().setNode(node.toProto()))
        is RemoveNode -> builder.setRemove(ProtoRemoveNode.newBuilder().setNodeId(nodeId))
        is UpdateNode -> builder.setUpdate(
            ProtoUpdateNode.newBuilder()
                .setNodeId(nodeId)
                .setChanges(changes.toProto()),
        )
        is SetChildren -> builder.setSetChildren(
            ProtoSetChildren.newBuilder()
                .setNodeId(nodeId)
                .addAllChildren(children),
        )
        is SetRootIds -> builder.setSetRootIds(
            ProtoSetRootIds.newBuilder().addAllRootIds(rootIds),
        )
        is UnknownDiffOperation ->
            error("cannot encode unknown Diff op '$rawType' to protobuf")
    }
    return builder.build()
}

fun ProtoDiffOperation.toModel(): DiffOperation =
    when (opCase) {
        ProtoDiffOperation.OpCase.ADD -> AddNode(node = add.node.toModel())
        ProtoDiffOperation.OpCase.REMOVE -> RemoveNode(nodeId = remove.nodeId)
        ProtoDiffOperation.OpCase.UPDATE -> UpdateNode(
            nodeId = update.nodeId,
            changes = update.changes.toModel(),
        )
        ProtoDiffOperation.OpCase.SET_CHILDREN -> SetChildren(
            nodeId = setChildren.nodeId,
            children = setChildren.childrenList,
        )
        ProtoDiffOperation.OpCase.SET_ROOT_IDS -> SetRootIds(
            rootIds = setRootIds.rootIdsList,
        )
        ProtoDiffOperation.OpCase.OP_NOT_SET, null ->
            error("DiffOperation.op is not set")
    }

fun NodeChanges.toProto(): ProtoNodeChanges {
    val builder = ProtoNodeChanges.newBuilder()
        .setClearParentId(clearParentId)
        .setClearText(clearText)
        .setClearResourceId(clearResourceId)
    parentId?.let { builder.setParentId(it) }
    type?.let { builder.setType(it) }
    left?.let { builder.setLeft(it) }
    top?.let { builder.setTop(it) }
    right?.let { builder.setRight(it) }
    bottom?.let { builder.setBottom(it) }
    visibility?.let { builder.setVisibility(it) }
    alpha?.let { builder.setAlpha(it) }
    text?.let { builder.setText(it) }
    resourceId?.let { builder.setResourceId(it) }
    if (children != null) {
        builder.setHasChildren(true).addAllChildren(children)
    }
    return builder.build()
}

fun ProtoNodeChanges.toModel(): NodeChanges =
    NodeChanges(
        parentId = if (hasParentId()) parentId else null,
        type = if (hasType()) type else null,
        left = if (hasLeft()) left else null,
        top = if (hasTop()) top else null,
        right = if (hasRight()) right else null,
        bottom = if (hasBottom()) bottom else null,
        visibility = if (hasVisibility()) visibility else null,
        alpha = if (hasAlpha()) alpha else null,
        text = if (hasText()) text else null,
        children = if (hasChildren) childrenList else null,
        resourceId = if (hasResourceId()) resourceId else null,
        clearParentId = clearParentId,
        clearText = clearText,
        clearResourceId = clearResourceId,
    )

fun ReplayEvent.toProto(): ReplayEventPayload {
    val builder = ReplayEventPayload.newBuilder()
        .setType(type)
        .setTimestampMs(timestampMs)
    payload?.let {
        builder.setPayloadJson(ReplayJson.format.encodeToString(serializer<JsonElement>(), it))
    }
    return builder.build()
}

fun ReplayEventPayload.toModel(): ReplayEvent =
    ReplayEvent(
        type = type,
        timestampMs = timestampMs,
        payload = if (hasPayloadJson()) {
            ReplayJson.format.parseToJsonElement(payloadJson)
        } else {
            null
        },
    )

fun ReplayResource.toProto(): ReplayResourcePayload {
    val builder = ReplayResourcePayload.newBuilder()
        .setId(id)
        .setType(type)
        .setMimeType(mimeType)
        .setWidth(width)
        .setHeight(height)
        .setByteSize(byteSize)
    sha256?.let { builder.setSha256(it) }
    data?.let { builder.setData(it) }
    return builder.build()
}

fun ReplayResourcePayload.toModel(): ReplayResource =
    ReplayResource(
        id = id,
        type = type,
        mimeType = mimeType,
        width = width,
        height = height,
        byteSize = byteSize,
        sha256 = if (hasSha256()) sha256 else null,
        data = if (hasData()) data else null,
    )
