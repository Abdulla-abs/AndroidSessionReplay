package `fun`.abbas.replay.v3.smoke

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** The same visible row views and bitmaps are rebound as the list moves. */
internal class LongRecordingRows(private val context: Context) : BaseAdapter() {
    override fun getCount() = 10_000
    override fun getItem(position: Int) = position
    override fun getItemId(position: Int) = position.toLong()
    override fun hasStableIds() = true

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
        ((convertView as? Row) ?: Row(context)).apply { bind(position) }

    private class Row(context: Context) : LinearLayout(context) {
        private val bitmap = Bitmap.createBitmap(224, 176, Bitmap.Config.ARGB_8888)
        private val canvas = Canvas(bitmap)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val image = ImageView(context).apply {
            setImageBitmap(bitmap)
            scaleType = ImageView.ScaleType.FIT_XY
        }
        private val label = TextView(context).apply {
            setTextColor(0xff173050.toInt())
            textSize = 18f
        }

        init {
            layoutParams = AbsListView.LayoutParams(-1, 184)
            setBackgroundColor(0xfff5f8fb.toInt())
            addView(image, bitmap.width, bitmap.height)
            addView(label, -1, -1)
        }

        fun bind(position: Int) {
            label.text = "Native row $position"
            canvas.drawColor(Color.rgb(position and 255, (position shr 8) and 255, 85))
            for (index in 0 until 8) {
                paint.color = Color.rgb((position * 17 + index * 31) and 255, (index * 51) and 255, 193)
                val x = ((position * 37 + index * 43) % bitmap.width).toFloat()
                val y = ((position * 13 + index * 67) % bitmap.height).toFloat()
                canvas.drawCircle(x, y, 24f + index, paint)
            }
            image.invalidate()
        }
    }
}
