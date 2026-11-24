package `fun`.abbas.replay.performance

import android.os.Bundle
import android.graphics.BitmapFactory
import android.view.*
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.LinearLayoutManager
import `fun`.abbas.replay.recorder.api.*
import kotlin.math.sin

/** Deterministic elapsed-time workload. Photos are bundled, so no network/cache variance. */
class VisualBenchmarkActivity : AppCompatActivity() {
    lateinit var host: FrameLayout
    private var list: RecyclerView? = null
    private var group: LinearLayout? = null
    private val photos by lazy { listOf("coffee.png","astronaut.png","chelsea.png","rocket.jpg").map { name ->
        assets.open("visual-benchmark/$name").use { BitmapFactory.decodeStream(it) }
    } }
    private val uniquePhotos by lazy { List(48) { index ->
        val source=photos[index%photos.size]
        android.graphics.Bitmap.createBitmap(source,(index/4)*5,(index/4)*3,source.width-60,source.height-40)
    } }
    var running = false
    var lostFocusDuringWorkload = false
        private set
    val frameIntervals = mutableListOf<Double>()
    private var startNs = 0L
    private var lastNs = 0L
    private var lastScroll = 0
    private val callback = object: Choreographer.FrameCallback {
        override fun doFrame(t: Long) {
            if(!running) return
            if(startNs==0L) startNs=t
            if(lastNs!=0L) frameIntervals += (t-lastNs)/1e6
            lastNs=t
            val seconds=(t-startNs)/1e9
            val y=(seconds*420).toInt()
            list?.scrollBy(0,y-lastScroll); lastScroll=y
            group?.apply { translationX=(sin(seconds*2)*110).toFloat(); translationY=(sin(seconds*1.3)*160).toFloat(); alpha=(0.65+0.35*sin(seconds)).toFloat() }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (!intent.getBooleanExtra("skipLegacyRecorder", false)) {
            SessionReplay.initialize(application,SessionReplayConfig(encoding=if(intent.getBooleanExtra("visual",false)) ReplayEncoding.VISUAL_V2 else if(intent.getBooleanExtra("json",false)) ReplayEncoding.JSON_V1 else ReplayEncoding.PROTOBUF_V1,imageMode=ReplayImageMode.CAPTURE,sampleIntervalMs=100,fullSnapshotIntervalMs=1000,maxDurationMs=60000,maxFileBytes=64L*1024*1024))
        }
        host=FrameLayout(this).apply { setBackgroundColor(0xffeeeeee.toInt()) }
        setContentView(host)
        val scene=intent.getStringExtra("scene") ?: "images"
        if(scene=="animation") {
            group=LinearLayout(this).apply {
                orientation=LinearLayout.VERTICAL
                setBackgroundColor(0xffdedede.toInt())
                repeat(6) { addView(TextView(this@VisualBenchmarkActivity).apply { text="Animated card $it"; textSize=18f; setTextColor(0xff202020.toInt()) },LinearLayout.LayoutParams(500,100)) }
                addView(ImageView(this@VisualBenchmarkActivity).apply { setImageBitmap(photos[0]); scaleType=ImageView.ScaleType.CENTER_CROP },LinearLayout.LayoutParams(500,300))
            }
            host.addView(group,FrameLayout.LayoutParams(540,1000,Gravity.CENTER))
        } else {
            list=RecyclerView(this).apply {
                layoutManager=LinearLayoutManager(this@VisualBenchmarkActivity)
                adapter=object: RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                    override fun getItemCount()=10000
                    override fun onCreateViewHolder(parent: ViewGroup,viewType: Int): RecyclerView.ViewHolder {
                        val row=LinearLayout(parent.context).apply { orientation=LinearLayout.VERTICAL; setPadding(12,8,12,8) }
                        row.addView(TextView(parent.context).apply { textSize=16f; setTextColor(0xff303030.toInt()) },LinearLayout.LayoutParams(-1,70))
                        if(scene.startsWith("images")) {
                            val strip=LinearLayout(parent.context)
                            repeat(3) { strip.addView(ImageView(parent.context).apply { scaleType=ImageView.ScaleType.CENTER_CROP },LinearLayout.LayoutParams(0,220,1f)) }
                            row.addView(strip)
                        }
                        row.layoutParams=RecyclerView.LayoutParams(-1,if(scene.startsWith("images")) 310 else 100)
                        return object: RecyclerView.ViewHolder(row) {}
                    }
                    override fun onBindViewHolder(holder: RecyclerView.ViewHolder,position: Int) {
                        val row=holder.itemView as LinearLayout
                        (row.getChildAt(0) as TextView).text="Item $position — deterministic list"
                        if(scene.startsWith("images")) repeat(3) { ( (row.getChildAt(1) as LinearLayout).getChildAt(it) as ImageView).setImageBitmap((if(scene=="images-unique") uniquePhotos else photos).let { pool -> pool[(position*3+it)%pool.size] }) }
                    }
                }
            }
            host.addView(list,FrameLayout.LayoutParams(-1,-1))
        }
    }
    fun begin() { running=true; Choreographer.getInstance().postFrameCallback(callback) }
    fun finishWorkload() { running=false; Choreographer.getInstance().removeFrameCallback(callback) }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (running && !hasFocus) lostFocusDuringWorkload = true
    }
    override fun onDestroy() { finishWorkload(); super.onDestroy() }
}
