package `fun`.abbas.replay.performance

import android.content.Intent
import android.os.Debug
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import `fun`.abbas.replay.recorder.api.*
import `fun`.abbas.replay.recorder.startSessionReplayBlocking
import `fun`.abbas.replay.recorder.sink.LiveVisualProbe
import `fun`.abbas.replay.recorder.sink.LiveVisualStream
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class VisualLiveInstrumentedTest {
    @Test fun recordMatrix() {
        val args=InstrumentationRegistry.getArguments()
        val scene=args.getString("scene") ?: "images"
        val mode=args.getString("mode") ?: "paired"
        val level=args.getString("level")?.toInt() ?: 1
        val run=args.getString("run") ?: "0"
        val seconds=args.getString("seconds")?.toInt() ?: 12
        val context=ApplicationProvider.getApplicationContext<android.content.Context>()
        val dir=File(context.filesDir,"visual-live").apply { mkdirs() }
        val name="$scene-$mode-$level-$run"
        val result=AtomicReference<ReplayStopResult>()
        val done=CountDownLatch(1)
        LiveVisualProbe.factory=if(mode.startsWith("paired")) ({ LiveVisualStream(File(dir,"$name.vsc2"),level) }) else null
        try {
            ActivityScenario.launch<VisualBenchmarkActivity>(Intent(context,VisualBenchmarkActivity::class.java).putExtra("scene",scene).putExtra("json",mode=="paired-json").putExtra("visual",mode=="visual")).use { scenario ->
                Thread.sleep(1500)
                scenario.onActivity { assertTrue("Benchmark window must be visible and focused",it.host.isShown && it.host.hasWindowFocus()) }
                if(mode!="none") assertTrue(startSessionReplayBlocking(ReplayOutput(dir,name+when(mode) { "paired-json" -> ".replay"; "visual" -> ".replay.vsc"; else -> ".replay.pb" })) is ReplayStartResult.Success)
                val runtimeBefore=Debug.getRuntimeStats()
                val memories=mutableListOf<JSONObject>()
                scenario.onActivity { it.begin() }
                repeat(seconds) { second ->
                    Thread.sleep(1000)
                    val m=Debug.MemoryInfo(); Debug.getMemoryInfo(m)
                    val rt=Runtime.getRuntime()
                    memories += JSONObject().put("second",second+1).put("pssKb",m.totalPss).put("javaBytes",rt.totalMemory()-rt.freeMemory()).put("nativeBytes",Debug.getNativeHeapAllocatedSize())
                }
                val runtimeAfter=Debug.getRuntimeStats()
                val intervals=mutableListOf<Double>()
                scenario.onActivity { activity ->
                    activity.finishWorkload(); intervals.addAll(activity.frameIntervals)
                    if(mode!="none") SessionReplay.stop { result.set(it); done.countDown() }
                }
                val report=JSONObject().put("scene",scene).put("mode",mode).put("level",level).put("run",run).put("seconds",seconds).put("memory",JSONArray(memories)).put("frameIntervalsMs",JSONArray(intervals)).put("runtimeBefore",JSONObject(runtimeBefore)).put("runtimeAfter",JSONObject(runtimeAfter))
                if(mode!="none") {
                    assertTrue(done.await(45,TimeUnit.SECONDS)); assertTrue(result.get().toString(),result.get() is ReplayStopResult.Success)
                    val file=(result.get() as ReplayStopResult.Success).file
                    if(mode=="visual") {
                        assertTrue(`fun`.abbas.replay.recorder.sink.VisualStreamIntegrity.check(file.file,64L*1024*1024).isSuccess)
                        assertFalse(File(dir,"$name.replay.pb").exists())
                        if(scene!="list") {
                            val stats=JSONObject(File(file.file.path+".stats.json").readText())
                            assertTrue(stats.getInt("lastImageCount")>0)
                            assertEquals("Committed images must survive stop/drain",stats.getInt("lastImageCount"),stats.getInt("lastResolvedImageCount"))
                        }
                    } else {
                    val document=if(mode=="paired-json") `fun`.abbas.replay.recorder.writer.ReplayJson.format.decodeFromString(`fun`.abbas.replay.recorder.writer.model.ReplayDocument.serializer(),file.file.readText())
                        else file.file.inputStream().use { `fun`.abbas.replay.recorder.writer.protobuf.ProtoFramedDocumentCodec.decode(it) }
                    val scenes=document.frames.filterIsInstance<`fun`.abbas.replay.recorder.writer.model.SceneSnapshotFrame>()
                    assertTrue("Invalid run: hidden or empty benchmark scene",scenes.isNotEmpty() && scenes.all { f -> f.windows.any { it.visible && it.nodes.isNotEmpty() } })
                    if(scene!="list") assertTrue("Image workload must capture image bytes",document.resources.any { it.data!=null })
                    }
                    val p=file.performance!!
                    report.put("bytes",file.file.length()).put("frames",file.frameCount).put("durationMs",file.durationMs).put("dropped",file.droppedSampleCount)
                    fun timing(t:TimingStats)=JSONObject().put("count",t.count).put("averageMs",t.averageMs).put("p95Ms",t.p95Ms).put("maxMs",t.maxMs)
                    report.put("capture",timing(p.capture)).put("preDraw",timing(p.preDraw)).put("signature",timing(p.signature)).put("queuePeak",p.queuePeak).put("finalizeMs",p.finalizeTimeMs)
                    assertTrue(file.frameCount>10)
                }
                File(dir,"$name.json").writeText(report.toString(2))
            }
        } finally { LiveVisualProbe.factory=null }
    }
}
