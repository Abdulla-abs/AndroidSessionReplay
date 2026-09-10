package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.api.ReplayOutput
import `fun`.abbas.replay.recorder.writer.model.FullSnapshotFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayNode
import `fun`.abbas.replay.recorder.writer.protobuf.ProtoFramedDocumentCodec
import `fun`.abbas.replay.protocol.ProtocolConstants
import `fun`.abbas.replay.protocol.ProtoChunkWriter
import `fun`.abbas.replay.protocol.v1.ChunkType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Pending recovery for staged `.replay.pb.tmp` (ASRP).
 * Mirrors JSON [PendingReplayRecoveryTest] contracts: never overwrite a valid final.
 */
class ProtoPendingRecoveryTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun recoversValidProtoTempToFinal() {
        val dir = temp.newFolder("recover-ok")
        val output = ReplayOutput(dir, "session.replay.pb")
        writeProtoTemp(output, validProtoDocument())
        assertTrue(output.tempFile.exists())
        assertFalse(output.finalFile.exists())

        val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024))
            .recover(dir)
        assertEquals(1, results.size)
        assertTrue(results[0] is PendingReplayResult.Recovered)
        assertTrue(output.finalFile.exists())
        assertFalse(output.tempFile.exists())
        assertTrue(ProtoReplayIntegrityChecker(1024 * 1024).check(output.finalFile).isSuccess)
    }

    @Test
    fun rejectsTruncatedProtoTempAndRetainsIt() {
        val dir = temp.newFolder("recover-trunc")
        val tempFile = File(dir, "session.replay.pb.tmp")
        // Valid magic + header + one chunk, but no FOOTER (crash before finalize).
        tempFile.writeBytes(incompleteAsrpWithoutFooter())
        assertTrue(tempFile.exists())

        val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024))
            .recover(dir)
        assertEquals(1, results.size)
        assertTrue(results[0] is PendingReplayResult.Rejected)
        assertTrue(tempFile.exists())
        assertFalse(File(dir, "session.replay.pb").exists())
    }

    @Test
    fun rejectsMissingFooterEvenWhenChunksPresent() {
        val dir = temp.newFolder("recover-no-footer")
        val output = ReplayOutput(dir, "session.replay.pb")
        output.tempFile.writeBytes(incompleteAsrpWithoutFooter())

        val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024))
            .recover(dir)
        val rejected = results.single() as PendingReplayResult.Rejected
        assertTrue(rejected.reason.contains("footer") || rejected.reason.contains("ASRP"))
        assertTrue(output.tempFile.exists())
    }

    @Test
    fun doesNotOverwriteValidFinalProtobuf() {
        val dir = temp.newFolder("recover-keep-final")
        val output = ReplayOutput(dir, "session.replay.pb")
        writeProtoTemp(output, validProtoDocument())
        AtomicReplayFileWriter(1024 * 1024).promoteStaged(output.tempFile, output).getOrThrow()
        val original = output.finalFile.readBytes()

        writeProtoTemp(
            output,
            validProtoDocument().copy(
                header = validProtoDocument().header.copy(recorderVersion = "other"),
            ),
        )

        val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024))
            .recover(dir)
        assertEquals(1, results.size)
        assertTrue(results[0] is PendingReplayResult.Ignored)
        assertTrue(original.contentEquals(output.finalFile.readBytes()))
        assertTrue(output.tempFile.exists())
    }

    @Test
    fun recoversWhenFinalIsCorruptAndTempIsValid() {
        val dir = temp.newFolder("recover-replace-corrupt")
        val output = ReplayOutput(dir, "session.replay.pb")
        output.finalFile.writeBytes("XXXX-not-asrp".toByteArray())
        writeProtoTemp(output, validProtoDocument())

        val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024))
            .recover(dir)
        assertEquals(1, results.size)
        assertTrue(results[0] is PendingReplayResult.Recovered)
        assertTrue(output.finalFile.exists())
        assertFalse(output.tempFile.exists())
        assertTrue(ProtoReplayIntegrityChecker(1024 * 1024).check(output.finalFile).isSuccess)
    }

    @Test
    fun recoveryIsIdempotentForProtobuf() {
        val dir = temp.newFolder("recover-idem")
        val output = ReplayOutput(dir, "session.replay.pb")
        writeProtoTemp(output, validProtoDocument())
        val recovery = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024))
        val first = recovery.recover(dir)
        assertTrue(first.single() is PendingReplayResult.Recovered)
        val second = recovery.recover(dir)
        assertTrue(second.isEmpty())
        assertTrue(output.finalFile.exists())
        assertFalse(output.tempFile.exists())
    }

    @Test
    fun rejectsCorruptCrcTemp() {
        val dir = temp.newFolder("recover-crc")
        val output = ReplayOutput(dir, "session.replay.pb")
        val good = encodeProto(validProtoDocument())
        // Flip one byte in the first content chunk region (after magic+header).
        val bad = good.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0xFF).toByte() }
        output.tempFile.writeBytes(bad)

        val results = PendingReplayRecovery(ReplayFileIntegrityChecker(1024 * 1024))
            .recover(dir)
        assertTrue(results.single() is PendingReplayResult.Rejected)
        assertTrue(output.tempFile.exists())
        assertFalse(output.finalFile.exists())
    }
}

class ProtoAtomicPromoteTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun promotePreservesExistingFinalWhenStagedProtobufIsCorrupt() {
        val output = ReplayOutput(temp.root, "session.replay.pb")
        val writer = AtomicReplayFileWriter(maxFileBytes = 1024L * 1024L)
        writeProtoTemp(output, validProtoDocument())
        writer.promoteStaged(output.tempFile, output).getOrThrow()
        val finalBytes = output.finalFile.readBytes()

