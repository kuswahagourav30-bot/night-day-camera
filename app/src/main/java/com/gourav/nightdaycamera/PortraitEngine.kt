package com.gourav.nightdaycamera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object PortraitEngine {

    class Result(val bytes: ByteArray, val person: Boolean)

    private val segmenter by lazy {
        Segmentation.getClient(
            SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                .build()
        )
    }

    fun process(jpeg: ByteArray, rotation: Int, grade: GradeState, blurLevel: Int): Result? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        var sample = 1
        while ((bounds.outWidth / sample) * (bounds.outHeight / sample) > 12_600_000) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: return null

        val sideways = rotation % 180 != 0
        val w = if (sideways) bmp.height else bmp.width
        val h = if (sideways) bmp.width else bmp.height
        val mat = Matrix()
        mat.postRotate(rotation.toFloat())
        when (rotation) {
            90 -> mat.postTranslate(bmp.height.toFloat(), 0f)
            180 -> mat.postTranslate(bmp.width.toFloat(), bmp.height.toFloat())
            270 -> mat.postTranslate(0f, bmp.width.toFloat())
        }
        val gradePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        if (!GradeEngine.isNeutral(grade)) gradePaint.colorFilter = GradeEngine.filter(grade)
        val plainPaint = Paint(Paint.FILTER_BITMAP_FLAG)

        val scale = 640f / max(w, h).toFloat()
        val sw = max(2, (w * scale).toInt())
        val sh = max(2, (h * scale).toInt())
        val small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val smallGraded = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val m2 = Matrix(mat)
        m2.postScale(sw.toFloat() / w, sh.toFloat() / h)
        Canvas(small).drawBitmap(bmp, m2, plainPaint)
        Canvas(smallGraded).drawBitmap(bmp, m2, gradePaint)

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(bmp, mat, gradePaint)
        bmp.recycle()

        var maskArr: FloatArray? = null
        var mw = sw
        var mh = sh
        val latch = CountDownLatch(1)
        try {
            segmenter.process(InputImage.fromBitmap(small, 0))
                .addOnSuccessListener { m ->
                    try {
                        val bb = m.buffer
                        bb.rewind()
                        val w0 = m.width
                        val h0 = m.height
                        val arr = FloatArray(w0 * h0)
                        for (i in arr.indices) arr[i] = bb.float
                        mw = w0
                        mh = h0
                        maskArr = arr
                    } catch (t: Throwable) {
                        // ignore, fallback mask is used
                    }
                    latch.countDown()
                }
                .addOnFailureListener { latch.countDown() }
        } catch (t: Throwable) {
            latch.countDown()
        }
        latch.await(10, TimeUnit.SECONDS)
        small.recycle()

        val arr = maskArr
        var person = false
        if (arr != null && arr.size == mw * mh) {
            var cnt = 0
            for (v in arr) if (v > 0.5f) cnt++
            if (cnt.toFloat() / arr.size >= 0.02f) person = true
        }
        val mask: FloatArray
        if (person && arr != null) {
            mask = FloatArray(arr.size)
            for (i in arr.indices) {
                val a = ((arr[i] - 0.3f) / 0.4f).coerceIn(0f, 1f)
                mask[i] = a * a * (3f - 2f * a)
            }
        } else {
            mw = sw
            mh = sh
            mask = FloatArray(sw * sh)
            for (y in 0 until sh) {
                for (x in 0 until sw) {
                    val dx = (x / (sw - 1f) - 0.5f) / 0.30f
                    val dy = (y / (sh - 1f) - 0.52f) / 0.36f
                    val d = sqrt(dx * dx + dy * dy)
                    val t = ((d - 0.85f) / 0.45f).coerceIn(0f, 1f)
                    mask[y * sw + x] = 1f - t * t * (3f - 2f * t)
                }
            }
        }

        val pix = IntArray(sw * sh)
        smallGraded.getPixels(pix, 0, sw, 0, 0, sw, sh)
        smallGraded.recycle()
        val radius = when (blurLevel) {
            1 -> 5
            2 -> 9
            else -> 14
        }
        var blurred = pix
        for (i in 0 until 3) blurred = boxBlur(blurred, sw, sh, radius)
        val bgSmall = Bitmap.createBitmap(blurred, sw, sh, Bitmap.Config.ARGB_8888)
        val bgFull = Bitmap.createScaledBitmap(bgSmall, w, h, true)
        bgSmall.recycle()

        val mx0 = IntArray(w)
        val mx1 = IntArray(w)
        val mfx = FloatArray(w)
        for (x in 0 until w) {
            val f = x * (mw - 1f) / (w - 1f)
            val i0 = min(f.toInt(), mw - 1)
            mx0[x] = i0
            mx1[x] = min(i0 + 1, mw - 1)
            mfx[x] = f - i0
        }
        val rowFg = IntArray(w)
        val rowBg = IntArray(w)
        for (y in 0 until h) {
            val f = y * (mh - 1f) / (h - 1f)
            val j0 = min(f.toInt(), mh - 1)
            val j1 = min(j0 + 1, mh - 1)
            val fy = f - j0
            val b0 = j0 * mw
            val b1 = j1 * mw
            out.getPixels(rowFg, 0, w, 0, y, w, 1)
            bgFull.getPixels(rowBg, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val fx = mfx[x]
                val top = mask[b0 + mx0[x]] * (1f - fx) + mask[b0 + mx1[x]] * fx
                val bot = mask[b1 + mx0[x]] * (1f - fx) + mask[b1 + mx1[x]] * fx
                val a = top * (1f - fy) + bot * fy
                if (a >= 0.995f) continue
                if (a <= 0.005f) {
                    rowFg[x] = rowBg[x]
                    continue
                }
                val p = rowFg[x]
                val q = rowBg[x]
                val rr = (((p shr 16) and 0xFF) * a + ((q shr 16) and 0xFF) * (1f - a)).toInt()
                val gg = (((p shr 8) and 0xFF) * a + ((q shr 8) and 0xFF) * (1f - a)).toInt()
                val bb2 = ((p and 0xFF) * a + (q and 0xFF) * (1f - a)).toInt()
                rowFg[x] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb2
            }
            out.setPixels(rowFg, 0, w, 0, y, w, 1)
        }
        bgFull.recycle()

        GradeEngine.drawVignette(Canvas(out), w.toFloat(), h.toFloat(), grade.vignette)
        val bos = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.JPEG, 100, bos)
        out.recycle()
        return Result(bos.toByteArray(), person)
    }

    private fun boxBlur(src: IntArray, w: Int, h: Int, r: Int): IntArray {
        val tmp = IntArray(w * h)
        blurPass(src, tmp, w, h, r, true)
        val dst = IntArray(w * h)
        blurPass(tmp, dst, w, h, r, false)
        return dst
    }

    private fun blurPass(
        src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean
    ) {
        val lines = if (horizontal) h else w
        val len = if (horizontal) w else h
        val div = 2 * r + 1
        for (line in 0 until lines) {
            var sr = 0
            var sg = 0
            var sb = 0
            for (i in -r..r) {
                val c = i.coerceIn(0, len - 1)
                val p = src[if (horizontal) line * w + c else c * w + line]
                sr += (p shr 16) and 0xFF
                sg += (p shr 8) and 0xFF
                sb += p and 0xFF
            }
            for (i in 0 until len) {
                val o = if (horizontal) line * w + i else i * w + line
                dst[o] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val ca = (i + r + 1).coerceIn(0, len - 1)
                val cr = (i - r).coerceIn(0, len - 1)
                val add = src[if (horizontal) line * w + ca else ca * w + line]
                val rem = src[if (horizontal) line * w + cr else cr * w + line]
                sr += ((add shr 16) and 0xFF) - ((rem shr 16) and 0xFF)
                sg += ((add shr 8) and 0xFF) - ((rem shr 8) and 0xFF)
                sb += (add and 0xFF) - (rem and 0xFF)
            }
        }
    }
}
