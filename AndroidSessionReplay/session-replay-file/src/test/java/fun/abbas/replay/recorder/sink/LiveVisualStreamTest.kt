package `fun`.abbas.replay.recorder.sink

import `fun`.abbas.replay.recorder.writer.model.*
import org.junit.Test
import org.junit.Assert.*
import java.io.*
import java.util.zip.*
import kotlinx.serialization.json.*

class LiveVisualStreamTest {
    @Test fun independentSegmentsAndSharedTranslation() {
        val file=File.createTempFile("visual-stream", ".vsc2")
        try {
            LiveVisualStream(file).use { stream ->
                stream.header(ReplayHeader(0,1000,1000,1.0,"portrait","test"))
                repeat(40) { frame ->
                    val nodes=(1L..5L).map { id -> ReplayNode(id=id,type="text",left=frame.toDouble(),top=id*30.0,right=frame+100.0,bottom=id*30.0+20,visibility="visible",alpha=1.0,text="same") }
                    stream.scene(frame*100L,listOf(ReplayWindowSnapshot("main",nodes=nodes)))
                }
            }
            val segments=mutableListOf<JsonArray>()
            DataInputStream(file.inputStream()).use { input ->
                assertEquals(0x56534332,input.readInt())
                while(input.available()>0) {
                    val type=input.readUnsignedByte(); val codec=input.readUnsignedByte()
                    val rawSize=input.readInt(); val size=input.readInt(); val crc=input.readInt()
                    val payload=ByteArray(size); input.readFully(payload)
                    val raw=if(codec==1) InflaterInputStream(payload.inputStream()).readBytes() else payload
                    assertEquals(rawSize,raw.size); assertEquals(crc,CRC32().apply { update(raw) }.value.toInt())
                    if(type==1) segments.add(Json.parseToJsonElement(String(raw)).jsonArray)
                }
            }
            assertEquals(2,segments.size)
            for(segment in segments) {
                val records=segment[2].jsonArray
                assertEquals(0,records[0].jsonArray[1].jsonArray[0].jsonArray[0].jsonPrimitive.int)
                assertTrue(records.drop(1).any { record -> record.jsonArray[1].jsonArray.any { it.jsonArray[0].jsonPrimitive.int==4 } })
                assertEquals(1,segment[0].jsonArray.size)
            }
        } finally { file.delete(); File(file.path+".stats.json").delete() }
    }
}
