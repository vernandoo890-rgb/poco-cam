package com.example.pococam

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.ExifInterface
import android.provider.MediaStore
import java.io.File
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Memproses foto hasil jepretan: memutar sesuai EXIF, menerapkan filter + vignette,
 * dan (opsional) menambah bingkai putih berisi info kamera di bagian bawah.
 */
object PhotoProcessor {

    private const val MAX_PIXELS = 20_000_000
    private const val DEVICE_LABEL = "POCO X3 NFC"

    fun process(context: Context, source: File, look: Look, frame: Boolean, displayName: String): Boolean {
        val path = source.absolutePath
        val exif = ExifInterface(path)
        val orientation = exif.getAttributeInt(
            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
        )

        // Perkecil bila foto terlalu besar supaya tidak kehabisan memori.
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while ((bounds.outWidth / sample).toLong() * (bounds.outHeight / sample) > MAX_PIXELS) {
            sample *= 2
        }
        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val src = BitmapFactory.decodeFile(path, decodeOptions) ?: return false

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f); matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f); matrix.postScale(-1f, 1f)
            }
        }
        val rect = RectF(0f, 0f, src.width.toFloat(), src.height.toFloat())
        matrix.mapRect(rect)
        matrix.postTranslate(-rect.left, -rect.top)
        val outW = rect.width().roundToInt()
        val outH = rect.height().roundToInt()

        val bar = if (frame) (min(outW, outH) * 0.085f).toInt() else 0

        val dest = Bitmap.createBitmap(outW, outH + bar, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(dest)
        if (frame) canvas.drawColor(Color.WHITE)

        val photoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        look.colorMatrix()?.let { photoPaint.colorFilter = ColorMatrixColorFilter(it) }
        canvas.drawBitmap(src, matrix, photoPaint)
        src.recycle()

        if (look.vignette > 0f) {
            val cx = outW / 2f
            val cy = outH / 2f
            val vignettePaint = Paint(Paint.ANTI_ALIAS_FLAG)
            vignettePaint.shader = RadialGradient(
                cx, cy, hypot(cx, cy),
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.TRANSPARENT,
                    Color.argb((255 * look.vignette).toInt(), 0, 0, 0)
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, outW.toFloat(), outH.toFloat(), vignettePaint)
        }

        if (frame) drawFrameText(canvas, exif, outW, outH, bar)

        val saved = save(context, dest, displayName)
        dest.recycle()
        return saved
    }

    private fun drawFrameText(canvas: Canvas, exif: ExifInterface, w: Int, h: Int, bar: Int) {
        val size = bar * 0.34f
        val baseline = h + bar / 2f + size * 0.35f
        val margin = bar * 0.5f

        val brand = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = size
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.LEFT
        }
        canvas.drawText(DEVICE_LABEL, margin, baseline, brand)

        val parts = mutableListOf<String>()
        exif.getAttribute("FocalLengthIn35mmFilm")?.let { if (it.isNotBlank()) parts += "${it}mm" }
        val fNumber = exif.getAttributeDouble("FNumber", 0.0)
        if (fNumber > 0) parts += "f/" + String.format(java.util.Locale.US, "%.1f", fNumber)
        val exposure = exif.getAttributeDouble("ExposureTime", 0.0)
        if (exposure > 0) {
            parts += if (exposure >= 0.5) {
                String.format(java.util.Locale.US, "%.1fs", exposure)
            } else {
                "1/" + (1.0 / exposure).roundToInt()
            }
        }
        exif.getAttribute("PhotographicSensitivity")?.let { if (it.isNotBlank()) parts += "ISO $it" }

        if (parts.isNotEmpty()) {
            val info = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.DKGRAY
                textSize = size * 0.85f
                textAlign = Paint.Align.RIGHT
            }
            canvas.drawText(parts.joinToString("  |  "), w - margin, baseline, info)
        }
    }

    private fun save(context: Context, bitmap: Bitmap, displayName: String): Boolean {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/PocoCam")
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        val stream = resolver.openOutputStream(uri)
        if (stream == null) {
            resolver.delete(uri, null, null)
            return false
        }
        stream.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        return true
    }
}
