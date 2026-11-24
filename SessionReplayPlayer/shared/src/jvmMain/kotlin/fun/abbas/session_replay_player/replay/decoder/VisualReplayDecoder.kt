package `fun`.abbas.session_replay_player.replay.decoder

import `fun`.abbas.session_replay_player.replay.model.*
import kotlinx.serialization.json.*
import java.io.*
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.Inflater

/** Native VSC2 reader. Reconstructs renderer primitives from this file alone. */
object VisualReplayDecoder {
    private val json=Json { ignoreUnknownKeys=true }
    fun decode(file: File,maxBytes: Long=JsonReplayDecoder.DEFAULT_MAX_FILE_BYTES): Result<ReplayDocument> = runCatching {
        require(file.length() in 4..maxBytes)
        var header: ReplayHeader?=null
        val frames=mutableListOf<ReplayFrame>(); val events=mutableListOf<ReplayEvent>()
        val resources=mutableListOf<ReplayResource>(); val hashes=hashMapOf<String,String>()
        var ended=false; var consumed=4L; var decodedItems=0L; var previousTimestamp=-1L
        DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
            require(input.readInt()==0x56534332)
            while(consumed<file.length()) {
                require(!ended && file.length()-consumed>=14)
                val type=input.readUnsignedByte();val codec=input.readUnsignedByte()
                val rawSize=input.readInt();val size=input.readInt();val crc=input.readInt()
                require(rawSize in 0..32*1024*1024 && size in 0..32*1024*1024 && size<=file.length()-consumed-14)
                val stored=ByteArray(size);input.readFully(stored);consumed+=14+size
                val raw=when(codec) {
                    0 -> stored
                    1 -> {
                        val inflater=Inflater()
                        try {
                            inflater.setInput(stored);val buffer=ByteArray(rawSize+1);var count=0
                            while(!inflater.finished() && count<buffer.size) {
                                val n=inflater.inflate(buffer,count,buffer.size-count)
                                require(n>0 || inflater.finished());count+=n
                            }
                            require(inflater.finished() && inflater.remaining==0 && count==rawSize);buffer.copyOf(count)
                        } finally { inflater.end() }
                    }
                    else -> error("Unknown VSC2 codec")
                }
                require(raw.size==rawSize && CRC32().apply { update(raw) }.value.toInt()==crc)
                require(type==0 || header!=null)
                when(type) {
                    0 -> { require(header==null);header=json.decodeFromString(ReplayHeader.serializer(),String(raw,Charsets.UTF_8)) }
                    2 -> DataInputStream(raw.inputStream()).use { resource ->
                        val length=resource.readInt();require(length in 0..raw.size-4)
                        val meta=ByteArray(length);resource.readFully(meta)
                        val value=json.decodeFromString(ReplayResource.serializer(),String(meta,Charsets.UTF_8))
                        val bytes=resource.readBytes()
                        if(bytes.isNotEmpty()) {
                            val hash=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                            require(value.sha256==hash && value.byteSize==bytes.size.toLong())
                            hashes[hash]=Base64.getEncoder().encodeToString(bytes)
                        }
                        resources.add(value)
                    }
                    3 -> {
                        val value=json.parseToJsonElement(String(raw,Charsets.UTF_8))
                        for(event in if(value is JsonArray) value else listOf(value)) events.add(json.decodeFromJsonElement(ReplayEvent.serializer(),event))
                    }
                    1 -> {
                        val segment=json.parseToJsonElement(String(raw,Charsets.UTF_8)).jsonArray;require(segment.size==3)
                        val styles=segment[0].jsonArray;val clips=segment[1].jsonArray;val records=segment[2].jsonArray
                        require(records.isNotEmpty() && records.size<=32)
                        clips.forEachIndexed { index,c -> require(c.jsonArray.size==5 && c.jsonArray[0].jsonPrimitive.int in -1 until index) }
                        val state=linkedMapOf<String,JsonArray>();var order=mutableListOf<String>();var info: JsonArray?=null
                        records.forEachIndexed { index,record ->
                            val r=record.jsonArray;val ts=r[0].jsonPrimitive.long;val operations=r[1].jsonArray
                            require(ts>=0 && ts>=previousTimestamp);previousTimestamp=ts
                            if(index==0) require(operations.isNotEmpty() && operations.first().jsonArray[0].jsonPrimitive.int==0 && r[2]!=JsonNull)
                            if(r[2]!=JsonNull) info=r[2].jsonArray
                            for(operation in operations) {
                                val op=operation.jsonArray
                                when(op[0].jsonPrimitive.int) {
                                    0 -> { state.clear();order.clear();for(item in op[1].jsonArray) { val a=item.jsonArray;val id=a[0].jsonPrimitive.content;require(!state.containsKey(id));state[id]=a;order.add(id) } }
                                    1 -> { val a=op[1].jsonArray;val id=a[0].jsonPrimitive.content;if(!state.containsKey(id)) order.add(id);state[id]=a }
                                    2 -> op[1].jsonArray.forEach { val id=it.jsonPrimitive.content;require(state.remove(id)!=null);order.remove(id) }
                                    4 -> op[1].jsonArray.forEach { id ->
                                        val key=id.jsonPrimitive.content;val old=state.getValue(key)
                                        val dx=op[2].jsonPrimitive.double;val dy=op[3].jsonPrimitive.double
                                        require(dx.isFinite() && dy.isFinite())
                                        state[key]=JsonArray(old.mapIndexed { i,v -> if(i in 2..5) JsonPrimitive(v.jsonPrimitive.double+if(i==2 || i==4) dx else dy) else v })
                                    }
                                    5 -> order=op[1].jsonArray.map { it.jsonPrimitive.content }.toMutableList()
                                    else -> error("Unknown VSC2 operation")
                                }
                            }
                            require(order.toSet()==state.keys && order.size==state.size)
                            val layers=requireNotNull(info).map { json.decodeFromJsonElement(ReplayWindowSnapshot.serializer(),it) }
                            val layerNodes=List(layers.size) { mutableListOf<ReplayNode>() };var nextId=1L
                            for(id in order) {
                                val item=state.getValue(id);require(item.size==8)
                                val style=styles[item[1].jsonPrimitive.int].jsonArray;require(style.size==5)
                                val layer=item[7].jsonPrimitive.int;require(layer in layers.indices)
                                var clipId=item[6].jsonPrimitive.int;require(clipId in -1 until clips.size)
                                val chain=mutableListOf<JsonArray>()
                                while(clipId>=0) { require(chain.size<=256);val clip=clips[clipId].jsonArray;chain.add(clip);clipId=clip[0].jsonPrimitive.int }
                                var parent: Long?=null
                                for(c in chain.asReversed()) {
                                    layerNodes[layer].add(ReplayNode(nextId,parent,"container",c[1].jsonPrimitive.double,c[2].jsonPrimitive.double,c[3].jsonPrimitive.double,c[4].jsonPrimitive.double,"visible",1.0,children=listOf(nextId+1)))
                                    parent=nextId++
                                }
                                layerNodes[layer].add(ReplayNode(nextId++,parent,style[0].jsonPrimitive.content,item[2].jsonPrimitive.double,item[3].jsonPrimitive.double,item[4].jsonPrimitive.double,item[5].jsonPrimitive.double,"visible",style[4].jsonPrimitive.double,
                                    text=style[1].jsonPrimitive.contentOrNull,resourceId=style[2].jsonPrimitive.contentOrNull,backgroundColorArgb=style[3].jsonPrimitive.longOrNull))
                            }
                            decodedItems+=nextId-1;require(decodedItems<=2_000_000) { "Visual replay decoded node budget exceeded" }
                            frames.add(SceneSnapshotFrame(ts,layers.mapIndexed { i,layer -> layer.copy(nodes=layerNodes[i]) }))
                        }
                    }
                    255 -> { require(raw.isEmpty());ended=true }
                    else -> error("Unknown VSC2 chunk")
                }
            }
        }
        require(ended && frames.isNotEmpty() && events.any { it.type=="recordingStopped" })
        val resolved=resources.map { it.copy(data=hashes[it.sha256] ?: error("Missing VSC2 asset bytes")) }
        ReplayDocument("android-session-replay",2,requireNotNull(header),frames,events,resolved)
    }
}
