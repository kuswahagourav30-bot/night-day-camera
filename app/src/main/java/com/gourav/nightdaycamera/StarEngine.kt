package com.gourav.nightdaycamera

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class VideoWriter(private val resolver: ContentResolver, private val w: Int, private val h: Int) {
    private var uri: Uri? = null
    private var pfd: ParcelFileDescriptor? = null
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var track = -1
    private var started = false
    private var pts = 0L
    private val bi = MediaCodec.BufferInfo()

    fun open(tag: String): Boolean {
        return try {
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "NDC_${System.currentTimeMillis()}_$tag.mp4")
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/NightDayCamera")
            }
            val u = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v) ?: return false
            val p = resolver.openFileDescriptor(u, "rw") ?: return false
            val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
            f.setInteger(
                MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            )
            f.setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
            f.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            f.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
            muxer = MediaMuxer(p.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            uri = u
            pfd = p
            codec = c
            true
        } catch (t: Throwable) {
            false
        }
    }

    private fun drain(end: Boolean) {
        val c = codec ?: return
        val m = muxer ?: return
        var guard = 0
        while (true) {
            val idx = c.dequeueOutputBuffer(bi, if (end) 10_000L else 0L)
            if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!end) return
                guard++
                if (guard > 300) return
            } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = m.addTrack(c.outputFormat)
                m.start()
                started = true
            } else if (idx >= 0) {
                val buf = c.getOutputBuffer(idx)
                if ((bi.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) bi.size = 0
                if (bi.size > 0 && started && buf != null) {
                    buf.position(bi.offset)
                    buf.limit(bi.offset + bi.size)
                    m.writeSampleData(track, buf, bi)
                }
                c.releaseOutputBuffer(idx, false)
                if ((bi.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
            }
        }
    }

    private fun fill(img: Image, argb: IntArray) {
        val pl = img.planes
        val yb = pl[0].buffer
        val yr = pl[0].rowStride
        val yp = pl[0].pixelStride
        val ub = pl[1].buffer
        val ur = pl[1].rowStride
        val up = pl[1].pixelStride
        val vb = pl[2].buffer
        val vr = pl[2].rowStride
        val vp = pl[2].pixelStride
        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = argb[y * w + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val yy = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                yb.put(y * yr + x * yp, yy.coerceIn(0, 255).toByte())
                if ((y and 1) == 0 && (x and 1) == 0) {
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    ub.put((y / 2) * ur + (x / 2) * up, u.coerceIn(0, 255).toByte())
                    vb.put((y / 2) * vr + (x / 2) * vp, v.coerceIn(0, 255).toByte())
                }
            }
        }
    }

    fun add(argb: IntArray) {
        val c = codec ?: return
        var idx = -1
        var guard = 0
        while (idx < 0 && guard < 500) {
            idx = c.dequeueInputBuffer(10_000L)
            drain(false)
            guard++
        }
        if (idx < 0) return
        val img = c.getInputImage(idx)
        if (img != null) fill(img, argb)
        c.queueInputBuffer(idx, 0, w * h * 3 / 2, pts, 0)
        pts += 33_333L
        drain(false)
    }

    fun finish(): Uri? {
        val c = codec ?: return null
        try {
            var eos = -1
            var guard = 0
            while (eos < 0 && guard < 500) {
                eos = c.dequeueInputBuffer(10_000L)
                drain(false)
                guard++
            }
            if (eos >= 0) c.queueInputBuffer(eos, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            drain(true)
            c.stop()
            c.release()
            if (started) muxer?.stop()
            muxer?.release()
            pfd?.close()
        } catch (t: Throwable) {
            return null
        }
        return if (started) uri else null
    }
}

class TrailStack {
    private var m: ByteArray? = null
    var w = 0
    var h = 0
    var rot = 0
    var count = 0
    private val lut = IntArray(256) { (255f * (1f - exp(-it / 45f))).toInt().coerceIn(0, 255) }

    fun add(argb: IntArray, iw: Int, ih: Int, rotation: Int) {
        var mm = m
        if (mm == null) {
            mm = ByteArray(iw * ih * 3)
            m = mm
            w = iw
            h = ih
            rot = rotation
        }
        if (iw != w || ih != h) return
        val hist = IntArray(256)
        var n = 0
        var i = 0
        while (i < argb.size) {
            val c = argb[i]
            hist[((((c shr 16) and 0xFF) * 3 + ((c shr 8) and 0xFF) * 6 + (c and 0xFF)) / 10)]++
            n++
            i += 7
        }
        var acc = 0
        var med = 0
        for (v in 0..255) {
            acc += hist[v]
            if (acc >= n / 2) {
                med = v
                break
            }
        }
        val floor = med + 10
        for (p in argb.indices) {
            val c = argb[p]
            val j = p * 3
            val r = ((c shr 16) and 0xFF) - floor
            val g = ((c shr 8) and 0xFF) - floor
            val b = (c and 0xFF) - floor
            if (r > (mm[j].toInt() and 0xFF)) mm[j] = r.toByte()
            if (g > (mm[j + 1].toInt() and 0xFF)) mm[j + 1] = g.toByte()
            if (b > (mm[j + 2].toInt() and 0xFF)) mm[j + 2] = b.toByte()
        }
        count++
    }

