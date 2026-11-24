package `fun`.abbas.replay.performance

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.util.zip.*
import kotlin.math.log10

/** Device microbenchmark on payloads from the live capture, not desktop CPU timings. */
@RunWith(AndroidJUnit4::class)
class VisualCodecInstrumentedTest {
    @Test fun compareCapturedPayloadCodecs() {
        org.junit.Assume.assumeTrue("Explicit WebP lossless API requires API 30", android.os.Build.VERSION.SDK_INT >= 30)
        val context=ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir=File(context.filesDir,"visual-live")
        val files=dir.listFiles()!!.filter { it.name.endsWith("paired-1-0.vsc2") }
        assertEquals(3,files.size)
        val result=JSONArray()
        val assets=linkedMapOf<String,ByteArray>()
        for(file in files) {
            val segments=mutableListOf<ByteArray>()
            DataInputStream(file.inputStream()).use { input ->
                assertEquals(0x56534332,input.readInt())
                while(input.available()>0) {
                    val type=input.readUnsignedByte(); val codec=input.readUnsignedByte()
                    val rawSize=input.readInt(); val size=input.readInt(); input.readInt()
                    val payload=ByteArray(size); input.readFully(payload)
                    val raw=if(codec==1) InflaterInputStream(payload.inputStream()).readBytes() else payload
                    assertEquals(rawSize,raw.size)
                    if(type==1) segments.add(raw)
                    if(type==2) DataInputStream(raw.inputStream()).use { r ->
                        val length=r.readInt(); val meta=ByteArray(length); r.readFully(meta)
                        val bytes=r.readBytes()
                        if(bytes.isNotEmpty()) assets[JSONObject(String(meta)).getString("sha256")]=bytes
                    }
                }
            }
            for(level in listOf(1,3,6,9)) {
                val times=mutableListOf<Double>(); var bytes=0
                repeat(15) { iteration ->
                    val start=System.nanoTime(); var size=0
                    for(raw in segments) {
                        val buffer=ByteArrayOutputStream(); val deflater=Deflater(level)
                        try { DeflaterOutputStream(buffer,deflater).use { it.write(raw) } } finally { deflater.end() }
                        size+=buffer.size()
                    }
                    if(iteration>=5) times.add((System.nanoTime()-start)/1e6)
                    bytes=size
                }
                result.put(JSONObject().put("kind","scene").put("file",file.name).put("codec","zlib-$level").put("bytes",bytes).put("encodeMs",JSONArray(times)))
            }
        }
        for((hash,raw) in assets) {
            val bitmap=BitmapFactory.decodeByteArray(raw,0,raw.size)
            val original=IntArray(bitmap.width*bitmap.height); bitmap.getPixels(original,0,bitmap.width,0,0,bitmap.width,bitmap.height)
            val formats=listOf(Triple("png",Bitmap.CompressFormat.PNG,100),Triple("webp-lossless",Bitmap.CompressFormat.WEBP_LOSSLESS,60),Triple("webp-80",Bitmap.CompressFormat.WEBP_LOSSY,80),Triple("jpeg-80",Bitmap.CompressFormat.JPEG,80))
            for((label,format,quality) in formats) {
                val times=mutableListOf<Double>(); var encoded=byteArrayOf()
                repeat(8) { iteration ->
                    val buffer=ByteArrayOutputStream(); val start=System.nanoTime()
                    assertTrue(bitmap.compress(format,quality,buffer))
                    val ms=(System.nanoTime()-start)/1e6
                    encoded=buffer.toByteArray()
                    if(iteration>=3) times.add(ms)
                }
                val decoded=BitmapFactory.decodeByteArray(encoded,0,encoded.size)
                val pixels=IntArray(original.size); decoded.getPixels(pixels,0,bitmap.width,0,0,bitmap.width,bitmap.height)
                var error=0.0; var different=0
                original.indices.forEach { i ->
                    if(original[i]!=pixels[i]) different++
                    for(shift in listOf(0,8,16,24)) { val d=((original[i] ushr shift) and 255)-((pixels[i] ushr shift) and 255); error+=d*d }
                }
                val mse=error/(original.size*4)
                result.put(JSONObject().put("kind","image").put("hash",hash).put("codec",label).put("bytes",encoded.size).put("encodeMs",JSONArray(times)).put("differentPixels",different).put("psnrRgbaDb",if(mse==0.0) JSONObject.NULL else 10*log10(255.0*255/mse)))
                decoded.recycle()
            }
            bitmap.recycle()
        }
        File(dir,"codec-results.json").writeText(result.toString(2))
    }
}
