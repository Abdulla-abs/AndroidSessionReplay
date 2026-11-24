package `fun`.abbas.replay.recorder.sink

import `fun`.abbas.replay.recorder.api.replayTrace
import `fun`.abbas.replay.recorder.api.RecordingStopReason
import `fun`.abbas.replay.recorder.writer.model.*
import kotlinx.serialization.json.*
import java.io.*
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** Experimental paired-output probe. Configure before start; never enabled by default.
 * The reference sink is still running: these timings are incremental overhead, not a
 * visual-only recorder benchmark. No production format/crypto/recovery contract is changed.
 */
object LiveVisualProbe {
    @Volatile var factory: (() -> LiveVisualStream)? = null
    fun wrap(sink: RecordingReplaySink): RecordingReplaySink =
        factory?.invoke()?.let { ProbeSink(sink, it) } ?: sink
    fun scene(sink: RecordingReplaySink, timestamp: Long, windows: List<ReplayWindowSnapshot>) {
        if (sink is ProbeSink) sink.stream.scene(timestamp, windows)
    }
    private class ProbeSink(val delegate: RecordingReplaySink, val stream: LiveVisualStream) : RecordingReplaySink by delegate {
        override fun open(header: ReplayHeader) { delegate.open(header); stream.header(header) }
        override fun append(message: ReplayMessage): `fun`.abbas.replay.recorder.writer.BudgetAppendResult {
            val result = delegate.append(message)
            if (result is `fun`.abbas.replay.recorder.writer.BudgetAppendResult.Accepted) when(message) {
                is ReplayMessage.Resource -> stream.resource(message.value)
                else -> Unit
            }
            return result
        }
        override fun tryAddEvent(type: String, timestampMs: Long, payload: JsonElement?, reserveHeadroom: Boolean): `fun`.abbas.replay.recorder.writer.BudgetAppendResult {
            val result = delegate.tryAddEvent(type, timestampMs, payload, reserveHeadroom)
            if (result is `fun`.abbas.replay.recorder.writer.BudgetAppendResult.Accepted) stream.event(ReplayEvent(type,timestampMs,payload))
            return result
        }
        override fun close(reason: RecordingStopReason): SinkResult {
            stream.close()
            return delegate.close(reason)
        }
        override fun ensureRecordingStopped(reason: RecordingStopReason, timestampMs: Long): `fun`.abbas.replay.recorder.writer.BudgetAppendResult {
            val existed=delegate.hasRecordingStopped
            val result=delegate.ensureRecordingStopped(reason,timestampMs)
            if(!existed && result is `fun`.abbas.replay.recorder.writer.BudgetAppendResult.Accepted)
                stream.event(ReplayEvent("recordingStopped",timestampMs,JsonObject(mapOf("reason" to JsonPrimitive(reason.wireValue())))))
            return result
        }
    }
}

/** VSC2 research stream: independent <=32-frame segments with local style/clip tables.
 * Resource bytes are written immediately, never retained in the encoder's dictionaries.
 * Coordinates/alpha are lossless; compression is off the UI thread.
 */