    fun frameBitmap(): Bitmap {
        val mm = m ?: return Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        val out = IntArray(w * h)
        for (p in out.indices) {
            val j = p * 3
            val r = lut[mm[j].toInt() and 0xFF]
            val g = lut[mm[j + 1].toInt() and 0xFF]
            val b = lut[mm[j + 2].toInt() and 0xFF]
            out[p] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val bmp = Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
        if (rot == 0) return bmp
        val mat = Matrix()
        mat.postRotate(rot.toFloat())
        val up = Bitmap.createBitmap(bmp, 0, 0, w, h, mat, true)
        bmp.recycle()
        return up
    }

    fun photoBytes(): ByteArray {
        val bmp = frameBitmap()
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 100, bos)
        return bos.toByteArray()
    }
}

class StarStack {
    private var sum: FloatArray? = null
    private var cnt: ShortArray? = null
    private var w = 0
    private var h = 0
    private var rotation = 0
    var count = 0
        private set
    private var refX = IntArray(0)
    private var refY = IntArray(0)
    private var maxShift = 0
    private val range = 12

    private fun lumaOf(px: IntArray): ByteArray = ByteArray(px.size) {
        val c = px[it]
        ((((c shr 16) and 0xFF) * 3 + ((c shr 8) and 0xFF) * 6 + (c and 0xFF)) / 10).toByte()
    }

    private fun blocks(l: ByteArray): IntArray {
        val bw = (w + 15) / 16
        val bh = (h + 15) / 16
        val s = IntArray(bw * bh)
        val n = IntArray(bw * bh)
        for (y in 0 until h) {
            val row = (y shr 4) * bw
            for (x in 0 until w) {
                s[row + (x shr 4)] += l[y * w + x].toInt() and 0xFF
                n[row + (x shr 4)]++
            }
        }
        for (i in s.indices) s[i] = if (n[i] > 0) s[i] / n[i] else 0
        return s
    }

    fun add(jpeg: ByteArray, rot: Int, align: Boolean) {
        val opts = BitmapFactory.Options()
        opts.inSampleSize = 2
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: return
        val bw0 = bmp.width
        val bh0 = bmp.height
        if (sum == null) {
            sum = FloatArray(bw0 * bh0 * 3)
            cnt = ShortArray(bw0 * bh0)
            w = bw0
            h = bh0
            rotation = rot
        }
        if (bw0 != w || bh0 != h) {
            bmp.recycle()
            return
        }
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        val l = lumaOf(px)
        val bm = blocks(l)
        val bwB = (w + 15) / 16
        var dx = 0
        var dy = 0
        if (count == 0) {
            val hist = IntArray(256)
            for (i in l.indices) {
                val v = (l[i].toInt() and 0xFF) - bm[(i / w shr 4) * bwB + ((i % w) shr 4)]
                if (v > 0) hist[min(255, v)]++
            }
            var acc = 0
            var thr = 255
            for (v in 255 downTo 1) {
                acc += hist[v]
                if (acc >= 900) {
                    thr = v
                    break
                }
            }
            val xs = ArrayList<Int>()
            val ys = ArrayList<Int>()
            for (i in l.indices) {
                val x = i % w
                val y = i / w
                val v = (l[i].toInt() and 0xFF) - bm[(y shr 4) * bwB + (x shr 4)]
                if (v >= thr && v > 12 && x > range && y > range && x < w - range && y < h - range) {
                    xs.add(x)
                    ys.add(y)
                }
            }
            val step = max(1, xs.size / 700)
            val cx = ArrayList<Int>()
            val cy = ArrayList<Int>()
            var k = 0
            while (k < xs.size) {
                cx.add(xs[k])
                cy.add(ys[k])
                k += step
            }
            refX = cx.toIntArray()
            refY = cy.toIntArray()
        } else if (align && refX.isNotEmpty()) {
            var best = -1L
            for (ddy in -range..range) {
                for (ddx in -range..range) {
                    var s = 0L
                    for (k in refX.indices) {
                        val x = refX[k] + ddx
                        val y = refY[k] + ddy
                        if (x < 0 || y < 0 || x >= w || y >= h) continue
                        val v = (l[y * w + x].toInt() and 0xFF) - bm[(y shr 4) * bwB + (x shr 4)]
                        if (v > 0) s += v
                    }
                    if (s > best) {
                        best = s
                        dx = ddx
                        dy = ddy
                    }
                }
            }
            maxShift = max(maxShift, max(kotlin.math.abs(dx), kotlin.math.abs(dy)))
        }
        val sm = sum ?: return
        val cn = cnt ?: return
        for (y in 0 until h) {
            val sy = y + dy
            if (sy < 0 || sy >= h) continue
            for (x in 0 until w) {
                val sx = x + dx
                if (sx < 0 || sx >= w) continue
                val c = px[sy * w + sx]
                val i = y * w + x
                val j = i * 3
                sm[j] += ((c shr 16) and 0xFF).toFloat()
                sm[j + 1] += ((c shr 8) and 0xFF).toFloat()
                sm[j + 2] += (c and 0xFF).toFloat()
                cn[i] = (cn[i] + 1).toShort()
            }
        }
        count++
    }