        output.tempFile.writeBytes("ASRP".toByteArray() + ByteArray(20) { 1 })
        val promote = writer.promoteStaged(output.tempFile, output)
        assertTrue(promote.isFailure)
        assertTrue(finalBytes.contentEquals(output.finalFile.readBytes()))
        assertTrue("corrupt temp should be retained", output.tempFile.exists())
    }

    @Test
    fun promoteRejectsWhenStagedProtobufExceedsMaxFileBytes() {
        val output = ReplayOutput(temp.root, "limit.replay.pb")
        output.tempFile.writeBytes(ByteArray(64) { 1 })
        val promote = AtomicReplayFileWriter(maxFileBytes = 16).promoteStaged(output.tempFile, output)
        assertTrue(promote.isFailure)
        assertTrue(promote.exceptionOrNull() is `fun`.abbas.replay.recorder.api.RecorderError.LimitExceeded)
        assertFalse(output.finalFile.exists())
        assertTrue(output.tempFile.exists())
    }

    @Test
    fun promoteRejectsMissingFooterAndKeepsTemp() {
        val output = ReplayOutput(temp.root, "trunc.replay.pb")
        output.tempFile.writeBytes(incompleteAsrpWithoutFooter())
        val promote = AtomicReplayFileWriter(maxFileBytes = 1024L * 1024L)
            .promoteStaged(output.tempFile, output)
        assertTrue(promote.isFailure)
        assertFalse(output.finalFile.exists())
        assertTrue(output.tempFile.exists())
    }
}

class ProtoReplayIntegrityCheckerTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun acceptsFinishedAsrpWithFullSnapshot() {
        val file = temp.newFile("ok.replay.pb")
        file.writeBytes(encodeProto(validProtoDocument()))
        val report = ProtoReplayIntegrityChecker(1024 * 1024).check(file).getOrThrow()
        assertTrue(report.fullSnapshotCount >= 1)
        assertTrue(report.fileBytes > 0)
        assertEquals(64, report.fileSha256.length)
    }

    @Test
    fun rejectsMissingFooter() {
        val file = temp.newFile("no-footer.replay.pb")
        file.writeBytes(incompleteAsrpWithoutFooter())
        val result = ProtoReplayIntegrityChecker(1024 * 1024).check(file)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("footer"))
    }

    @Test
    fun rejectsOversizedFile() {
        val file = temp.newFile("big.replay.pb")
        file.writeBytes(encodeProto(validProtoDocument()))
        val result = ProtoReplayIntegrityChecker(maxFileBytes = 8).check(file)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("maxFileBytes"))
    }

    @Test
    fun rejectsInvalidMagic() {
        val file = temp.newFile("bad.replay.pb")
        file.writeBytes("JSON{".toByteArray())
        assertTrue(ProtoReplayIntegrityChecker(1024 * 1024).check(file).isFailure)
    }
}

internal fun validProtoDocument(): ReplayDocument =
    ReplayDocument(
        format = ReplayWriterValidator.FORMAT,
        version = ReplayWriterValidator.VERSION,
        header = ReplayHeader(
            createdAtMs = 1L,
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            density = 2.0,
            orientation = "portrait",
            recorderVersion = "0.1.2",
        ),
        frames = listOf(
            FullSnapshotFrame(
                timestampMs = 0L,
                screenId = "home",
                nodes = listOf(
                    ReplayNode(
                        id = 1L,
                        type = "container",
                        left = 0.0,
                        top = 0.0,
                        right = 10.0,
                        bottom = 10.0,
                        visibility = "visible",
                        alpha = 1.0,
                    ),
                ),
            ),
        ),
        events = emptyList(),
        resources = emptyList(),
    )

internal fun encodeProto(document: ReplayDocument, runId: String = "proto-test"): ByteArray =
    ByteArrayOutputStream().use { out ->
        ProtoFramedDocumentCodec.encode(document, out, runId = runId)
        out.toByteArray()
    }

internal fun writeProtoTemp(output: ReplayOutput, document: ReplayDocument) {
    output.directory.mkdirs()
    output.tempFile.writeBytes(encodeProto(document))
}

/** Magic + header + one FULL_SNAPSHOT chunk; no FOOTER (crash before finalize). */
internal fun incompleteAsrpWithoutFooter(): ByteArray =
    ByteArrayOutputStream().use { raw ->
        ProtoChunkWriter(raw).use { writer ->
            writer.writeHeader(
                `fun`.abbas.replay.protocol.v1.ReplayContainerHeader.newBuilder()
                    .setFormat(ProtocolConstants.FORMAT)
                    .setVersion(ProtocolConstants.VERSION)
                    .setCreatedAtMs(1L)
                    .setScreenWidthPx(1080)
                    .setScreenHeightPx(2400)
                    .setDensity(2.0)
                    .setOrientation("portrait")
                    .setRecorderVersion("0.1.2")
                    .setContainerVersion(ProtocolConstants.CONTAINER_VERSION)
                    .setProtocolVersion(ProtocolConstants.PROTOCOL_VERSION)
                    .build(),
            )
            writer.writeChunk(
                type = ChunkType.FULL_SNAPSHOT,
                payload = byteArrayOf(1, 2, 3, 4),
                firstTimestampMs = 0L,
                lastTimestampMs = 0L,
            )
        }
        raw.toByteArray()
    }
