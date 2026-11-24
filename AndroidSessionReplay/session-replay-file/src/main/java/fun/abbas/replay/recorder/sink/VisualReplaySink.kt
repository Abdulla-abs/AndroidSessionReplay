package `fun`.abbas.replay.recorder.sink

import `fun`.abbas.replay.recorder.api.*
import `fun`.abbas.replay.recorder.writer.*
import `fun`.abbas.replay.recorder.writer.model.*
import kotlinx.serialization.json.*
import java.io.File

/** Standalone writer: no reference sink, no old JSON/Protobuf encoding or resource retention. */
class VisualReplaySink(private val output: ReplayOutput, private val maxBytes: Long, maxDurationMs: Long) : RecordingReplaySink {
    private lateinit var stream: LiveVisualStream
    private val timeline=TimelineNormalizer(maxDurationMs)
    override var frameCount=0; private set
    override var eventCount=0; private set
    override var failure: RecorderWriteFailure?=null; private set
    override val estimatedDocumentBytes: Long get()=if(::stream.isInitialized) stream.estimatedBytes else 0
    override val hasFullSnapshot: Boolean get()=frameCount>0
    override var hasRecordingStopped=false; private set
    override fun markFailed(message: String,cause: Throwable?) { if(failure==null) failure=RecorderWriteFailure(message,cause) }
    override fun open(header: ReplayHeader) {
        check(output.isVisual)
        output.directory.mkdirs()
        stream=LiveVisualStream(output.tempFile,level=6,losslessWebp=false,maxBytes=maxBytes)
        stream.header(header)
    }
    private fun write(action: () -> Unit): BudgetAppendResult {
        if(failure==null) try { action() } catch(e: Exception) { markFailed(e.message ?: "Visual write failed",e) }
        return BudgetAppendResult.Accepted(estimatedDocumentBytes)
    }
    override fun append(message: ReplayMessage): BudgetAppendResult = when(message) {
        is ReplayMessage.Resource -> write { stream.resource(message.value) }
        is ReplayMessage.Event -> tryAddEvent(message.value.type,message.value.timestampMs,message.value.payload)
        is ReplayMessage.Frame -> when(val f=message.value) {
            is SceneSnapshotFrame -> tryAddSceneSnapshot(f.timestampMs,f.windows)
            is FullSnapshotFrame -> tryAddFullSnapshot(f.timestampMs,f.screenId,f.nodes,f.windowId)
            else -> write { error("Visual sink requires resolved scenes") }
        }
    }
    override fun tryAddFullSnapshot(timestampMs: Long,screenId: String?,nodes: List<ReplayNode>,windowId: String?,reserveHeadroom: Boolean)=
        tryAddSceneSnapshot(timestampMs,listOf(ReplayWindowSnapshot(windowId ?: screenId ?: "main",nodes=nodes)),reserveHeadroom)
    override fun tryAddSceneSnapshot(timestampMs: Long,windows: List<ReplayWindowSnapshot>,reserveHeadroom: Boolean)=write {
        stream.scene(timeline.normalizeFrame(timestampMs),windows); frameCount++
    }
    override fun tryAddEvent(type: String,timestampMs: Long,payload: JsonElement?,reserveHeadroom: Boolean)=write {
        stream.event(ReplayEvent(type,timeline.normalizeEvent(timestampMs),payload)); eventCount++
        if(type=="recordingStopped") hasRecordingStopped=true
    }
    override fun ensureRecordingStopped(reason: RecordingStopReason,timestampMs: Long): BudgetAppendResult =
        if(hasRecordingStopped) BudgetAppendResult.Accepted(estimatedDocumentBytes) else tryAddEvent("recordingStopped",timestampMs,buildJsonObject { put("reason",reason.wireValue()) },false)
    override fun flush() { if(::stream.isInitialized && failure==null) write { stream.flush() } }
    override fun close(reason: RecordingStopReason): SinkResult {
        if(failure==null) write { require(hasFullSnapshot && hasRecordingStopped); stream.close() }
        if(failure!=null) { if(::stream.isInitialized) stream.abort(); return SinkResult.Failure(failure!!,estimatedDocumentBytes,hasFullSnapshot) }
        return SinkResult.Success(output.tempFile,null,frameCount,eventCount,output.tempFile.length(),output.tempFile.length())
    }
    override fun discardWorkDir() {
        val stats=File(output.tempFile.path+".stats.json")
        if(stats.exists()) stats.renameTo(File(output.finalFile.path+".stats.json"))
    }
}
