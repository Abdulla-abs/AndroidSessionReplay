package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.api.RecorderError
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Streaming Replay Format integrity checker (accepts JSON Format v1 and v2).
 *
 * Scans staged JSON sequentially without retaining the full document, JSON string,
 * or complete [fun.abbas.replay.recorder.writer.model.ReplayDocument].
 */
class StreamingReplayIntegrityChecker(
    val maxFileBytes: Long,
    private val maxResources: Int = DEFAULT_MAX_RESOURCES,
    private val maxNodesPerFrame: Int = DEFAULT_MAX_NODES_PER_FRAME,
) {
    fun check(file: File): Result<IntegrityReport> {
        if (!file.exists() || !file.isFile) {
            return Result.failure(
                RecorderError.IntegrityFailed("file missing or not a regular file: ${file.name}"),
            )
        }
        if (!file.canRead()) {
            return Result.failure(
                RecorderError.IntegrityFailed("file not readable: ${file.name}"),
            )
        }
        val length = file.length()
        if (length <= 0L) {
            return Result.failure(
                RecorderError.IntegrityFailed("file is empty: ${file.name}"),
            )
        }
        if (length > maxFileBytes) {
            return Result.failure(
                RecorderError.IntegrityFailed(
                    "file exceeds maxFileBytes=$maxFileBytes: ${file.name}",
                ),
            )
        }

        return try {
            FileInputStream(file).use { fileIn ->
                check(fileIn, sourceLabel = file.name)
            }
        } catch (error: LimitExceededException) {
            Result.failure(
                RecorderError.IntegrityFailed(
                    "file exceeds maxFileBytes=$maxFileBytes: ${file.name}",
                    error,
                ),
            )
        } catch (error: Exception) {
            Result.failure(
                RecorderError.IntegrityFailed("failed to stream-check file: ${file.name}", error),
            )
        }
    }

    /**
     * Stream-validates Replay JSON from [input].
     * Does not close [input] — callers that wrap decrypting streams must drain after this returns.
     */
    fun check(input: InputStream): Result<IntegrityReport> = check(input, sourceLabel = "stream")

    private fun check(input: InputStream, sourceLabel: String): Result<IntegrityReport> {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            // Do not close [input]: encrypted finalize drains Cipher/GCM streams after validation.
            val digested = DigestInputStream(NonClosingInputStream(input), digest)
            val counted = CountingBoundInputStream(digested, maxFileBytes)
            val buffered = BufferedInputStream(counted, BUFFER_BYTES)
            Result.success(parseAndValidate(buffered, digest, counted))
        } catch (error: LimitExceededException) {
            Result.failure(
                RecorderError.IntegrityFailed(
                    "stream exceeds maxFileBytes=$maxFileBytes: $sourceLabel",
                    error,
                ),
            )
        } catch (error: IntegrityParseException) {
            val detail = error.message.orEmpty()
            val message = if (
                detail.contains("JSON", ignoreCase = true) ||
                detail.contains("Replay structure invalid")
            ) {
                detail
            } else {
                "file is not valid Replay JSON: $detail"
            }
            Result.failure(RecorderError.IntegrityFailed(message, error))
        } catch (error: JsonTokenException) {
            val detail = error.message.orEmpty()
            val message = if (detail.contains("UTF-8", ignoreCase = true)) {
                "file is not valid UTF-8: $sourceLabel: $detail"
            } else {
                "file is not valid Replay JSON: $sourceLabel: $detail"
            }
            Result.failure(RecorderError.IntegrityFailed(message, error))
        } catch (error: Exception) {
            Result.failure(
                RecorderError.IntegrityFailed("failed to stream-check: $sourceLabel", error),
            )
        }
    }

    private fun parseAndValidate(
        input: InputStream,
        digest: MessageDigest,
        counted: CountingBoundInputStream,
    ): IntegrityReport {
        val tokenizer = ReplayJsonTokenizer(input)
        val state = DocumentScanState()

        tokenizer.expect(JsonToken.BeginObject)
        var expectMember = true
        var empty = true
        while (true) {
            when (val token = tokenizer.nextToken()) {
                JsonToken.EndObject -> {
                    rejectTrailingComma(expectMember, empty, "top-level object")
                    break
                }
                JsonToken.Comma -> {
                    if (expectMember) fail("Unexpected comma in top-level object")
                    expectMember = true
                }
                is JsonToken.StringValue -> {
                    if (!expectMember) fail("Expected comma or end of top-level object")
                    tokenizer.expect(JsonToken.Colon)
                    readTopLevelField(tokenizer, state, token.value)
                    empty = false
                    expectMember = false
                }
                else -> throw JsonTokenException("Unexpected end of JSON or invalid token: $token")
            }
        }

        if (tokenizer.nextToken() !is JsonToken.EndDocument) {
            fail("file is not valid Replay JSON: trailing data after document")
        }

        finalizeDocument(state)

        val sha = digest.digest().joinToString("") { byte -> "%02x".format(byte) }

        return IntegrityReport(
            fileBytes = counted.bytesRead,
            fileSha256 = sha,
            frameCount = state.frames.frameCount,
            eventCount = state.events.count,
            resourceCount = state.resources.count,
            fullSnapshotCount = state.frames.fullSnapshotCount,
            durationMs = state.durationMs(),
        )
    }

    private fun readTopLevelField(
        tokenizer: ReplayJsonTokenizer,
        state: DocumentScanState,
        name: String,
    ) {
        when (name) {
            "format" -> {
                state.requireOnce("format")
                val value = tokenizer.expectString()
                if (value != ReplayWriterValidator.FORMAT) {
                    fail("Replay structure invalid: format must be ${ReplayWriterValidator.FORMAT}")
                }
                state.format = value
            }
            "version" -> {
                state.requireOnce("version")
                val raw = tokenizer.expectNumberRaw()
                val version = raw.toIntOrNull()
                    ?: fail(
                        "Replay structure invalid: version must be " +
                            "${ReplayWriterValidator.VERSION_V1} or ${ReplayWriterValidator.VERSION_V2}",
                    )
                if (version != ReplayWriterValidator.VERSION_V1 &&
                    version != ReplayWriterValidator.VERSION_V2
                ) {
                    fail(
                        "Replay structure invalid: version must be " +
                            "${ReplayWriterValidator.VERSION_V1} or ${ReplayWriterValidator.VERSION_V2}",
                    )
                }
                state.version = version
            }
            "header" -> {
                state.requireOnce("header")
                state.header = readHeader(tokenizer)
            }
            "frames" -> {
                state.requireOnce("frames")
                readFrames(tokenizer, state)
            }
            "events" -> {
                state.requireOnce("events")
                readEvents(tokenizer, state)
            }
            "resources" -> {
                state.requireOnce("resources")
                readResources(tokenizer, state)
            }
            else -> tokenizer.skipValue()
        }
    }

    private fun readHeader(tokenizer: ReplayJsonTokenizer): HeaderSummary {
        tokenizer.expect(JsonToken.BeginObject)
        var createdAtMs: Long? = null
        var screenWidthPx: Int? = null
        var screenHeightPx: Int? = null
        var density: Double? = null
        var orientation: String? = null
        var recorderVersion: String? = null
        val seen = HashSet<String>()

        var expectMember = true
        var empty = true
        while (true) {
            when (val token = tokenizer.nextToken()) {
                JsonToken.EndObject -> {
                    rejectTrailingComma(expectMember, empty, "header")
                    break
                }
                JsonToken.Comma -> {
                    if (expectMember) fail("Unexpected comma in header")
                    expectMember = true
                }
                is JsonToken.StringValue -> {
                    if (!expectMember) fail("Expected comma or end of header")
                    if (!seen.add(token.value)) fail("Replay structure invalid: duplicate header field ${token.value}")
                    tokenizer.expect(JsonToken.Colon)
                    when (token.value) {
                        "createdAtMs" -> createdAtMs = parseLong(tokenizer.expectNumberRaw(), "createdAtMs")
                        "screenWidthPx" -> screenWidthPx = parseInt(tokenizer.expectNumberRaw(), "screenWidthPx")
                        "screenHeightPx" -> screenHeightPx = parseInt(tokenizer.expectNumberRaw(), "screenHeightPx")
                        "density" -> density = parseDouble(tokenizer.expectNumberRaw(), "density")
                        "orientation" -> orientation = tokenizer.expectString()
                        "recorderVersion" -> recorderVersion = tokenizer.expectString()
                        else -> tokenizer.skipValue()
                    }
                    empty = false
                    expectMember = false
                }
                else -> fail("Expected header field name, got $token")
            }
        }

        if (createdAtMs == null || createdAtMs < 0) {
            fail("Replay structure invalid: createdAtMs must be non-negative")
        }
        if (screenWidthPx == null || screenWidthPx <= 0) {
            fail("Replay structure invalid: screenWidthPx must be > 0")
        }
        if (screenHeightPx == null || screenHeightPx <= 0) {
            fail("Replay structure invalid: screenHeightPx must be > 0")
        }
        if (density == null || !density.isFinite() || density <= 0.0) {
            fail("Replay structure invalid: density must be a finite value > 0")
        }
        if (orientation.isNullOrBlank()) {
            fail("Replay structure invalid: orientation must not be blank")
        }
        if (recorderVersion.isNullOrBlank()) {
            fail("Replay structure invalid: recorderVersion must not be blank")
        }

        return HeaderSummary(
            format = ReplayWriterValidator.FORMAT,
            version = ReplayWriterValidator.VERSION,
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
            density = density.toFloat(),
            orientation = orientation,
        )
    }

    private fun readFrames(tokenizer: ReplayJsonTokenizer, state: DocumentScanState) {
        tokenizer.expect(JsonToken.BeginArray)
        var expectElement = true
        var empty = true
        while (true) {
            when (val token = tokenizer.nextToken()) {
                JsonToken.EndArray -> {
                    rejectTrailingComma(expectElement, empty, "frames array")
                    return
                }
                JsonToken.Comma -> {
                    if (expectElement) fail("Unexpected comma in frames array")
                    expectElement = true
                }
                else -> {
                    if (!expectElement) fail("Expected comma or end of frames array")
                    readFrame(tokenizer, state, token)
                    empty = false
                    expectElement = false
                }
            }
        }
    }

    private fun readFrame(
        tokenizer: ReplayJsonTokenizer,
        state: DocumentScanState,
        firstToken: JsonToken,
    ) {
        if (firstToken != JsonToken.BeginObject) {
            fail("Replay structure invalid: frame must be an object")
        }
        val frameIndex = state.frames.frameCount
        var type: String? = null
        var timestampMs: Long? = null
        var windowId: String? = null
        val nodes = ArrayList<ReplayNode>()
        var nodesSeen = false
        val windows = ArrayList<WindowScan>()
        var windowsSeen = false
        val seenFields = HashSet<String>()

        var expectMember = true
        var empty = true
        while (true) {
            when (val token = tokenizer.nextToken()) {
                JsonToken.EndObject -> {
                    rejectTrailingComma(expectMember, empty, "frame")
                    break
                }
                JsonToken.Comma -> {
                    if (expectMember) fail("Unexpected comma in frame")
                    expectMember = true
                }
                is JsonToken.StringValue -> {
                    if (!expectMember) fail("Expected comma or end of frame")
                    if (!seenFields.add(token.value)) {
                        fail("Replay structure invalid: duplicate frame field ${token.value}")
                    }
                    tokenizer.expect(JsonToken.Colon)
                    when (token.value) {
                        "type" -> type = tokenizer.expectString()
                        "timestampMs" -> timestampMs = parseLong(tokenizer.expectNumberRaw(), "timestampMs")
                        "windowId" -> {
                            when (val value = tokenizer.nextToken()) {
                                JsonToken.NullValue -> windowId = null
                                is JsonToken.StringValue -> windowId = value.value
                                else -> fail("windowId must be string or null")
                            }
                        }
                        "screenId" -> {
                            when (val value = tokenizer.nextToken()) {
                                JsonToken.NullValue -> Unit
                                is JsonToken.StringValue -> Unit
                                else -> fail("screenId must be string or null")
                            }
                        }
                        "nodes" -> {
                            nodesSeen = true
                            readNodesArray(tokenizer, nodes)
                        }
                        "windows" -> {
                            windowsSeen = true
                            readWindowsArray(tokenizer, windows, frameIndex)
                        }
                        else -> tokenizer.skipValue()
                    }
                    empty = false
                    expectMember = false
                }
                else -> fail("Expected frame field name, got $token")
            }
        }

        if (timestampMs == null) fail("Replay structure invalid: frame[$frameIndex] missing timestampMs")
        if (timestampMs < 0) {
            fail("Replay structure invalid: frame[$frameIndex] timestampMs must be non-negative")
        }
        if (timestampMs < state.frames.lastTimestampMs) {
            fail("Replay structure invalid: frame[$frameIndex] timestampMs must be non-decreasing")
        }
        state.frames.lastTimestampMs = timestampMs
        state.noteTimestamp(timestampMs)
        state.frames.frameCount++

        val isV1 = state.version == ReplayWriterValidator.VERSION_V1
        when (type) {
            "full" -> {
                if (!nodesSeen) {
                    fail("Replay structure invalid: frame[$frameIndex] Full Snapshot missing nodes")
                }
                if (nodes.size > maxNodesPerFrame) {
                    fail("Replay structure invalid: frame[$frameIndex] exceeds maxNodesPerFrame=$maxNodesPerFrame")
                }
                validateFullSnapshotNodes(frameIndex, nodes, state.neededResourceIds)
                state.frames.fullSnapshotCount++
                state.frames.hasRecoveryPoint = true
                if (!windowId.isNullOrBlank()) {
                    state.frames.knownWindowIds.add(windowId)
                }
            }
            "scene" -> {
                if (isV1) {
                    fail(
                        "Replay structure invalid: frame[$frameIndex] scene requires version " +
                            "${ReplayWriterValidator.VERSION_V2}",
                    )
                }
                state.frames.requiresV2 = true
                if (!windowsSeen) {
                    fail("Replay structure invalid: frame[$frameIndex] Scene Snapshot missing windows")
                }
                val seenWindowIds = HashSet<String>()
                for ((windowIndex, window) in windows.withIndex()) {
                    if (window.id.isBlank()) {
                        fail(
                            "Replay structure invalid: frame[$frameIndex] windows[$windowIndex] id must not be blank",
                        )
                    }
                    if (!seenWindowIds.add(window.id)) {
                        fail(
                            "Replay structure invalid: frame[$frameIndex] duplicate window id ${window.id}",
                        )
                    }
                    if (window.nodes.size > maxNodesPerFrame) {
                        fail(
                            "Replay structure invalid: frame[$frameIndex] window ${window.id} " +
                                "exceeds maxNodesPerFrame=$maxNodesPerFrame",
                        )
                    }
                    validateFullSnapshotNodes(frameIndex, window.nodes, state.neededResourceIds)
                }
                // Scene replaces per-window Full Snapshot for multi-window timelines.
                state.frames.fullSnapshotCount++
                state.frames.hasRecoveryPoint = true
                state.frames.knownWindowIds.clear()
                state.frames.knownWindowIds.addAll(seenWindowIds)
            }
            "windowDiff" -> {
                if (isV1) {
                    fail(
                        "Replay structure invalid: frame[$frameIndex] windowDiff requires version " +
                            "${ReplayWriterValidator.VERSION_V2}",
                    )
                }
                state.frames.requiresV2 = true
                if (windowId.isNullOrBlank()) {
                    fail("Replay structure invalid: frame[$frameIndex] windowDiff windowId must not be blank")
                }
                if (!state.frames.hasRecoveryPoint) {
                    fail(
                        "Replay structure invalid: frame[$frameIndex] windowDiff requires a prior " +
                            "Full or Scene Snapshot recovery point",
                    )
                }
                if (windowId !in state.frames.knownWindowIds) {
                    fail(
                        "Replay structure invalid: frame[$frameIndex] windowDiff target window " +
                            "'$windowId' does not exist",
                    )
                }
            }
            "diff", "screenshot" -> {
                // Accepted structurally; deep validation remains on the full-document path.
            }
            null -> fail("Replay structure invalid: frame[$frameIndex] missing type")
            else -> fail("Replay structure invalid: frame[$frameIndex] unsupported type '$type'")
        }
        // Release per-frame node list after validation (locals go out of scope).
    }

    private data class WindowScan(
        val id: String,
        val nodes: List<ReplayNode>,
    )

    private fun readWindowsArray(
        tokenizer: ReplayJsonTokenizer,
        windows: MutableList<WindowScan>,
        frameIndex: Int,
    ) {
        tokenizer.expect(JsonToken.BeginArray)
        var expectElement = true
        var empty = true
        while (true) {
            when (val token = tokenizer.nextToken()) {
                JsonToken.EndArray -> {
                    rejectTrailingComma(expectElement, empty, "windows array")
                    return
                }
                JsonToken.Comma -> {
                    if (expectElement) fail("Unexpected comma in windows array")
                    expectElement = true
                }
                else -> {
                    if (!expectElement) fail("Expected comma or end of windows array")
                    if (token != JsonToken.BeginObject) fail("window must be an object")
                    windows += readWindow(tokenizer, frameIndex, windows.size)
                    empty = false
                    expectElement = false
                }
            }
        }
    }

    private fun readWindow(
        tokenizer: ReplayJsonTokenizer,
        frameIndex: Int,
        windowIndex: Int,
    ): WindowScan {
        var id: String? = null
        val nodes = ArrayList<ReplayNode>()
        var nodesSeen = false
        val seenFields = HashSet<String>()
        var expectMember = true
        var empty = true
        while (true) {
            when (val token = tokenizer.nextToken()) {
                JsonToken.EndObject -> {
                    rejectTrailingComma(expectMember, empty, "window")
                    break
                }
                JsonToken.Comma -> {
                    if (expectMember) fail("Unexpected comma in window")
                    expectMember = true
                }
                is JsonToken.StringValue -> {
                    if (!expectMember) fail("Expected comma or end of window")
                    if (!seenFields.add(token.value)) {
                        fail("Replay structure invalid: duplicate window field ${token.value}")
                    }
                    tokenizer.expect(JsonToken.Colon)
                    when (token.value) {
                        "id" -> id = tokenizer.expectString()
                        "nodes" -> {
                            nodesSeen = true
                            readNodesArray(tokenizer, nodes)
                        }
                        else -> tokenizer.skipValue()
                    }
                    empty = false
                    expectMember = false
                }
                else -> fail("Expected window field name, got $token")
            }
        }
        if (id == null) {
            fail("Replay structure invalid: frame[$frameIndex] windows[$windowIndex] missing id")
        }
        if (!nodesSeen) {
            // Empty nodes is legal; missing field is not (model default is emptyList, but
            // streaming writer always emits nodes — accept omit as empty for robustness).
            // Prefer requiring the key only when present; kotlinx defaults omit empty lists
            // depending on config. Treat absent nodes as empty.
        }
        return WindowScan(id = id, nodes = nodes)
    }

    private fun readNodesArray(tokenizer: ReplayJsonTokenizer, nodes: MutableList<ReplayNode>) {
        tokenizer.expect(JsonToken.BeginArray)
        var expectElement = true
        var empty = true
        while (true) {
            when (val token = tokenizer.nextToken()) {
                JsonToken.EndArray -> {
                    rejectTrailingComma(expectElement, empty, "nodes array")
                    return
                }
                JsonToken.Comma -> {
                    if (expectElement) fail("Unexpected comma in nodes array")
                    expectElement = true
                }
                else -> {
                    if (!expectElement) fail("Expected comma or end of nodes array")
                    if (token != JsonToken.BeginObject) fail("node must be an object")
                    nodes += readNode(tokenizer)
                    if (nodes.size > maxNodesPerFrame) {
                        fail("Replay structure invalid: nodes exceed maxNodesPerFrame=$maxNodesPerFrame")
                    }
                    empty = false
                    expectElement = false
                }
            }
        }
    }

    private fun readNode(tokenizer: ReplayJsonTokenizer): ReplayNode {
        var id: Long? = null
        var parentId: Long? = null
        var parentIdSeen = false
        var type: String? = null
        var left: Double? = null
        var top: Double? = null
        var right: Double? = null
        var bottom: Double? = null
        var visibility: String? = null
        var alpha: Double? = null
        var text: String? = null
        var resourceId: String? = null
        val children = ArrayList<Long>()
        val seen = HashSet<String>()

        var expectMember = true
        var empty = true
        while (true) {
            when (val token = tokenizer.nextToken()) {
                JsonToken.EndObject -> {
                    rejectTrailingComma(expectMember, empty, "node")
                    break
                }
                JsonToken.Comma -> {
                    if (expectMember) fail("Unexpected comma in node")
                    expectMember = true
                }
                is JsonToken.StringValue -> {
                    if (!expectMember) fail("Expected comma or end of node")
                    if (!seen.add(token.value)) fail("duplicate node field ${token.value}")
                    tokenizer.expect(JsonToken.Colon)
                    when (token.value) {
                        "id" -> id = parseLong(tokenizer.expectNumberRaw(), "id")
                        "parentId" -> {
                            parentIdSeen = true
                            when (val value = tokenizer.nextToken()) {
                                JsonToken.NullValue -> parentId = null
                                is JsonToken.NumberValue -> parentId = parseLong(value.raw, "parentId")
                                else -> fail("parentId must be number or null")
                            }
                        }
                        "type" -> type = tokenizer.expectString()
                        "left" -> left = parseDouble(tokenizer.expectNumberRaw(), "left")
                        "top" -> top = parseDouble(tokenizer.expectNumberRaw(), "top")
                        "right" -> right = parseDouble(tokenizer.expectNumberRaw(), "right")
                        "bottom" -> bottom = parseDouble(tokenizer.expectNumberRaw(), "bottom")
                        "visibility" -> visibility = tokenizer.expectString()
                        "alpha" -> alpha = parseDouble(tokenizer.expectNumberRaw(), "alpha")
                        "text" -> {
                            when (val value = tokenizer.nextToken()) {
                                JsonToken.NullValue -> text = null
                                is JsonToken.StringValue -> text = value.value
                                else -> fail("text must be string or null")
                            }
                        }
                        "resourceId" -> {
                            when (val value = tokenizer.nextToken()) {
                                JsonToken.NullValue -> resourceId = null
                                is JsonToken.StringValue -> resourceId = value.value
                                else -> fail("resourceId must be string or null")
                            }
                        }
                        "children" -> {
                            tokenizer.expect(JsonToken.BeginArray)
                            var expectChild = true
                            var childrenEmpty = true
                            while (true) {
                                when (val childToken = tokenizer.nextToken()) {
                                    JsonToken.EndArray -> {
                                        rejectTrailingComma(expectChild, childrenEmpty, "children")
                                        break
                                    }
                                    JsonToken.Comma -> {
                                        if (expectChild) fail("Unexpected comma in children")
                                        expectChild = true
                                    }
                                    is JsonToken.NumberValue -> {
                                        if (!expectChild) fail("Expected comma in children")
                                        children += parseLong(childToken.raw, "child id")
                                        childrenEmpty = false
                                        expectChild = false
                                    }
                                    else -> fail("children entries must be numbers")
                                }
                            }
                        }
                        else -> tokenizer.skipValue()
                    }
                    empty = false
                    expectMember = false
                }
                else -> fail("Expected node field name, got $token")
            }
        }

        if (id == null) fail("node missing id")
        if (type == null) fail("node $id missing type")
        if (left == null || top == null || right == null || bottom == null) {
            fail("node $id missing bounds")
        }
        if (visibility == null) fail("node $id missing visibility")
        if (alpha == null) fail("node $id missing alpha")

        return ReplayNode(
            id = id,
            parentId = if (parentIdSeen) parentId else null,
            type = type,
            left = left,
            top = top,
            right = right,
            bottom = bottom,
            visibility = visibility,
            alpha = alpha,
            text = text,
            children = children,
            resourceId = resourceId,
        )
    }

    private fun validateFullSnapshotNodes(
        frameIndex: Int,
        nodes: List<ReplayNode>,
        neededResourceIds: MutableSet<String>,
    ) {
        val nodesById = HashMap<Long, ReplayNode>(nodes.size)
        for (node in nodes) {
            if (node.id in nodesById) {
                fail("Replay structure invalid: frame[$frameIndex] duplicate node id ${node.id}")
            }
            validateNodeFields(frameIndex, node)
            val resourceId = node.resourceId
            if (resourceId != null) {
                if (resourceId.isBlank()) {
                    fail("Replay structure invalid: frame[$frameIndex] node ${node.id} resourceId must not be blank")
                }
                neededResourceIds += resourceId
            }
            nodesById[node.id] = node
        }
        validateParentChild(frameIndex, nodes, nodesById)
        validateTopology(frameIndex, nodes, nodesById)
    }

    private fun validateNodeFields(frameIndex: Int, node: ReplayNode) {
        if (node.type.isBlank()) {
            fail("Replay structure invalid: frame[$frameIndex] node ${node.id} type must not be blank")
        }
        if (node.visibility.isBlank()) {
            fail("Replay structure invalid: frame[$frameIndex] node ${node.id} visibility must not be blank")
        }
        if (!node.alpha.isFinite() || node.alpha < 0.0 || node.alpha > 1.0) {
            fail("Replay structure invalid: frame[$frameIndex] node ${node.id} alpha must be in [0.0, 1.0]")
        }
        val coords = listOf(node.left, node.top, node.right, node.bottom)
        if (coords.any { !it.isFinite() }) {
            fail("Replay structure invalid: frame[$frameIndex] node ${node.id} bounds must be finite")
        }
        if (node.right < node.left) {
            fail("Replay structure invalid: frame[$frameIndex] node ${node.id} requires right >= left")
        }
        if (node.bottom < node.top) {
            fail("Replay structure invalid: frame[$frameIndex] node ${node.id} requires bottom >= top")
        }
    }

    private fun validateParentChild(
        frameIndex: Int,
        nodes: List<ReplayNode>,
        nodesById: Map<Long, ReplayNode>,
    ) {
        val claimedByParent = HashMap<Long, Long>(nodes.size)
        for (node in nodes) {
            val seenChildren = HashSet<Long>(node.children.size)
            for (childId in node.children) {
                if (!seenChildren.add(childId)) {
                    fail("Replay structure invalid: frame[$frameIndex] node ${node.id} has duplicate child $childId")
                }
                val child = nodesById[childId]
                    ?: fail("Replay structure invalid: frame[$frameIndex] node ${node.id} children reference missing $childId")
                if (child.parentId != node.id) {
                    fail("Replay structure invalid: frame[$frameIndex] node $childId parentId mismatch with parent ${node.id}")
                }
                val previous = claimedByParent.put(childId, node.id)
                if (previous != null) {
                    fail("Replay structure invalid: frame[$frameIndex] node $childId claimed by multiple parents")
                }
            }
        }
        for (node in nodes) {
            val parentId = node.parentId
            if (parentId == null) {
                if (node.id in claimedByParent) {
                    fail("Replay structure invalid: frame[$frameIndex] root ${node.id} appears in another children list")
                }
            } else {
                val parent = nodesById[parentId]
                    ?: fail("Replay structure invalid: frame[$frameIndex] node ${node.id} parentId $parentId missing")
                if (node.id !in parent.children) {
                    fail("Replay structure invalid: frame[$frameIndex] node ${node.id} not listed in parent children")
                }
            }
        }
    }

    private fun validateTopology(
        frameIndex: Int,
        nodes: List<ReplayNode>,
        nodesById: Map<Long, ReplayNode>,
    ) {
        if (nodes.isEmpty()) return
        val roots = nodes.filter { it.parentId == null }
        if (roots.isEmpty()) {
            fail("Replay structure invalid: frame[$frameIndex] Full Snapshot must contain at least one root")
        }
        val visiting = HashSet<Long>()
        val visited = HashSet<Long>()

        fun dfs(nodeId: Long) {
            if (nodeId in visiting) {
                fail("Replay structure invalid: frame[$frameIndex] cycle involving node $nodeId")
            }
            if (nodeId in visited) return
            visiting.add(nodeId)
            for (childId in nodesById.getValue(nodeId).children) {
                dfs(childId)
            }
            visiting.remove(nodeId)
            visited.add(nodeId)
        }

        for (root in roots) {
            dfs(root.id)
        }
        if (visited.size != nodes.size) {
            fail("Replay structure invalid: frame[$frameIndex] not all nodes reachable from roots")
        }
    }

    private fun readEvents(tokenizer: ReplayJsonTokenizer, state: DocumentScanState) {
        tokenizer.expect(JsonToken.BeginArray)
        var expectElement = true
        var empty = true
        while (true) {
            when (val token = tokenizer.nextToken()) {
                JsonToken.EndArray -> {
                    rejectTrailingComma(expectElement, empty, "events array")
                    return
                }
                JsonToken.Comma -> {
                    if (expectElement) fail("Unexpected comma in events array")
                    expectElement = true
                }
                else -> {
                    if (!expectElement) fail("Expected comma or end of events array")
                    readEvent(tokenizer, state, token)
                    empty = false
                    expectElement = false
                }
            }
        }
    }

    private fun readEvent(
        tokenizer: ReplayJsonTokenizer,
        state: DocumentScanState,
        firstToken: JsonToken,
    ) {
        if (firstToken != JsonToken.BeginObject) fail("event must be an object")
        val index = state.events.count
        var type: String? = null
        var timestampMs: Long? = null
        val seen = HashSet<String>()

        if (state.events.sawRecordingStopped) {
            fail("Replay structure invalid: recordingStopped must be the last event")
        }

        var expectMember = true
        var empty = true
        while (true) {
            when (val token = tokenizer.nextToken()) {
                JsonToken.EndObject -> {
                    rejectTrailingComma(expectMember, empty, "event")
                    break
                }
                JsonToken.Comma -> {
                    if (expectMember) fail("Unexpected comma in event")
                    expectMember = true
                }
                is JsonToken.StringValue -> {
                    if (!expectMember) fail("Expected comma or end of event")
                    if (!seen.add(token.value)) fail("duplicate event field ${token.value}")
                    tokenizer.expect(JsonToken.Colon)
                    when (token.value) {
                        "type" -> type = tokenizer.expectString()
                        "timestampMs" -> timestampMs = parseLong(tokenizer.expectNumberRaw(), "timestampMs")
                        "payload" -> tokenizer.skipValue()
                        else -> tokenizer.skipValue()
                    }
                    empty = false
                    expectMember = false
                }
                else -> fail("Expected event field name, got $token")
            }
        }

        if (type.isNullOrBlank()) {
            fail("Replay structure invalid: event[$index] type must not be blank")
        }
        if (timestampMs == null || timestampMs < 0) {
            fail("Replay structure invalid: event[$index] timestampMs must be non-negative")
        }
        if (timestampMs < state.events.lastTimestampMs) {
            fail("Replay structure invalid: event[$index] timestampMs must be non-decreasing")
        }
        state.events.lastTimestampMs = timestampMs
        state.noteTimestamp(timestampMs)
        state.events.count++

        if (type == "recordingStopped") {
            state.events.recordingStoppedCount++
            if (state.events.recordingStoppedCount > 1) {
                fail("Replay structure invalid: recordingStopped appears more than once")
            }
            state.events.sawRecordingStopped = true
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun readResources(tokenizer: ReplayJsonTokenizer, state: DocumentScanState) {
        tokenizer.expect(JsonToken.BeginArray)
        var expectElement = true
        var empty = true
        var totalBytes = 0L
        while (true) {
            when (val token = tokenizer.nextToken()) {
                JsonToken.EndArray -> {
                    rejectTrailingComma(expectElement, empty, "resources array")
                    return
                }
                JsonToken.Comma -> {
                    if (expectElement) fail("Unexpected comma in resources array")
                    expectElement = true
                }
                else -> {
                    if (!expectElement) fail("Expected comma or end of resources array")
                    if (state.resources.count >= maxResources) {
                        fail("Replay structure invalid: resource count exceeds maxResources=$maxResources")
                    }
                    totalBytes = readResource(tokenizer, state, token, totalBytes)
                    empty = false
                    expectElement = false
                }
            }
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun readResource(
        tokenizer: ReplayJsonTokenizer,
        state: DocumentScanState,
        firstToken: JsonToken,
        totalBytes: Long,
    ): Long {
        if (firstToken != JsonToken.BeginObject) fail("resource must be an object")
        var id: String? = null
        var type: String? = null
        var mimeType: String? = null
        var width: Int? = null
        var height: Int? = null
        var byteSize: Long? = null
        var sha256: String? = null
        var data: String? = null
        var dataSeen = false
        val seen = HashSet<String>()

        var expectMember = true
        var empty = true
        while (true) {
            when (val token = tokenizer.nextToken()) {
                JsonToken.EndObject -> {
                    rejectTrailingComma(expectMember, empty, "resource")
                    break
                }
                JsonToken.Comma -> {
                    if (expectMember) fail("Unexpected comma in resource")
                    expectMember = true
                }
                is JsonToken.StringValue -> {
                    if (!expectMember) fail("Expected comma or end of resource")
                    if (!seen.add(token.value)) fail("duplicate resource field ${token.value}")
                    tokenizer.expect(JsonToken.Colon)
                    when (token.value) {
                        "id" -> id = tokenizer.expectString()
                        "type" -> type = tokenizer.expectString()
                        "mimeType" -> mimeType = tokenizer.expectString()
                        "width" -> width = parseInt(tokenizer.expectNumberRaw(), "width")
                        "height" -> height = parseInt(tokenizer.expectNumberRaw(), "height")
                        "byteSize" -> byteSize = parseLong(tokenizer.expectNumberRaw(), "byteSize")
                        "sha256" -> {
                            when (val value = tokenizer.nextToken()) {
                                JsonToken.NullValue -> sha256 = null
                                is JsonToken.StringValue -> sha256 = value.value
                                else -> fail("sha256 must be string or null")
                            }
                        }
                        "data" -> {
                            dataSeen = true
                            when (val value = tokenizer.nextToken()) {
                                JsonToken.NullValue -> data = null
                                is JsonToken.StringValue -> data = value.value
                                else -> fail("data must be string or null")
                            }
                        }
                        else -> tokenizer.skipValue()
                    }
                    empty = false
                    expectMember = false
                }
                else -> fail("Expected resource field name, got $token")
            }
        }

        if (id.isNullOrBlank()) fail("Replay structure invalid: resource id must not be blank")
        if (!state.resourceIds.add(id)) {
            fail("Replay structure invalid: duplicate resource id $id")
        }
        if (type.isNullOrBlank()) fail("Replay structure invalid: resource $id type must not be blank")
        if (mimeType.isNullOrBlank()) fail("Replay structure invalid: resource $id mimeType must not be blank")
        if (width == null || height == null || width <= 0 || height <= 0) {
            fail("Replay structure invalid: resource $id width/height must be > 0")
        }
        if (byteSize == null || byteSize < 0) {
            fail("Replay structure invalid: resource $id byteSize must be non-negative")
        }
        if (byteSize > ReplayWriterValidator.MAX_SINGLE_RESOURCE_BYTES) {
            fail("Replay structure invalid: resource $id exceeds max single resource size")
        }
        if (byteSize > ReplayWriterValidator.MAX_TOTAL_RESOURCE_BYTES - totalBytes) {
            fail("Replay structure invalid: resource total size exceeds limit")
        }

        val decoded: ByteArray = if (!dataSeen || data == null) {
            if (byteSize > 0) {
                fail("Replay structure invalid: resource $id data is missing but byteSize > 0")
            }
            ByteArray(0)
        } else {
            val bytes = try {
                Base64.decode(data)
            } catch (_: Exception) {
                fail("Replay structure invalid: resource $id data is not valid Base64")
            }
            if (bytes.size.toLong() != byteSize) {
                fail("Replay structure invalid: resource $id byteSize does not match Base64 length")
            }
            bytes
        }

        if (sha256 != null) {
            if (!ReplaySha256.isValidHex(sha256)) {
                fail("Replay structure invalid: resource $id sha256 must be 64 hex characters")
            }
            val actual = ReplaySha256.hex(decoded)
            if (!ReplaySha256.matches(sha256, actual)) {
                fail("Replay structure invalid: resource $id sha256 mismatch")
            }
        }

        state.resources.count++
        return totalBytes + byteSize
    }

    private fun finalizeDocument(state: DocumentScanState) {
        if (state.format == null) fail("Replay structure invalid: missing format")
        if (state.version == null) fail("Replay structure invalid: missing version")
        if (state.header == null) fail("Replay structure invalid: missing header")
        if (!state.seenFields.contains("frames")) {
            fail("Replay structure invalid: missing frames")
        }
        if (state.frames.requiresV2 && state.version != ReplayWriterValidator.VERSION_V2) {
            fail(
                "Replay structure invalid: scene/windowDiff require version " +
                    "${ReplayWriterValidator.VERSION_V2}",
            )
        }
        // events / resources may be omitted (kotlinx defaults to empty lists).
        if (state.frames.fullSnapshotCount < 1) {
            fail("Replay structure invalid: document must contain at least one Full/Scene Snapshot frame")
        }
        for (resourceId in state.neededResourceIds) {
            if (resourceId !in state.resourceIds) {
                fail("Replay structure invalid: resourceId '$resourceId' missing")
            }
        }
    }

    private fun DocumentScanState.requireOnce(field: String) {
        if (!seenFields.add(field)) {
            fail("Replay structure invalid: duplicate top-level field '$field'")
        }
    }

    private fun rejectTrailingComma(expectNext: Boolean, empty: Boolean, context: String) {
        if (expectNext && !empty) {
            fail("Trailing comma in $context")
        }
    }

    private fun parseLong(raw: String, label: String): Long =
        raw.toLongOrNull() ?: fail("Invalid $label: $raw")

    private fun parseInt(raw: String, label: String): Int =
        raw.toIntOrNull() ?: fail("Invalid $label: $raw")

    private fun parseDouble(raw: String, label: String): Double =
        raw.toDoubleOrNull() ?: fail("Invalid $label: $raw")

    private fun fail(message: String): Nothing = throw IntegrityParseException(message)

    companion object {
        const val DEFAULT_MAX_RESOURCES = 100_000
        const val DEFAULT_MAX_NODES_PER_FRAME = 500_000
        private const val BUFFER_BYTES = 32 * 1024
    }
}

internal data class HeaderSummary(
    val format: String,
    val version: Int,
    val screenWidthPx: Int,
    val screenHeightPx: Int,
    val density: Float,
    val orientation: String,
)

internal data class FrameSummary(
    var frameCount: Int = 0,
    var fullSnapshotCount: Int = 0,
    var lastTimestampMs: Long = -1L,
    var hasRecoveryPoint: Boolean = false,
    var requiresV2: Boolean = false,
    val knownWindowIds: MutableSet<String> = LinkedHashSet(),
)

internal data class EventSummary(
    var count: Int = 0,
    var recordingStoppedCount: Int = 0,
    var lastTimestampMs: Long = -1L,
    var sawRecordingStopped: Boolean = false,
)

internal data class ResourceSummary(
    var count: Int = 0,
)

/**
 * Optional bounded index for future Diff-frame validation / playback cross-checks.
 * Integrity currently validates Full Snapshots without replaying Diff ops.
 */
internal class BoundedFrameStateIndex(
    private val maxNodes: Int,
) {
    private var nodeCount = 0

    fun noteNode() {
        nodeCount++
        if (nodeCount > maxNodes) {
            throw IntegrityParseException("FrameStateIndex exceeded maxNodes=$maxNodes")
        }
    }

    fun clear() {
        nodeCount = 0
    }
}

private class DocumentScanState {
    val seenFields = HashSet<String>()
    var format: String? = null
    var version: Int? = null
    var header: HeaderSummary? = null
    val frames = FrameSummary()
    val events = EventSummary()
    val resources = ResourceSummary()
    val resourceIds = HashSet<String>()
    val neededResourceIds = HashSet<String>()
    var firstTimestampMs: Long? = null
    var lastTimestampMs: Long? = null

    fun noteTimestamp(timestampMs: Long) {
        if (firstTimestampMs == null) firstTimestampMs = timestampMs
        lastTimestampMs = timestampMs
    }

    fun durationMs(): Long? {
        val first = firstTimestampMs ?: return null
        val last = lastTimestampMs ?: return null
        return (last - first).coerceAtLeast(0L)
    }
}

private class IntegrityParseException(message: String) : Exception(message)

private class LimitExceededException : Exception()

/**
 * Counts bytes and fails as soon as [maxFileBytes] is exceeded while reading.
 */
private class CountingBoundInputStream(
    input: InputStream,
    private val maxFileBytes: Long,
) : FilterInputStream(input) {
    var bytesRead: Long = 0L
        private set

    override fun read(): Int {
        val value = super.read()
        if (value >= 0) add(1)
        return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = super.read(b, off, len)
        if (n > 0) add(n.toLong())
        return n
    }

    private fun add(n: Long) {
        bytesRead += n
        if (bytesRead > maxFileBytes) throw LimitExceededException()
    }
}

/** Closes are no-ops so nested `.use` / readers do not close caller-owned streams. */
internal class NonClosingInputStream(
    input: InputStream,
) : FilterInputStream(input) {
    override fun close() {
        // Caller owns the underlying stream.
    }
}
