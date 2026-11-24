package `fun`.abbas.replay.sdk

import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Picture
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.widget.ImageView
import kotlin.math.roundToInt

/** Owns either the captured pixels or the finished drawing commands for the writer. */
internal sealed class ImagePixels(val bytes: Int) {
    abstract fun prepare(writer: SceneWriter): PreparedImage
    open fun discard() = Unit

    private class Raster(private val bitmap: Bitmap) : ImagePixels(bitmap.byteCount) {
        override fun prepare(writer: SceneWriter) = writer.prepare(bitmap)
        override fun discard() = bitmap.recycle()
    }

    private class Drawing(private val picture: Picture, private val width: Int, private val height: Int) :
        ImagePixels(width * height * 4) {
        override fun prepare(writer: SceneWriter): PreparedImage {
            val bitmap = captureTrace("VSC3.rasterizeWorker") {
                rasterize(width, height) { canvas -> canvas.drawPicture(picture) }
            }
            try {
                return writer.prepare(bitmap)
            } finally {
                bitmap.recycle()
            }
        }
    }

    companion object {
        // Each of the two in-flight jobs may retain one already decoded source.
        private const val MAX_DEFERRED_SOURCE_BYTES = 2 * 1024 * 1024

        fun capture(view: ImageView, drawable: Drawable): ImagePixels {
            val scale = minOf(1f, 256f / maxOf(view.width, view.height))
            val width = (view.width * scale).roundToInt().coerceAtLeast(1)
            val height = (view.height * scale).roundToInt().coerceAtLeast(1)
            if (Build.VERSION.SDK_INT >= 28 && drawable is BitmapDrawable && canDefer(drawable)) {
                val picture = Picture()
                val canvas = picture.beginRecording(width, height)
                try {
                    draw(canvas, view, drawable, scale)
                } finally {
                    picture.endRecording()
                }
                if (!PictureApi28.requiresHardware(picture)) return Drawing(picture, width, height)
            }
            return Raster(captureTrace("VSC3.rasterize") {
                rasterize(width, height) { canvas -> draw(canvas, view, drawable, scale) }
            })
        }

        private fun canDefer(drawable: BitmapDrawable): Boolean {
            val source = drawable.bitmap ?: return false
            // A custom shader can reference pixels outside the drawable's source bitmap.
            return !source.isMutable && source.allocationByteCount <= MAX_DEFERRED_SOURCE_BYTES &&
                drawable.tileModeX == null && drawable.tileModeY == null && drawable.paint.shader == null
        }

        private fun draw(canvas: Canvas, view: ImageView, drawable: Drawable, scale: Float) {
            canvas.scale(scale, scale)
            if (view.cropToPadding) {
                canvas.clipRect(view.paddingLeft, view.paddingTop, view.width - view.paddingRight, view.height - view.paddingBottom)
            }
            canvas.translate(view.paddingLeft.toFloat(), view.paddingTop.toFloat())
            canvas.concat(view.imageMatrix)
            drawable.draw(canvas)
        }

        private inline fun rasterize(width: Int, height: Int, draw: (Canvas) -> Unit): Bitmap {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                draw(Canvas(bitmap))
                return bitmap
            } catch (error: RuntimeException) {
                bitmap.recycle()
                throw error
            }
        }
    }
}

@TargetApi(28)
private object PictureApi28 {
    fun requiresHardware(picture: Picture) = picture.requiresHardwareAcceleration()
}
