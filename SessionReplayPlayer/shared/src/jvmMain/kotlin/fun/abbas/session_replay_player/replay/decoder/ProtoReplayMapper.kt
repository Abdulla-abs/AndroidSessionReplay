package `fun`.abbas.session_replay_player.replay.decoder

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
import `fun`.abbas.replay.protocol.v1.ScreenshotFrame as ProtoScreenshotFrame
import `fun`.abbas.replay.protocol.v1.SetChildren as ProtoSetChildren
import `fun`.abbas.replay.protocol.v1.SetRootIds as ProtoSetRootIds
import `fun`.abbas.replay.protocol.v1.UpdateNode as ProtoUpdateNode
import `fun`.abbas.replay.protocol.v1.WindowDiffFrame as ProtoWindowDiffFrame
import `fun`.abbas.session_replay_player.replay.model.AddNode
import `fun`.abbas.session_replay_player.replay.model.DiffFrame
import `fun`.abbas.session_replay_player.replay.model.DiffOperation
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.NodeChanges
import `fun`.abbas.session_replay_player.replay.model.RemoveNode
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.model.ReplayEvent
import `fun`.abbas.session_replay_player.replay.model.ReplayFrame
import `fun`.abbas.session_replay_player.replay.model.ReplayHeader
import `fun`.abbas.session_replay_player.replay.model.ReplayNode
import `fun`.abbas.session_replay_player.replay.model.ReplayResource
import `fun`.abbas.session_replay_player.replay.model.ReplayWindowSnapshot
import `fun`.abbas.session_replay_player.replay.model.ScreenshotFrame
import `fun`.abbas.session_replay_player.replay.model.SetChildren
import `fun`.abbas.session_replay_player.replay.model.SetRootIds
import `fun`.abbas.session_replay_player.replay.model.UnknownDiffOperation
import `fun`.abbas.session_replay_player.replay.model.UpdateNode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.serializer

/**
 * Bidirectional mapping between Player Format v1 [ReplayDocument] and ASRP protobuf payloads.
 * Framing stays in protocol [fun.abbas.replay.protocol.ProtoChunkWriter] /
 * [fun.abbas.replay.protocol.ProtoChunkReader].
 */
internal object ProtoReplayMapper {
    val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = false
    }

    fun chunkTypeFor(frame: ReplayFrame): ChunkType =
        when (frame) {
            is FullSnapshotFrame -> ChunkType.FULL_SNAPSHOT
            is `fun`.abbas.session_replay_player.replay.model.SceneSnapshotFrame -> ChunkType.SCENE_SNAPSHOT
            is DiffFrame -> ChunkType.DIFF_FRAME
            is ScreenshotFrame -> ChunkType.SCREENSHOT_FRAME
            is `fun`.abbas.session_replay_player.replay.model.WindowDiffFrame -> ChunkType.DIFF_FRAME
        }
}

internal fun ReplayHeader.toProto(runId: String = ""): ReplayContainerHeader =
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

internal fun ReplayContainerHeader.toModel(): ReplayHeader =
    ReplayHeader(
        createdAtMs = createdAtMs,
        screenWidthPx = screenWidthPx,
        screenHeightPx = screenHeightPx,
        density = density,
        orientation = orientation,
        recorderVersion = recorderVersion,
    )

internal fun ReplayFrame.toProto(): ReplayFramePayload {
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
        is DiffFrame -> {
            builder.setDiff(
                ProtoDiffFrame.newBuilder()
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
        is `fun`.abbas.session_replay_player.replay.model.WindowDiffFrame -> {
            builder.setWindowDiff(
                ProtoWindowDiffFrame.newBuilder().setWindowId(windowId)
                    .addAllOperations(operations.map { it.toProto() }).build(),
            )
        }
        is `fun`.abbas.session_replay_player.replay.model.SceneSnapshotFrame -> {
            builder.setScene(
                `fun`.abbas.replay.protocol.v1.SceneFrame.newBuilder()
                    .addAllWindows(windows.map { it.toProtoWindow() })
                    .build(),
            )
        }
    }
    return builder.build()
}

private fun ReplayWindowSnapshot.toProtoWindow(): `fun`.abbas.replay.protocol.v1.WindowSnapshot =
    `fun`.abbas.replay.protocol.v1.WindowSnapshot.newBuilder()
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

private fun `fun`.abbas.replay.protocol.v1.WindowSnapshot.toModelWindow(): ReplayWindowSnapshot =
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

internal fun ReplayFramePayload.toModel(): ReplayFrame =
    when (kindCase) {
        ReplayFramePayload.KindCase.FULL -> FullSnapshotFrame(
            timestampMs = timestampMs,
            screenId = if (hasScreenId()) screenId else null,
            windowId = if (hasWindowId()) windowId else null,
            nodes = full.nodesList.map { it.toModel() },
        )
        ReplayFramePayload.KindCase.DIFF -> DiffFrame(
            timestampMs = timestampMs,
            operations = diff.operationsList.map { it.toModel() },
        )
        ReplayFramePayload.KindCase.SCREENSHOT -> ScreenshotFrame(
            timestampMs = timestampMs,
            resourceId = screenshot.resourceId,
            sourceWidthPx = screenshot.sourceWidthPx,
            sourceHeightPx = screenshot.sourceHeightPx,
        )
        ReplayFramePayload.KindCase.SCENE -> `fun`.abbas.session_replay_player.replay.model.SceneSnapshotFrame(
            timestampMs = timestampMs,
            windows = scene.windowsList.map { it.toModelWindow() },
        )
        ReplayFramePayload.KindCase.WINDOW_DIFF -> `fun`.abbas.session_replay_player.replay.model.WindowDiffFrame(
            timestampMs = timestampMs,
            windowId = windowDiff.windowId,
            operations = windowDiff.operationsList.map { it.toModel() },
        )
        ReplayFramePayload.KindCase.KIND_NOT_SET, null ->
            error("ReplayFramePayload.kind is not set")
    }

internal fun ReplayNode.toProto(): ProtoReplayNode {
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

internal fun ProtoReplayNode.toModel(): ReplayNode =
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

internal fun DiffOperation.toProto(): ProtoDiffOperation {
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

internal fun ProtoDiffOperation.toModel(): DiffOperation =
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
        // Forward-compatible: unknown oneof arms surface as UnknownDiffOperation
        // (same resilience as JSON DiffOperationSerializer).
        ProtoDiffOperation.OpCase.OP_NOT_SET, null -> UnknownDiffOperation("unknown")
    }

internal fun NodeChanges.toProto(): ProtoNodeChanges {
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

internal fun ProtoNodeChanges.toModel(): NodeChanges =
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

internal fun ReplayEvent.toProto(): ReplayEventPayload {
    val builder = ReplayEventPayload.newBuilder()
        .setType(type)
        .setTimestampMs(timestampMs)
    payload?.let {
        builder.setPayloadJson(
            ProtoReplayMapper.json.encodeToString(serializer<JsonElement>(), it),
        )
    }
    return builder.build()
}

internal fun ReplayEventPayload.toModel(): ReplayEvent =
    ReplayEvent(
        type = type,
        timestampMs = timestampMs,
        payload = if (hasPayloadJson()) {
            ProtoReplayMapper.json.parseToJsonElement(payloadJson)
        } else {
            null
        },
    )

internal fun ReplayResource.toProto(): ReplayResourcePayload {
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

internal fun ReplayResourcePayload.toModel(): ReplayResource =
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
