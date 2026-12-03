package com.pococam

import android.graphics.*
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream
import kotlin.math.*

/** Satu hasil jepretan JPEG mentah + rotasi yang harus diterapkan. */
class Frame(val jpeg: ByteArray, val rotation: Int)

object Effects {

    fun grab(image: ImageProxy): Frame {
        val bytes = if (image.format == ImageFormat.JPEG) {
            val buf = image.planes[0].buffer
            ByteArray(buf.remaining()).also { buf.get(it) }
        } else {
            val out = ByteArrayOutputStream()
            image.toBitmap().compress(Bitmap.CompressFormat.JPEG, 95, out)
            out.toByteArray()
        }
        return Frame(bytes, image.imageInfo.rotationDegrees)
    }

    /** Decode hemat memori (inSampleSize), putar, mirror opsional, dan batasi sisi terpanjang. */
    fun decode(f: Frame, maxSide: Int, flipH: Boolean): Bitmap {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.size, o)
        var s = 1
        val big = max(o.outWidth, o.outHeight)
        while (big / (s * 2) >= maxSide) s *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        var bmp = BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.size, opts)!!
        val m = Matrix()
        if (f.rotation != 0) m.postRotate(f.rotation.toFloat())
        if (flipH) m.postScale(-1f, 1f)
        val k = maxSide.toFloat() / max(bmp.width, bmp.height)
        if (k < 1f) m.postScale(k, k)
        if (!m.isIdentity) {
            val nb = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (nb !== bmp) bmp.recycle()
            bmp = nb
        }
        return bmp
    }

    // ---------------- Potret ----------------

    fun smallForSegmentation(src: Bitmap): Bitmap {
        val k = 512f / max(src.width, src.height)
        if (k >= 1f) return src
        return Bitmap.createScaledBitmap(src, max(1, (src.width * k).roundToInt()), max(1, (src.height * k).roundToInt()), true)
    }

    /** conf = confidence foreground 0..1 berukuran mw x mh. Mengembalikan null jika tidak ada orang. */
    fun portrait(src: Bitmap, conf: FloatArray, mw: Int, mh: Int): Bitmap? {
        val px = IntArray(mw * mh)
        var fg = 0
        for (i in px.indices) {
            val t = ((conf[i] - 0.35f) / 0.4f).coerceIn(0f, 1f)
            val a = t * t * (3f - 2f * t)
            if (a > 0.5f) fg++
            px[i] = ((a * 255f).roundToInt() shl 24) or 0xFFFFFF
        }
        if (fg.toFloat() / px.size < 0.02f) return null

        val w = src.width; val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val blurred = blurBackground(src)
        c.drawBitmap(blurred, 0f, 0f, null)
        blurred.recycle()

        val maskSmall = Bitmap.createBitmap(px, mw, mh, Bitmap.Config.ARGB_8888)
        val mask = Bitmap.createScaledBitmap(maskSmall, w, h, true)
        val layer = c.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), null)
        c.drawBitmap(src, 0f, 0f, null)
        val p = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
        c.drawBitmap(mask, 0f, 0f, p)
        c.restoreToCount(layer)
        if (mask !== maskSmall) mask.recycle()
        maskSmall.recycle()
        return out
    }

    private fun blurBackground(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val sw = max(8, w / 8); val sh = max(8, h / 8)
        val small = Bitmap.createScaledBitmap(src, sw, sh, true)
        val pix = IntArray(sw * sh)
        small.getPixels(pix, 0, sw, 0, 0, sw, sh)
        if (small !== src) small.recycle()
        boxBlur(pix, sw, sh, 6, 3)
        val blurSmall = Bitmap.createBitmap(pix, sw, sh, Bitmap.Config.ARGB_8888)
        val big = Bitmap.createScaledBitmap(blurSmall, w, h, true)
        if (big !== blurSmall) blurSmall.recycle()
        return big
    }

    private fun boxBlur(a: IntArray, w: Int, h: Int, r: Int, passes: Int) {
        val tmp = IntArray(a.size)
        repeat(passes) {
            blurPass(a, tmp, w, h, r, horizontal = true)
            blurPass(tmp, a, w, h, r, horizontal = false)
        }
    }

    private fun blurPass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val lines = if (horizontal) h else w
        val len = if (horizontal) w else h
        val stride = if (horizontal) 1 else w
        val div = 2 * r + 1
        for (l in 0 until lines) {
            val base = if (horizontal) l * w else l
            var sr = 0; var sg = 0; var sb = 0
            for (i in -r..r) {
                val p = src[base + i.coerceIn(0, len - 1) * stride]
                sr += (p shr 16) and 0xFF; sg += (p shr 8) and 0xFF; sb += p and 0xFF
            }
            for (i in 0 until len) {
                dst[base + i * stride] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val add = src[base + min(i + r + 1, len - 1) * stride]
                val sub = src[base + max(i - r, 0) * stride]
                sr += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                sg += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                sb += (add and 0xFF) - (sub and 0xFF)
            }
        }
    }

    // ---------------- Malam ----------------

    class Gray(val w: Int, val h: Int, val d: ByteArray)
    private class Shift(val dx: Int, val dy: Int, val err: Float)

    /** Menggabungkan beberapa frame: align (translasi) -> rata-rata -> angkat bayangan. */
    class NightMerger {
        private var w = 0
        private var h = 0
        private var sum: ShortArray? = null
        private var count = 0
        private var ref8: Gray? = null
        private var ref2: Gray? = null
        private var ref1: Gray? = null

        fun add(bmp: Bitmap): Boolean {
            if (sum == null) { w = bmp.width; h = bmp.height; sum = ShortArray(w * h * 3) }
            val b = if (bmp.width == w && bmp.height == h) bmp else Bitmap.createScaledBitmap(bmp, w, h, true)
            val pix = IntArray(w * h)
            b.getPixels(pix, 0, w, 0, 0, w, h)
            if (b !== bmp) b.recycle()

            val g8 = gray(pix, w, h, 8); val g2 = gray(pix, w, h, 2); val g1 = gray(pix, w, h, 1)
            var dx = 0; var dy = 0
            if (count == 0) {
                ref8 = g8; ref2 = g2; ref1 = g1
            } else {
                val s8 = search(ref8!!, g8, 0, 0, 10, 1)
                val s2 = search(ref2!!, g2, s8.dx * 4, s8.dy * 4, 4, 2)
                val s1 = search(ref1!!, g1, s2.dx * 2, s2.dy * 2, 2, 3)
                if (s1.err > 45f) return false // gerakan terlalu besar, frame dibuang
                dx = s1.dx; dy = s1.dy
            }
            val sm = sum!!
            for (y in 0 until h) {
                val row = (y + dy).coerceIn(0, h - 1) * w
                var o = y * w * 3
                for (x in 0 until w) {
                    val p = pix[row + (x + dx).coerceIn(0, w - 1)]
                    sm[o] = (sm[o] + ((p shr 16) and 0xFF)).toShort()
                    sm[o + 1] = (sm[o + 1] + ((p shr 8) and 0xFF)).toShort()
                    sm[o + 2] = (sm[o + 2] + (p and 0xFF)).toShort()
                    o += 3
                }
            }
            count++
            return true
        }

        fun finish(): Bitmap? {
            val sm = sum ?: return null
            if (count == 0) return null
            val n = count
            val maxSum = 255 * n
            // rata-rata luminansi (sampel) -> gamma adaptif
            var tot = 0.0; var cnt = 0
            var j = 0
            while (j < w * h) {
                val o = j * 3
                tot += 0.299 * sm[o] + 0.587 * sm[o + 1] + 0.114 * sm[o + 2]
                cnt++; j += 7
            }
            val mean = ((tot / cnt) / maxSum).coerceIn(0.02, 0.98)
            val gamma = if (mean < 0.36) (ln(0.36) / ln(mean)).coerceIn(0.5, 1.0) else 1.0
            val lut = IntArray(maxSum + 1) { s ->
                val v = Math.pow(s.toDouble() / maxSum, gamma)
                val sm3 = v * v * (3 - 2 * v)
                (255.0 * (0.75 * v + 0.25 * sm3)).roundToInt().coerceIn(0, 255)
            }
            val out = IntArray(w * h)
            for (i in out.indices) {
                val o = i * 3
                out[i] = (0xFF shl 24) or (lut[sm[o].toInt()] shl 16) or (lut[sm[o + 1].toInt()] shl 8) or lut[sm[o + 2].toInt()]
            }
            sum = null
            return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
        }

        private fun gray(pix: IntArray, w: Int, h: Int, s: Int): Gray {
            val gw = w / s; val gh = h / s
            val d = ByteArray(gw * gh)
            val area = s * s
            for (gy in 0 until gh) for (gx in 0 until gw) {
                var acc = 0
                for (yy in 0 until s) {
                    val row = (gy * s + yy) * w + gx * s
                    for (xx in 0 until s) {
                        val p = pix[row + xx]
                        acc += (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
                    }
                }
                d[gy * gw + gx] = (acc / area).toByte()
            }
            return Gray(gw, gh, d)
        }

        /** Cari (dx,dy) sehingga ref(x,y) ~ cur(x+dx, y+dy). */
        private fun search(ref: Gray, cur: Gray, cx: Int, cy: Int, r: Int, stride: Int): Shift {
            var bx = cx; var by = cy; var bestErr = Float.MAX_VALUE
            for (dy in cy - r..cy + r) for (dx in cx - r..cx + r) {
                val x0 = max(0, -dx); val x1 = min(ref.w, ref.w - dx)
                val y0 = max(0, -dy); val y1 = min(ref.h, ref.h - dy)
                if (x1 - x0 < ref.w / 2 || y1 - y0 < ref.h / 2) continue
                var sad = 0L; var cntPx = 0
                var y = y0
                while (y < y1) {
                    val rr = y * ref.w
                    val cr = (y + dy) * cur.w + dx
                    var x = x0
                    while (x < x1) {
                        sad += abs((ref.d[rr + x].toInt() and 0xFF) - (cur.d[cr + x].toInt() and 0xFF))
                        cntPx++
                        x += stride
                    }
                    y += stride
                }
                if (cntPx == 0) continue
                val e = sad.toFloat() / cntPx
                if (e < bestErr) { bestErr = e; bx = dx; by = dy }
            }
            return Shift(bx, by, bestErr)
        }
    }
}
