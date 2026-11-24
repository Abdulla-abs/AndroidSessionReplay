package `fun`.abbas.session_replay_player.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import `fun`.abbas.session_replay_player.player.model.PlayerLoadState
import `fun`.abbas.session_replay_player.player.model.PlayerUiState
import `fun`.abbas.session_replay_player.replay.decoder.JsonReplayDecoder
import `fun`.abbas.session_replay_player.replay.decoder.ProtoReplayDecoder
import `fun`.abbas.session_replay_player.replay.model.FullSnapshotFrame
import `fun`.abbas.session_replay_player.replay.model.ReplayDocument
import `fun`.abbas.session_replay_player.replay.resource.ReplayImage
import `fun`.abbas.session_replay_player.replay.resource.ResourceLoadState
import `fun`.abbas.session_replay_player.replay.timeline.FullSnapshotTimeline
import java.awt.image.BufferedImage
import java.io.File
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.serialization.json.*

/** Opt-in offline research harness. The bridge is only a rendering oracle adapter. */
@OptIn(ExperimentalTestApi::class)
class VisualScenePrototypeTest {
    private val root = File(System.getenv("VISUAL_PROTOTYPE_ROOT") ?: "../../build/visual-prototype").absoluteFile
    private val json = Json(JsonReplayDecoder.defaultJson) { encodeDefaults = true }
    private fun cases(): List<JsonObject> =
        json.parseToJsonElement(File(root, "cases.json").readText()).jsonArray.map { it.jsonObject }
    private fun decode(file: File): ReplayDocument = if (file.extension in listOf("vsc","vsc2")) {
        `fun`.abbas.session_replay_player.replay.decoder.VisualReplayDecoder.decode(file).getOrThrow()
    } else if (file.extension == "pb") {
        ProtoReplayDecoder.decode(file).getOrThrow()
    } else {
        JsonReplayDecoder().decode(file.readText().removePrefix("\uFEFF")).getOrThrow()
    }

    @Test
    fun exportSourceStates() {
        if (!File(root, "cases.json").exists()) return
        for (case in cases()) {
            val doc = decode(File(case.getValue("source").jsonPrimitive.content))
            val timeline = FullSnapshotTimeline.create(doc).getOrThrow()
            val directory = File(root, case.getValue("name").jsonPrimitive.content).also { it.mkdirs() }
            File(directory, "baseline-current.replay.pb").writeBytes(ProtoReplayDecoder.encodeToByteArray(doc))
            val resolved = buildJsonObject {
                put("header", json.encodeToJsonElement(ReplayDocument.serializer(), doc).jsonObject.getValue("header"))
                put("events", json.encodeToJsonElement(ReplayDocument.serializer(), doc).jsonObject.getValue("events"))
                put("resources", json.encodeToJsonElement(ReplayDocument.serializer(), doc).jsonObject["resources"] ?: JsonArray(emptyList()))
                put("durationMs", timeline.durationMs)
                put("frames", buildJsonArray {
                    for (ts in timeline.frameTimestamps) {
                        val result = timeline.resolveAt(ts).getOrThrow()
                        check(result.recoveryWarning == null) { "fixture requires diff recovery at $ts" }
                        val state = result.state
                        val frame = FullSnapshotFrame(ts, state.screenId, state.nodes.values.toList(), windows = state.windows)
                        val fields = json.encodeToJsonElement(FullSnapshotFrame.serializer(), frame).jsonObject.toMutableMap()
                        fields["rootIds"] = JsonArray(state.rootIds.map { JsonPrimitive(it) })
                        state.screenshotResourceId?.let { fields["screenshotResourceId"] = JsonPrimitive(it) }
                        state.renderViewportWidth?.let { fields["viewportWidth"] = JsonPrimitive(it) }
                        state.renderViewportHeight?.let { fields["viewportHeight"] = JsonPrimitive(it) }
                        add(JsonObject(fields))
                    }
                })
            }
            File(directory, "resolved.json").writeText(resolved.toString())
        }
    }

    @Test
    fun compareRenderedFrames() = runComposeUiTest(testTimeout = 10.minutes) {
        if (!File(root, "cases.json").exists()) return@runComposeUiTest
        val ui = mutableStateOf(PlayerUiState())
        setContent { Box(Modifier.size(480.dp, 640.dp)) { ReplayCanvas(ui.value) } }
        val results = mutableListOf<JsonElement>()
        for (case in cases()) {
            val name = case.getValue("name").jsonPrimitive.content
            val directory = File(root, name)
            val bridgeFile = case["candidate"]?.jsonPrimitive?.content?.let(::File) ?: File(directory, "bridge.replay")
            check(bridgeFile.exists()) { "Run tools/visual_scene_prototype.py first: $bridgeFile" }
            val source = decode(File(case.getValue("source").jsonPrimitive.content))
            val restored = decode(bridgeFile)
            val original = FullSnapshotTimeline.create(source).getOrThrow()
            val replay = FullSnapshotTimeline.create(restored).getOrThrow()
            fun resourceStates(document: ReplayDocument) = document.resources.mapNotNull { resource ->
                val encoded = resource.data ?: return@mapNotNull null
                val bitmap = `fun`.abbas.session_replay_player.replay.resource.JvmReplayImageDecoder.decode(Base64.getDecoder().decode(encoded),resource.mimeType)
                resource.id to ResourceLoadState.Ready(bitmap)
            }.toMap()
            val sourceResources = resourceStates(source)
            val restoredResources = resourceStates(restored)
            val times = (original.frameTimestamps + source.events.map { it.timestampMs } + original.durationMs).distinct().sorted()
            val images = File(directory, "screenshots").also { it.mkdirs() }
            var mismatches = 0L
            for ((index, ts) in times.withIndex()) {
                val shots = mutableListOf<IntArray>()
                for ((label, timeline) in listOf("original" to original, "prototype" to replay)) {
                    runOnIdle {
                        ui.value = PlayerUiState(
                            loadState = PlayerLoadState.Ready(original.durationMs, name, source.header.screenWidthPx, source.header.screenHeightPx),
                            positionMs = ts, currentState = timeline.stateAt(ts).getOrThrow(),
                            resourceStates = if (label == "original") sourceResources else restoredResources,
                            useAppBackgroundColor = true, showEvents = true,
                        )
                    }
                    waitForIdle()
                    val bitmap = onNodeWithTag(PlayerUiTags.CANVAS).captureToImage()
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.readPixels(pixels)
                    shots.add(pixels)
                    if (ts in original.frameTimestamps || ts == original.durationMs) {
                        val image = BufferedImage(bitmap.width, bitmap.height, BufferedImage.TYPE_INT_ARGB)
                        image.setRGB(0, 0, bitmap.width, bitmap.height, pixels, 0, bitmap.width)
                        ImageIO.write(image, "png", File(images, "$ts-$label.png"))
                    }
                }
                assertEquals(shots[0].size, shots[1].size)
                val different = shots[0].indices.count { shots[0][it] != shots[1][it] }
                mismatches += different
                if (different > 0) println("VISUAL_DIFF $name ts=$ts pixels=$different")
            }
            results.add(buildJsonObject {
                put("name", name); put("comparedTimestamps", times.size)
                put("frameCount", original.frameTimestamps.size); put("differentPixels", mismatches)
            })
        }
        File(root, "pixel-results.json").writeText(JsonArray(results).toString())
        assertTrue(results.all { it.jsonObject.getValue("differentPixels").jsonPrimitive.long == 0L },
            "Pixel comparison failed; see pixel-results.json and screenshots")
    }
}
