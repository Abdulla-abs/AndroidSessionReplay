package `fun`.abbas.replay.recorder.capture.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.VectorDrawable
import android.os.Build
import android.widget.ImageView
import kotlin.math.roundToInt

internal object ImageViewRasterizer {
    private const val MAX_DIMENSION = 256

    fun supportedView(view: ImageView): Boolean = when (view.javaClass.name) {
        "android.widget.ImageView", "android.widget.ImageButton",
        "androidx.appcompat.widget.AppCompatImageView",
        "androidx.appcompat.widget.AppCompatImageButton" -> true
        else -> false
    }

    fun supportedDrawable(drawable: Drawable): Boolean = when (drawable.javaClass) {
        BitmapDrawable::class.java -> {
            val bitmap = (drawable as BitmapDrawable).bitmap
            bitmap != null && !bitmap.isRecycled &&
                (Build.VERSION.SDK_INT < 26 || bitmap.config != Bitmap.Config.HARDWARE)
        }
        ColorDrawable::class.java, VectorDrawable::class.java -> true
        else -> false
    }

    fun rasterize(view: ImageView, source: Drawable): Bitmap? {
        val copy = source.constantState?.newDrawable(view.resources)?.mutate() ?: return null
        copy.bounds = source.bounds
        copy.state = source.state
        copy.level = source.level
        copy.layoutDirection = source.layoutDirection
        copy.alpha = source.alpha
        source.colorFilter?.let { copy.colorFilter = it }
        if (source is BitmapDrawable && copy is BitmapDrawable) {
            copy.paint.set(source.paint)
        }

        val scale = minOf(1f, MAX_DIMENSION.toFloat() / maxOf(view.width, view.height))
        val width = (view.width * scale).roundToInt().coerceAtLeast(1)
        val height = (view.height * scale).roundToInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.scale(scale, scale)
            if (view.cropToPadding) {
                canvas.clipRect(
                    view.paddingLeft, view.paddingTop,
                    view.width - view.paddingRight, view.height - view.paddingBottom,
                )
            }
            canvas.translate(view.paddingLeft.toFloat(), view.paddingTop.toFloat())
            canvas.concat(view.imageMatrix)
            copy.draw(canvas)
            return bitmap
        } catch (error: RuntimeException) {
            bitmap.recycle()
            return null
        }
    }
}