    private fun asinh(x: Float): Float = ln(x + sqrt(x * x + 1f))

    fun finish(boost: Int): ByteArray? {
        val s = sum ?: return null
        val cn = cnt ?: return null
        if (count == 0) return null
        val n = w * h
        for (i in 0 until n) {
            val k = max(1, cn[i].toInt())
            val j = i * 3
            s[j] /= k
            s[j + 1] /= k
            s[j + 2] /= k
        }
        val bsz = 32
        val gw = (w + bsz - 1) / bsz
        val gh = (h + bsz - 1) / bsz
        val bg = Array(3) { FloatArray(gw * gh) }
        for (gy in 0 until gh) {
            for (gx in 0 until gw) {
                val x1 = min(w, gx * bsz + bsz)
                val y1 = min(h, gy * bsz + bsz)
                var sr = 0f
                var sg = 0f
                var sb = 0f
                var nn = 0
                for (y in gy * bsz until y1) {
                    for (x in gx * bsz until x1) {
                        val j = (y * w + x) * 3
                        sr += s[j]
                        sg += s[j + 1]
                        sb += s[j + 2]
                        nn++
                    }
                }
                bg[0][gy * gw + gx] = sr / nn
                bg[1][gy * gw + gx] = sg / nn
                bg[2][gy * gw + gx] = sb / nn
            }
        }
        val hist = IntArray(256)
        for (y in 0 until h) {
            val fy = (y / bsz.toFloat() - 0.5f).coerceIn(0f, gh - 1f)
            val y0 = fy.toInt()
            val y1 = min(gh - 1, y0 + 1)
            val ty = fy - y0
            for (x in 0 until w) {
                val fx = (x / bsz.toFloat() - 0.5f).coerceIn(0f, gw - 1f)
                val x0 = fx.toInt()
                val x1 = min(gw - 1, x0 + 1)
                val tx = fx - x0
                val j = (y * w + x) * 3
                for (c in 0..2) {
                    val g = bg[c]
                    val top = g[y0 * gw + x0] * (1 - tx) + g[y0 * gw + x1] * tx
                    val bot = g[y1 * gw + x0] * (1 - tx) + g[y1 * gw + x1] * tx
                    val b = top * (1 - ty) + bot * ty
                    s[j + c] = max(0f, s[j + c] - 0.97f * b)
                }
                hist[((s[j] * 3 + s[j + 1] * 6 + s[j + 2]) / 10f).toInt().coerceIn(0, 255)]++
            }
        }
        var acc = 0
        var white = 8f
        val hi = (n * 0.999f).toInt()
        for (v in 0..255) {
            acc += hist[v]
            if (acc >= hi) {
                white = max(8f, v.toFloat())
                break
            }
        }
        val a = 10f + boost * 0.4f
        val na = asinh(a)
        val lut = IntArray(1024) { (255f * asinh(a * (it / 682f)) / na).toInt().coerceIn(0, 255) }
        val out = IntArray(n)
        for (i in 0 until n) {
            val j = i * 3
            val r = lut[(s[j] / white * 682f).toInt().coerceIn(0, 1023)]
            val g = lut[(s[j + 1] / white * 682f).toInt().coerceIn(0, 1023)]
            val b = lut[(s[j + 2] / white * 682f).toInt().coerceIn(0, 1023)]
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        sum = null
        cnt = null
        var bmp = Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
        val cut = maxShift + 2
        bmp = Bitmap.createBitmap(bmp, cut, cut, w - 2 * cut, h - 2 * cut)
        if (rotation != 0) {
            val mat = Matrix()
            mat.postRotate(rotation.toFloat())
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, mat, true)
            val top = (bmp.height * 0.126f).toInt()
            bmp = Bitmap.createBitmap(bmp, 0, top, bmp.width, bmp.height - top)
        }
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 100, bos)
        return bos.toByteArray()
    }
}
