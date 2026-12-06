package com.gourav.nightdaycamera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.camera.core.ImageProxy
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

    @Volatile var focusX = 0.5f
    @Volatile var focusY = 0.52f

    private val photoSegmenter by lazy {
        Segmentation.getClient(
            SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                .build()
        )
    }

    private val liveSegmenter by lazy {
        Segmentation.getClient(
            SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
                .build()
        )
    }

    // ---------- Segmentation ----------

    private fun segment(bmp: Bitmap, live: Boolean): FloatArray? {
        var result: FloatArray? = null
        val latch = CountDownLatch(1)
        try {
            val seg = if (live) liveSegmenter else photoSegmenter
            seg.process(InputImage.fromBitmap(bmp, 0))
                .addOnSuccessListener { m ->
                    try {
                        if (m.width == bmp.width && m.height == bmp.height) {
                            val bb = m.buffer
                            bb.rewind()
                            val arr = FloatArray(m.width * m.height)
                            for (i in arr.indices) {
                                val v = bb.float
                                arr[i] = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f
                            }
                            result = arr
                        }
                    } catch (t: Throwable) {
                        // ignore, fallback mask is used
                    }
                    latch.countDown()
                }
                .addOnFailureListener { latch.countDown() }
        } catch (t: Throwable) {
            latch.countDown()
        }
        latch.await(if (live) 400L else 10000L, TimeUnit.MILLISECONDS)
        return result
    }

    // ---------- Filters ----------

    private fun boxMean(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)
        val div = (2 * r + 1).toFloat()
        for (y in 0 until h) {
            val row = y * w
            var s = 0f
            for (i in -r..r) s += src[row + i.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = s / div
                s += src[row + (x + r + 1).coerceIn(0, w - 1)] - src[row + (x - r).coerceIn(0, w - 1)]
            }
        }
        for (x in 0 until w) {
            var s = 0f
            for (i in -r..r) s += tmp[i.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = s / div
                s += tmp[(y + r + 1).coerceIn(0, h - 1) * w + x] - tmp[(y - r).coerceIn(0, h - 1) * w + x]
            }
        }
        return out
    }

    private fun guided(guide: FloatArray, p: FloatArray, w: Int, h: Int, r: Int, eps: Float): FloatArray {
        val n = w * h
        val meanI = boxMean(guide, w, h, r)
        val meanP = boxMean(p, w, h, r)
        val corrI = boxMean(FloatArray(n) { guide[it] * guide[it] }, w, h, r)
        val corrIp = boxMean(FloatArray(n) { guide[it] * p[it] }, w, h, r)
        val a = FloatArray(n)
        val b = FloatArray(n)
        for (i in 0 until n) {
            val varI = corrI[i] - meanI[i] * meanI[i]
            val covIp = corrIp[i] - meanI[i] * meanP[i]
            a[i] = covIp / (varI + eps)
            b[i] = meanP[i] - a[i] * meanI[i]
        }
        val ma = boxMean(a, w, h, r)
        val mb = boxMean(b, w, h, r)
        return FloatArray(n) { (ma[it] * guide[it] + mb[it]).coerceIn(0f, 1f) }
    }

    private fun distanceFrom(mask: FloatArray, w: Int, h: Int): FloatArray {
        val d = FloatArray(w * h) { if (mask[it] > 0.5f) 0f else 1e9f }
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                var v = d[i]
                if (x > 0) v = min(v, d[i - 1] + 1f)
                if (y > 0) {
                    v = min(v, d[i - w] + 1f)
                    if (x > 0) v = min(v, d[i - w - 1] + 1.414f)
                    if (x < w - 1) v = min(v, d[i - w + 1] + 1.414f)
                }
                d[i] = v
            }
        }
        for (y in h - 1 downTo 0) {
            for (x in w - 1 downTo 0) {
                val i = y * w + x
                var v = d[i]
                if (x < w - 1) v = min(v, d[i + 1] + 1f)
                if (y < h - 1) {
                    v = min(v, d[i + w] + 1f)
                    if (x < w - 1) v = min(v, d[i + w + 1] + 1.414f)
                    if (x > 0) v = min(v, d[i + w - 1] + 1.414f)
                }
                d[i] = v
            }
        }
        return d
    }

    // ---------- Mask ----------

    private fun ellipseMask(w: Int, h: Int): FloatArray {
        val cx = focusX
        val cy = focusY
        val mask = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val dx = (x / (w - 1f) - cx) / 0.28f
                val dy = (y / (h - 1f) - cy) / 0.34f
                val d = sqrt(dx * dx + dy * dy)
                val t = ((d - 0.85f) / 0.45f).coerceIn(0f, 1f)
                mask[y * w + x] = 1f - t * t * (3f - 2f * t)
            }
        }
        return mask
    }

    private fun buildMask(
        raw: FloatArray?, w: Int, h: Int, guideRgb: IntArray, scale: Float, refine: Boolean
    ): Pair<FloatArray, Boolean> {
        var person = false
        if (raw != null && raw.size == w * h) {
            var cnt = 0
            for (v in raw) if (v > 0.5f) cnt++
            val coverage = cnt.toFloat() / raw.size
            person = coverage >= 0.02f && coverage <= 0.97f
        }
        if (person && raw != null) {
            val shaped = FloatArray(raw.size) {
                val a = ((raw[it] - 0.3f) / 0.4f).coerceIn(0f, 1f)
                a * a * (3f - 2f * a)
            }
            if (!refine) return Pair(shaped, true)
            val luma = FloatArray(w * h) {
                val c = guideRgb[it]
                (0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) +
                    0.114f * (c and 0xFF)) / 255f
            }
            val r = max(2, (8 * scale).toInt())
            val refined = guided(luma, shaped, w, h, r, 0.004f)
            val out = FloatArray(refined.size) {
                val v = refined[it]
                val a = if (v.isFinite()) ((v - 0.2f) / 0.6f).coerceIn(0f, 1f) else shaped[it]
                a * a * (3f - 2f * a)
            }
            return Pair(out, true)
        }
        return Pair(ellipseMask(w, h), false)
    }

    // ---------- Background with depth blur and bokeh ----------

    private fun maskedBlurLevels(
        rgb: IntArray, w: Int, h: Int, mask: FloatArray, radii: IntArray, passes: Int
    ): Array<Array<FloatArray>> {
        val n = w * h
        val bgW = FloatArray(n) { 1f - mask[it] }
        val r0 = FloatArray(n)
        val g0 = FloatArray(n)
        val b0 = FloatArray(n)
        for (i in 0 until n) {
            val c = rgb[i]
            r0[i] = ((c shr 16) and 0xFF) * bgW[i]
            g0[i] = ((c shr 8) and 0xFF) * bgW[i]
            b0[i] = (c and 0xFF) * bgW[i]
        }
        return Array(radii.size) { k ->
            var rr = r0
            var gg = g0
            var bb = b0
            var ww = bgW
            for (p in 0 until passes) {
                rr = boxMean(rr, w, h, radii[k])
                gg = boxMean(gg, w, h, radii[k])
                bb = boxMean(bb, w, h, radii[k])
                ww = boxMean(ww, w, h, radii[k])
            }
            val outR = FloatArray(n)
            val outG = FloatArray(n)
            val outB = FloatArray(n)
            for (i in 0 until n) {
                val wt = ww[i]
                if (wt > 0.02f) {
                    outR[i] = (rr[i] / wt).coerceIn(0f, 255f)
                    outG[i] = (gg[i] / wt).coerceIn(0f, 255f)
                    outB[i] = (bb[i] / wt).coerceIn(0f, 255f)
                } else {
                    val c = rgb[i]
                    outR[i] = ((c shr 16) and 0xFF).toFloat()
                    outG[i] = ((c shr 8) and 0xFF).toFloat()
                    outB[i] = (c and 0xFF).toFloat()
                }
            }
            arrayOf(outR, outG, outB)
        }
    }

    private fun backgroundLayer(
        rgb: IntArray, w: Int, h: Int, mask: FloatArray, level: Int, scale: Float, passes: Int
    ): IntArray {
        val base = when (level) {
            1 -> intArrayOf(3, 6, 10)
            2 -> intArrayOf(4, 9, 16)
            else -> intArrayOf(6, 13, 24)
        }
        val radii = IntArray(3) { max(1, (base[it] * scale).toInt()) }
        val lv = maskedBlurLevels(rgb, w, h, mask, radii, passes)
        val dist = distanceFrom(mask, w, h)
        val dMax = 0.22f * max(w, h)

        val hl = FloatArray(w * h)
        for (i in hl.indices) {
            val c = rgb[i]
            val l = 0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) +
                0.114f * (c and 0xFF)
            hl[i] = ((l - 205f) / 50f).coerceIn(0f, 1f) * (1f - mask[i])
        }
        var hb = hl
        for (p in 0 until passes) hb = boxMean(hb, w, h, radii[1])

        val out = IntArray(w * h)
        for (i in out.indices) {
            val t = (dist[i] / dMax).coerceIn(0f, 1f) * 2f
            val i0 = if (t < 1f) 0 else 1
            val i1 = i0 + 1
            val f = if (t < 1f) t else t - 1f
            val glow = hb[i] * 130f
            val r = ((lv[i0][0][i] * (1f - f) + lv[i1][0][i] * f) + glow) * 0.96f
            val g = ((lv[i0][1][i] * (1f - f) + lv[i1][1][i] * f) + glow) * 0.96f
            val b = ((lv[i0][2][i] * (1f - f) + lv[i1][2][i] * f) + glow) * 0.96f
            val ri = if (r.isFinite()) r.toInt().coerceIn(0, 255) else 0
            val gi = if (g.isFinite()) g.toInt().coerceIn(0, 255) else 0
            val bi = if (b.isFinite()) b.toInt().coerceIn(0, 255) else 0
            out[i] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
        }
        return out
    }

    // ---------- Live preview: full portrait frame from one camera frame ----------

    fun liveOverlay(image: ImageProxy, blurLevel: Int): Bitmap? {
        val rot = image.imageInfo.rotationDegrees
        val step = 2
        val sw = image.width / step
        val sh = image.height / step
        if (sw < 16 || sh < 16) return null
        val yP = image.planes[0]
        val uP = image.planes[1]
        val vP = image.planes[2]
        val yb = yP.buffer
        val ub = uP.buffer
        val vb = vP.buffer
        val ints = IntArray(sw * sh)
        for (y in 0 until sh) {
            val yy = y * step
            for (x in 0 until sw) {
                val xx = x * step
                val yv = yb.get(yy * yP.rowStride + xx).toInt() and 0xFF
                val uIdx = (yy / 2) * uP.rowStride + (xx / 2) * uP.pixelStride
                val vIdx = (yy / 2) * vP.rowStride + (xx / 2) * vP.pixelStride
                val u = (ub.get(uIdx).toInt() and 0xFF) - 128
                val v = (vb.get(vIdx).toInt() and 0xFF) - 128
                val r = (yv + 1.402f * v).toInt().coerceIn(0, 255)
                val g = (yv - 0.344f * u - 0.714f * v).toInt().coerceIn(0, 255)
                val b = (yv + 1.772f * u).toInt().coerceIn(0, 255)
                ints[y * sw + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        var bmp = Bitmap.createBitmap(ints, sw, sh, Bitmap.Config.ARGB_8888)
        if (rot != 0) {
            val m = Matrix()
            m.postRotate(rot.toFloat())
            bmp = Bitmap.createBitmap(bmp, 0, 0, sw, sh, m, true)
        }
        val w = bmp.width
        val h = bmp.height
        val fullRgb = IntArray(w * h)
        bmp.getPixels(fullRgb, 0, w, 0, 0, w, h)

        val smW = max(2, w / 2)
        val smH = max(2, h / 2)
        val small = Bitmap.createScaledBitmap(bmp, smW, smH, true)
        val smRgb = IntArray(smW * smH)
        small.getPixels(smRgb, 0, smW, 0, 0, smW, smH)
        val scale = max(smW, smH) / 640f

        val raw = segment(small, true)
        val mask = buildMask(raw, smW, smH, smRgb, scale, false).first

        val bgSmallInts = backgroundLayer(smRgb, smW, smH, mask, blurLevel, scale, 2)
        val bgSmall = Bitmap.createBitmap(bgSmallInts, smW, smH, Bitmap.Config.ARGB_8888)
        val bgFull = Bitmap.createScaledBitmap(bgSmall, w, h, true)
        val bgRgb = IntArray(w * h)
        bgFull.getPixels(bgRgb, 0, w, 0, 0, w, h)

        val mx0 = IntArray(w)
        val mx1 = IntArray(w)
        val mfx = FloatArray(w)
        for (x in 0 until w) {
            val f = x * (smW - 1f) / (w - 1f)
            val i0 = min(f.toInt(), smW - 1)
            mx0[x] = i0
            mx1[x] = min(i0 + 1, smW - 1)
            mfx[x] = f - i0
        }
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val f = y * (smH - 1f) / (h - 1f)
            val j0 = min(f.toInt(), smH - 1)
            val j1 = min(j0 + 1, smH - 1)
            val fy = f - j0
            val b0 = j0 * smW
            val b1 = j1 * smW
            for (x in 0 until w) {
                val fx = mfx[x]
                val top = mask[b0 + mx0[x]] * (1f - fx) + mask[b0 + mx1[x]] * fx
                val bot = mask[b1 + mx0[x]] * (1f - fx) + mask[b1 + mx1[x]] * fx
                val a = top * (1f - fy) + bot * fy
                val i = y * w + x
                val p = fullRgb[i]
                val q = bgRgb[i]
                if (a >= 0.995f) {
                    out[i] = p
                } else if (a <= 0.005f) {
                    out[i] = q
                } else {
                    val rr = (((p shr 16) and 0xFF) * a + ((q shr 16) and 0xFF) * (1f - a)).toInt()
                    val gg = (((p shr 8) and 0xFF) * a + ((q shr 8) and 0xFF) * (1f - a)).toInt()
                    val bb = ((p and 0xFF) * a + (q and 0xFF) * (1f - a)).toInt()
                    out[i] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                }
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    // ---------- Final photo ----------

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

        val shrink = 640f / max(w, h).toFloat()
        val sw = max(2, (w * shrink).toInt())
        val sh = max(2, (h * shrink).toInt())
        val small = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val smallGraded = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val m2 = Matrix(mat)
        m2.postScale(sw.toFloat() / w, sh.toFloat() / h)
        Canvas(small).drawBitmap(bmp, m2, plainPaint)
        Canvas(smallGraded).drawBitmap(bmp, m2, gradePaint)

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(bmp, mat, gradePaint)
        bmp.recycle()

        val scale = max(sw, sh) / 640f
        val smallRgb = IntArray(sw * sh)
        small.getPixels(smallRgb, 0, sw, 0, 0, sw, sh)
        val raw = segment(small, false)
        small.recycle()
        val mp = buildMask(raw, sw, sh, smallRgb, scale, true)
        val mask = mp.first
        val person = mp.second

        val gradedRgb = IntArray(sw * sh)
        smallGraded.getPixels(gradedRgb, 0, sw, 0, 0, sw, sh)
        smallGraded.recycle()
        val bgInts = backgroundLayer(gradedRgb, sw, sh, mask, blurLevel, scale, 3)
        val bgSmall = Bitmap.createBitmap(bgInts, sw, sh, Bitmap.Config.ARGB_8888)
        val bgFull = Bitmap.createScaledBitmap(bgSmall, w, h, true)
        bgSmall.recycle()

        val mx0 = IntArray(w)
        val mx1 = IntArray(w)
        val mfx = FloatArray(w)
        for (x in 0 until w) {
            val f = x * (sw - 1f) / (w - 1f)
            val i0 = min(f.toInt(), sw - 1)
            mx0[x] = i0
            mx1[x] = min(i0 + 1, sw - 1)
            mfx[x] = f - i0
        }
        val rowFg = IntArray(w)
        val rowBg = IntArray(w)
        for (y in 0 until h) {
            val f = y * (sh - 1f) / (h - 1f)
            val j0 = min(f.toInt(), sh - 1)
            val j1 = min(j0 + 1, sh - 1)
            val fy = f - j0
            val b0 = j0 * sw
            val b1 = j1 * sw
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
}
