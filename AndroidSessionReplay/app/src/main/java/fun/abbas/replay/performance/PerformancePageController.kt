package `fun`.abbas.replay.performance

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Builds a seeded, configurable View hierarchy and drives reproducible churn.
 */
class PerformancePageController(
    private val context: Context,
    private val host: FrameLayout,
    private val config: PerformancePageConfig,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var dynamicTexts: List<TextView>
    private lateinit var recyclerView: RecyclerView
    private var tick = 0
    private var running = false
    private var measuredNodeCount: Int = 0

    private val churnRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            tick += 1
            for ((index, textView) in dynamicTexts.withIndex()) {
                val value = seededValue(tick, index)
                textView.text = "dyn-$index:$value"
                textView.visibility = if ((tick + index) % 7 == 0) View.INVISIBLE else View.VISIBLE
            }
            if (config.autoScroll && ::recyclerView.isInitialized) {
                recyclerView.smoothScrollBy(0, config.scrollStepPx)
            }
            mainHandler.postDelayed(this, config.churnIntervalMs.coerceAtLeast(16L))
        }
    }

    fun build(): Int {
        host.removeAllViews()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }

        val banner = TextView(context).apply {
            text = "perf/${config.profile} seed=${config.seed}"
            setPadding(8, 8, 8, 8)
            setBackgroundColor(0xFFE8F0FE.toInt())
        }
        root.addView(banner)

        val dynamicHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        val texts = ArrayList<TextView>()
        repeat(config.staticExtraViews.coerceAtLeast(1)) { index ->
            val tv = TextView(context).apply {
                text = "dyn-$index:0"
                setTextColor(Color.DKGRAY)
                setPadding(4, 2, 4, 2)
            }
            texts += tv
            dynamicHost.addView(tv)
        }
        dynamicTexts = texts
        root.addView(dynamicHost)

        recyclerView = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
            adapter = SeededAdapter(
                items = (0 until config.recyclerItemCount).map { index ->
                    "item-$index-${seededValue(0, index)}"
                },
            )
            setBackgroundColor(0xFFF5F5F5.toInt())
        }
        root.addView(recyclerView)
        host.addView(root)

        host.post {
            measuredNodeCount = countViews(host)
        }
        // Approximate immediately for tests that read before layout.
        measuredNodeCount = estimateNodeCount()
        return measuredNodeCount
    }

    fun startChurn() {
        if (running) return
        running = true
        mainHandler.removeCallbacks(churnRunnable)
        mainHandler.post(churnRunnable)
    }

    fun stopChurn() {
        running = false
        mainHandler.removeCallbacks(churnRunnable)
    }

    fun nodeCount(): Int {
        if (host.childCount > 0) {
            measuredNodeCount = countViews(host)
        }
        return measuredNodeCount
    }

    private fun estimateNodeCount(): Int {
        // host + root + banner + dynamicHost + texts + recycler + item views (approx)
        return 4 + config.staticExtraViews + config.recyclerItemCount + 8
    }

    private fun seededValue(tick: Int, index: Int): Int {
        // Mix tick/index with seed without depending on mutable Random state for text values.
        val x = config.seed xor (tick.toLong() * 31) xor (index.toLong() * 17)
        return (x and 0x7fff).toInt()
    }

    private fun countViews(root: View): Int {
        var count = 1
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                count += countViews(root.getChildAt(i))
            }
        }
        return count
    }

    private class SeededAdapter(
        private val items: List<String>,
    ) : RecyclerView.Adapter<SeededAdapter.Holder>() {
        class Holder(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val text = TextView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                setPadding(16, 24, 16, 24)
                gravity = Gravity.CENTER_VERTICAL
                minHeight = 64
            }
            return Holder(text)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.text.text = items[position]
        }

        override fun getItemCount(): Int = items.size
    }
}
