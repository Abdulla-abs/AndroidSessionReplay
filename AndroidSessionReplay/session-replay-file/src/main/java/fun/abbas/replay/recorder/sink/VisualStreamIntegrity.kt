package `fun`.abbas.replay.recorder.sink

import java.io.*
import java.security.MessageDigest
import java.util.zip.*
import kotlinx.serialization.json.*

/** Bounded chunk validation before atomic promotion; never loads a whole recording. */
object VisualStreamIntegrity {
    fun check(file: File,maxBytes: Long): Result<Unit> = runCatching {
        require(file.length() in 4..maxBytes)
        var header=false; var ended=false; var frames=0; var stopped=false
        var consumed=4L
        DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
            require(input.readInt()==0x56534332)
            while(consumed<file.length()) {
                require(!ended && file.length()-consumed>=14)
                val type=input.readUnsignedByte(); val codec=input.readUnsignedByte()
                val rawSize=input.readInt(); val size=input.readInt(); val crc=input.readInt()
                require(rawSize in 0..32*1024*1024 && size in 0..32*1024*1024 && size<=file.length()-consumed-14)
                val payload=ByteArray(size); input.readFully(payload); consumed+=14+size
                val raw=when(codec) {
                    0 -> payload
                    1 -> {
                        val inflater=Inflater()
                        try {
                            inflater.setInput(payload)
                            val bytes=ByteArray(rawSize+1); var count=0
                            while(!inflater.finished() && count<bytes.size) {
                                val read=inflater.inflate(bytes,count,bytes.size-count)
                                require(read>0 || inflater.finished()) { "Invalid compressed chunk" }; count+=read
                            }
                            require(inflater.finished() && inflater.remaining==0 && count==rawSize)
                            bytes.copyOf(rawSize)
                        } finally { inflater.end() }
                    }
                    else -> error("Unknown visual compression")
                }
                require(raw.size==rawSize && CRC32().apply { update(raw) }.value.toInt()==crc)
                require(type==0 || header)
                when(type) {
                    0 -> { require(!header); Json.parseToJsonElement(String(raw)).jsonObject; header=true }
                    1 -> {
                        val segment=Json.parseToJsonElement(String(raw)).jsonArray; require(segment.size==3)
                        val records=segment[2].jsonArray; require(records.isNotEmpty() && records.size<=32)
                        require(records.first().jsonArray[1].jsonArray.first().jsonArray[0].jsonPrimitive.int==0)
                        segment[1].jsonArray.forEachIndexed { index,c -> require(c.jsonArray[0].jsonPrimitive.int in -1 until index) }
                        frames+=records.size
                    }
                    2 -> DataInputStream(raw.inputStream()).use { resource ->
                        val length=resource.readInt(); require(length in 0..raw.size-4)
                        val meta=ByteArray(length);resource.readFully(meta)
                        val value=Json.parseToJsonElement(String(meta)).jsonObject
                        val bytes=resource.readBytes()
                        if(bytes.isNotEmpty()) {
                            val hash=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                            require(hash==value.getValue("sha256").jsonPrimitive.content)
                            require(bytes.size.toLong()==value.getValue("byteSize").jsonPrimitive.long)
                        }
                    }
                    3 -> {
                        val value=Json.parseToJsonElement(String(raw))
                        val events=if(value is JsonArray) value else listOf(value)
                        stopped=stopped || events.any { it.jsonObject["type"]?.jsonPrimitive?.content=="recordingStopped" }
                    }
                    255 -> { require(raw.isEmpty()); ended=true }
                    else -> error("Unknown visual chunk")
                }
            }
        }
        require(header && ended && frames>0 && stopped) { "Incomplete visual recording" }
    }
}