class LiveVisualStream(private val file: File, private val level: Int = 6, private val losslessWebp: Boolean = true, private val maxBytes: Long = Long.MAX_VALUE) : Closeable {
    private val fileStream = FileOutputStream(file)
    private val out = DataOutputStream(BufferedOutputStream(fileStream))
    private val json = Json { encodeDefaults = true }
    private val styles = linkedMapOf<JsonArray, Int>()
    private val clips = linkedMapOf<JsonArray, Int>()
    private val records = mutableListOf<JsonElement>()
    private val events = mutableListOf<JsonElement>()
    private var eventBytes = 0
    private var previous = linkedMapOf<String, JsonArray>()
    private var segmentStart = 0L
    private var previousInfo: JsonElement? = null
    private val hashes = hashSetOf<String>()
    private val resourceAliases = hashMapOf<String, ReplayResource>()
    var frames = 0; private set
    var encodeNanos = 0L; private set
    var compressNanos = 0L; private set
    var rawBytes = 0L; private set
    var resourceBytes = 0L; private set
    var peakSegmentBytes = 0; private set
    private var lastImageCount=0
    private var lastResolvedImageCount=0
    private var segmentBytes = 0
    var storedBytes = 4L; private set
    val estimatedBytes: Long get() = storedBytes + segmentBytes + eventBytes
    private var closed = false
    init { require(level in 0..9); out.writeBytes("VSC2") }
    private fun a(vararg values: Any?): JsonArray = JsonArray(values.map { v -> when(v) {
        null -> JsonNull
        is JsonElement -> v
        is String -> JsonPrimitive(v)
        is Number -> JsonPrimitive(v)
        is Boolean -> JsonPrimitive(v)
        else -> error("Unsupported value $v")
    } })
    // Count encoded characters without serializing each complete scene a second time.
    private fun quotedSize(value: String): Int = 2 + value.sumOf { c ->
        when (c) {
            '"', '\\', '\b', '\u000C', '\n', '\r', '\t' -> 2
            in '\u0000'..'\u001F' -> 6
            else -> 1
        }
    }
    private fun encodedSize(value: JsonElement): Int = when (value) {
        is JsonArray -> 2 + (value.size - 1).coerceAtLeast(0) + value.sumOf(::encodedSize)
        is JsonObject -> 2 + (value.size - 1).coerceAtLeast(0) + value.entries.sumOf { quotedSize(it.key) + 1 + encodedSize(it.value) }
        is JsonPrimitive -> if (value.isString) quotedSize(value.content) else value.content.length
    }
    private fun chunk(type: Int, raw: ByteArray, compress: Boolean = true) = replayTrace("Replay.chunk") {
        val start = System.nanoTime()
        val compressed = if (compress && level > 0) ByteArrayOutputStream().also { buffer ->
            val deflater = Deflater(level)
            try { DeflaterOutputStream(buffer, deflater).use { it.write(raw) } } finally { deflater.end() }
        }.toByteArray() else raw
        val useCompressed = compressed.size < raw.size
        val payload = if (useCompressed) compressed else raw
        require(raw.size <= 32*1024*1024) { "Visual chunk exceeds hard 32 MiB limit" }
        require(storedBytes+14+payload.size <= maxBytes) { "Visual stream exceeds maxFileBytes=$maxBytes" }
        compressNanos += System.nanoTime() - start
        out.writeByte(type); out.writeByte(if(useCompressed) 1 else 0)
        out.writeInt(raw.size); out.writeInt(payload.size)
        out.writeInt(CRC32().apply { update(raw) }.value.toInt()); out.write(payload)
        storedBytes += 14+payload.size
        rawBytes += raw.size
    }
    fun header(value: ReplayHeader) = chunk(0, json.encodeToString(ReplayHeader.serializer(), value).toByteArray())
    fun event(value: ReplayEvent) {
        val element=json.encodeToJsonElement(ReplayEvent.serializer(),value)
        events.add(element); eventBytes+=encodedSize(element)*2
        if(events.size>=64 || eventBytes>=16*1024) flushEvents()
    }
    private fun flushEvents() {
        if(events.isEmpty()) return
        chunk(3,JsonArray(events).toString().toByteArray())
        events.clear(); eventBytes=0
    }
    fun resource(value: ReplayResource) {
        var data = value.data?.let { Base64.getDecoder().decode(it) } ?: byteArrayOf()
        var metadata=value
        if(data.isEmpty()) metadata=value.sha256?.let(resourceAliases::get)?.copy(id=value.id) ?: value
        if(data.isNotEmpty() && losslessWebp && android.os.Build.VERSION.SDK_INT>=30 && value.mimeType=="image/png") {
            val bitmap=android.graphics.BitmapFactory.decodeByteArray(data,0,data.size)
            if(bitmap!=null) try {
                val buffer=ByteArrayOutputStream()
                if(bitmap.compress(android.graphics.Bitmap.CompressFormat.WEBP_LOSSLESS,60,buffer) && buffer.size()<data.size) {
                    data=buffer.toByteArray(); metadata=value.copy(mimeType="image/webp",byteSize=data.size.toLong())
                }
            } finally { bitmap.recycle() }
        }
        val hash = if(data.isNotEmpty()) MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) } else metadata.sha256
        metadata=metadata.copy(data=null,sha256=hash)
        value.sha256?.let { resourceAliases[it]=metadata }
        val bytes = if(data.isNotEmpty() && hashes.add(requireNotNull(hash))) data else byteArrayOf()
        val meta = json.encodeToString(ReplayResource.serializer(),metadata).toByteArray()
        val raw = ByteArrayOutputStream().also { b -> DataOutputStream(b).apply { writeInt(meta.size); write(meta); write(bytes) } }.toByteArray()
        resourceBytes += bytes.size
        chunk(2,raw,false)
    }
    fun scene(timestamp: Long, windows: List<ReplayWindowSnapshot>) = replayTrace("Replay.visualScene") {
        val start = System.nanoTime()
        if (records.isNotEmpty() && (records.size >= 32 || timestamp - segmentStart >= 3000 || segmentBytes >= 256*1024)) segment()
        if(records.isEmpty()) segmentStart = timestamp
        val items = linkedMapOf<String, JsonArray>()
        var imageCount=0;var resolvedImageCount=0
        windows.forEachIndexed { layer, window ->
            val nodes = window.nodes.associateBy { it.id }
            val visited = hashSetOf<Long>()
            fun visit(id: Long, alpha: Float, clip: DoubleArray, ancestor: Int, depth: Int) {
                if(depth > 256 || !visited.add(id)) return
                val n = nodes[id] ?: return
                if(n.visibility != "visible") return
                val opacity = (alpha*n.alpha.toFloat()).coerceIn(0f,1f)
                val box = doubleArrayOf(maxOf(n.left,clip[0]),maxOf(n.top,clip[1]),minOf(n.right,clip[2]),minOf(n.bottom,clip[3]))
                if(opacity <= 0f || box[2]<=box[0] || box[3]<=box[1]) return
                val type = n.type.lowercase()
                if((type != "container" && type != "view" && type != "recyclerview") || n.backgroundColorArgb != null) {
                    if(n.type=="image") { imageCount++;if(n.resourceId!=null) resolvedImageCount++ }
                    val style = a(n.type,n.text,n.resourceId,n.backgroundColorArgb,opacity.toDouble())
                    val styleId = styles.getOrPut(style) { styles.size }
                    val key = "$layer:${n.id}"
                    items[key] = a(key,styleId,n.left,n.top,n.right,n.bottom,ancestor,layer)
                }
                if(n.children.isNotEmpty()) {
                    val program = a(ancestor,box[0],box[1],box[2],box[3])
                    val next = clips.getOrPut(program) { clips.size }
                    n.children.forEach { visit(it,opacity,box,next,depth+1) }
                }
            }
            window.nodes.forEach { if (it.parentId == null) visit(it.id,1f,doubleArrayOf(-1e30,-1e30,1e30,1e30),-1,0) }
        }
        val info = JsonArray(windows.map { json.encodeToJsonElement(ReplayWindowSnapshot.serializer(),it.copy(nodes=emptyList())).jsonObject.let { obj -> JsonObject(obj.filterKeys { it != "nodes" }) } })
        lastImageCount=imageCount;lastResolvedImageCount=resolvedImageCount
        val ops = mutableListOf<JsonElement>()
        if(records.isEmpty()) ops.add(a(0,JsonArray(items.values.toList()))) else {
            val removed = previous.keys - items.keys
            if(removed.isNotEmpty()) ops.add(a(2,JsonArray(removed.map(::JsonPrimitive))))
            val moved = mutableSetOf<String>()
            val groups = linkedMapOf<Pair<Double,Double>,MutableList<String>>()
            items.forEach { (id,item) ->
                val old = previous[id]
                if(old != null && old[1]==item[1] && old[7]==item[7]) {
                    val dx = item[2].jsonPrimitive.double-old[2].jsonPrimitive.double
                    val dy = item[3].jsonPrimitive.double-old[3].jsonPrimitive.double
                    if((dx!=0.0 || dy!=0.0) && old[4].jsonPrimitive.double+dx==item[4].jsonPrimitive.double && old[5].jsonPrimitive.double+dy==item[5].jsonPrimitive.double)
                        groups.getOrPut(dx to dy) { mutableListOf() }.add(id)
                }
            }
            groups.forEach { (delta,ids) -> if(ids.size >= 3) {
                ops.add(a(4,JsonArray(ids.map(::JsonPrimitive)),delta.first,delta.second)); moved.addAll(ids)
            } }
            items.forEach { (id,item) ->
                var old = previous[id]
                if(old != null && id in moved) old = JsonArray(old.mapIndexed { i,v -> if(i in 2..5) item[i] else v })
                if(old != item) ops.add(a(1,item))
            }
            if(previous.keys.toList()!=items.keys.toList()) ops.add(a(5,JsonArray(items.keys.map(::JsonPrimitive))))
        }
        val record = a(timestamp,JsonArray(ops),if(info != previousInfo) info else null)
        records.add(record); segmentBytes += encodedSize(record)*2
        previous = items; previousInfo=info; frames++
        encodeNanos += System.nanoTime()-start
    }
    private fun segment() {
        if(records.isEmpty()) return
        val raw = a(JsonArray(styles.keys.toList()),JsonArray(clips.keys.toList()),JsonArray(records)).toString().toByteArray()
        peakSegmentBytes=maxOf(peakSegmentBytes,raw.size); chunk(1,raw)
        flushEvents()
        records.clear(); styles.clear(); clips.clear(); previous.clear(); previousInfo=null; segmentBytes=0
        out.flush()
    }
    fun flush() = out.flush()
    fun abort() { if(!closed) { closed=true; out.close() } }
    override fun close() {
        if(closed) return
        closed=true
        try {
        segment(); flushEvents(); chunk(255,byteArrayOf(),false); out.flush(); fileStream.fd.sync(); out.close()
        File(file.path+".stats.json").writeText("""{"frames":$frames,"encodeMs":${encodeNanos/1e6},"compressMs":${compressNanos/1e6},"rawBytes":$rawBytes,"resourceBytes":$resourceBytes,"peakSegmentBytes":$peakSegmentBytes,"bytes":${file.length()},"level":$level,"lastImageCount":$lastImageCount,"lastResolvedImageCount":$lastResolvedImageCount}""")
        } finally { out.close() }
    }
}
