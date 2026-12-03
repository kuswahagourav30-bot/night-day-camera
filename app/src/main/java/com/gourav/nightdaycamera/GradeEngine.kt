package com.gourav.nightdaycamera

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class GradeState {
    var shX = 0f
    var shY = 0f
    var shAmt = 0.5f
    var miX = 0f
    var miY = 0f
    var miAmt = 0.5f
    var hiX = 0f
    var hiY = 0f
    var hiAmt = 0.5f
    var brightness = 0f
    var contrast = 0f
    var colors = 0f
    var vignette = 0f
    var fade = 0f

    fun copyFrom(o: GradeState) {
        shX = o.shX; shY = o.shY; shAmt = o.shAmt
        miX = o.miX; miY = o.miY; miAmt = o.miAmt
        hiX = o.hiX; hiY = o.hiY; hiAmt = o.hiAmt
        brightness = o.brightness; contrast = o.contrast; colors = o.colors
        vignette = o.vignette; fade = o.fade
    }

    fun scaled(k: Float): GradeState {
        val g = GradeState()
        g.shX = shX * k; g.shY = shY * k; g.shAmt = shAmt
        g.miX = miX * k; g.miY = miY * k; g.miAmt = miAmt
        g.hiX = hiX * k; g.hiY = hiY * k; g.hiAmt = hiAmt
        g.brightness = brightness * k
        g.contrast = contrast * k
        g.colors = colors * k
        g.vignette = vignette * k
        g.fade = fade * k
        return g
    }

    fun serialize(): String =
        listOf(
            shX, shY, shAmt, miX, miY, miAmt, hiX, hiY, hiAmt,
            brightness, contrast, colors, vignette, fade
        ).joinToString(",")

    companion object {
        fun parse(s: String): GradeState? {
            val p = s.split(",").mapNotNull { it.toFloatOrNull() }
            if (p.size != 12 && p.size != 14) return null
            val g = GradeState()
            g.shX = p[0]; g.shY = p[1]; g.shAmt = p[2]
            g.miX = p[3]; g.miY = p[4]; g.miAmt = p[5]
            g.hiX = p[6]; g.hiY = p[7]; g.hiAmt = p[8]
            g.brightness = p[9]; g.contrast = p[10]; g.colors = p[11]
            if (p.size == 14) {
                g.vignette = p[12]
                g.fade = p[13]
            }
            return g
        }
    }
}

object GradeEngine {

    val presetNames = listOf(
        "Auto", "Travel", "Golden", "Cinema", "Cool", "Vivid", "Moody",
        "B&W", "Soft", "Film", "Vintage", "Teal",
        "Noir", "Sepia", "Pastel", "Bleach", "Kodak", "Fuji", "Neon", "Sunset",
        "Matte", "Cyber", "Pop", "Food", "Skin", "Forest", "Ocean", "Night",
        "Mine"
    )

    private const val SH = 0
    private const val MID = 1
    private const val HI = 2

    private fun tintOf(x: Float, y: Float): FloatArray {
        val len = minOf(1f, sqrt(x * x + y * y))
        if (len < 0.001f) return floatArrayOf(0f, 0f, 0f)
        var hue = Math.toDegrees(atan2(y.toDouble(), x.toDouble())).toFloat()
        if (hue < 0f) hue += 360f
        val rgb = Color.HSVToColor(floatArrayOf(hue, 1f, 1f))
        val r = Color.red(rgb) / 255f
        val g = Color.green(rgb) / 255f
        val b = Color.blue(rgb) / 255f
        val m = (r + g + b) / 3f
        return floatArrayOf((r - m) * len, (g - m) * len, (b - m) * len)
    }

    fun isNeutral(s: GradeState): Boolean =
        abs(s.shX) + abs(s.shY) + abs(s.miX) + abs(s.miY) + abs(s.hiX) + abs(s.hiY) +
            abs(s.brightness) + abs(s.contrast) + abs(s.colors) +
            abs(s.vignette) + abs(s.fade) < 0.01f

    fun build(s: GradeState): ColorMatrix {
        val sh = tintOf(s.shX, s.shY)
        val mi = tintOf(s.miX, s.miY)
        val hi = tintOf(s.hiX, s.hiY)
        val shK = s.shAmt * 2f
        val miK = s.miAmt * 2f
        val hiK = s.hiAmt * 2f
        val gain = FloatArray(3)
        val off = FloatArray(3)
        for (i in 0..2) {
            gain[i] = 1f + hi[i] * 0.35f * hiK + mi[i] * 0.15f * miK
            off[i] = (sh[i] * 0.12f * shK + mi[i] * 0.05f * miK + s.brightness * 0.2f) * 255f
        }
        val tint = ColorMatrix(
            floatArrayOf(
                gain[0], 0f, 0f, 0f, off[0],
                0f, gain[1], 0f, 0f, off[1],
                0f, 0f, gain[2], 0f, off[2],
                0f, 0f, 0f, 1f, 0f
            )
        )
        val c = 1f + s.contrast * 0.6f
        val t = (1f - c) * 0.5f * 255f
        val contrast = ColorMatrix(
            floatArrayOf(
                c, 0f, 0f, 0f, t,
                0f, c, 0f, 0f, t,
                0f, 0f, c, 0f, t,
                0f, 0f, 0f, 1f, 0f
            )
        )
        val sat = ColorMatrix()
        sat.setSaturation((1f + s.colors).coerceAtLeast(0f))
        val f = s.fade * 0.15f
        val fade = ColorMatrix(
            floatArrayOf(
                1f - f, 0f, 0f, 0f, f * 127f,
                0f, 1f - f, 0f, 0f, f * 127f,
                0f, 0f, 1f - f, 0f, f * 127f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        val result = ColorMatrix(tint)
        result.postConcat(contrast)
        result.postConcat(sat)
        result.postConcat(fade)
        return result
    }

    fun filter(s: GradeState): ColorMatrixColorFilter = ColorMatrixColorFilter(build(s))

    fun drawVignette(canvas: Canvas, w: Float, h: Float, amount: Float) {
        if (amount <= 0.01f) return
        val radius = Math.hypot((w / 2f).toDouble(), (h / 2f).toDouble()).toFloat()
        val edge = Color.argb((255f * amount * 0.85f).toInt().coerceIn(0, 255), 0, 0, 0)
        val shader = RadialGradient(
            w / 2f, h / 2f, radius,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, edge),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        val paint = Paint()
        paint.shader = shader
        canvas.drawRect(0f, 0f, w, h, paint)
    }

    private fun tone(g: GradeState, zone: Int, deg: Float, len: Float, amt: Float = 0.5f) {
        val x = (len * cos(Math.toRadians(deg.toDouble()))).toFloat()
        val y = (len * sin(Math.toRadians(deg.toDouble()))).toFloat()
        when (zone) {
            SH -> { g.shX = x; g.shY = y; g.shAmt = amt }
            MID -> { g.miX = x; g.miY = y; g.miAmt = amt }
            else -> { g.hiX = x; g.hiY = y; g.hiAmt = amt }
        }
    }

    fun preset(name: String): GradeState {
        val g = GradeState()
        when (name) {
            "Auto" -> {
                g.contrast = 0.15f; g.colors = 0.15f; g.brightness = 0.03f
            }
            "Travel" -> {
                tone(g, HI, 30f, 0.35f); tone(g, SH, 190f, 0.2f)
                g.contrast = 0.2f; g.colors = 0.2f; g.brightness = 0.03f
            }
            "Golden" -> {
                tone(g, HI, 35f, 0.6f); tone(g, MID, 35f, 0.25f); tone(g, SH, 230f, 0.25f)
                g.contrast = 0.22f; g.colors = 0.15f; g.brightness = 0.02f; g.vignette = 0.25f
            }
            "Cinema" -> {
                tone(g, HI, 35f, 0.75f, 0.6f); tone(g, MID, 40f, 0.3f); tone(g, SH, 220f, 0.15f)
                g.contrast = 0.4f; g.colors = -0.35f; g.brightness = -0.03f
                g.vignette = 0.5f; g.fade = 0.1f
            }
            "Cool" -> {
                tone(g, HI, 205f, 0.35f); tone(g, SH, 235f, 0.3f)
                g.contrast = 0.15f; g.colors = 0.05f
            }
            "Vivid" -> {
                g.contrast = 0.25f; g.colors = 0.45f; g.brightness = 0.02f
            }
            "Moody" -> {
                tone(g, SH, 190f, 0.4f); tone(g, HI, 30f, 0.25f)
                g.contrast = 0.35f; g.colors = -0.2f; g.brightness = -0.06f; g.vignette = 0.45f
            }
            "B&W" -> {
                g.colors = -1f; g.contrast = 0.3f; g.vignette = 0.3f
            }
            "Soft" -> {
                tone(g, HI, 40f, 0.15f)
                g.contrast = -0.15f; g.colors = -0.05f; g.brightness = 0.06f; g.fade = 0.5f
            }
            "Film" -> {
                tone(g, SH, 190f, 0.4f); tone(g, HI, 30f, 0.4f)
                g.contrast = 0.12f; g.colors = -0.05f; g.fade = 0.25f; g.vignette = 0.15f
            }
            "Vintage" -> {
                tone(g, HI, 35f, 0.55f); tone(g, SH, 300f, 0.3f)
                g.contrast = -0.15f; g.colors = -0.2f; g.fade = 0.45f
                g.brightness = 0.04f; g.vignette = 0.3f
            }
            "Teal" -> {
                tone(g, SH, 190f, 0.7f); tone(g, HI, 30f, 0.6f)
                g.contrast = 0.2f; g.colors = 0.1f
            }
            "Noir" -> {
                g.colors = -1f; g.contrast = 0.45f; g.brightness = -0.02f; g.vignette = 0.4f
            }
            "Sepia" -> {
                tone(g, HI, 35f, 1f, 1f); tone(g, MID, 35f, 1f, 1f)
                g.colors = -0.8f; g.contrast = 0.1f; g.fade = 0.2f; g.vignette = 0.2f
            }
            "Pastel" -> {
                tone(g, HI, 330f, 0.25f); tone(g, SH, 200f, 0.12f)
                g.contrast = -0.2f; g.colors = -0.15f; g.brightness = 0.1f; g.fade = 0.5f
            }
            "Bleach" -> {
                g.colors = -0.5f; g.contrast = 0.45f; g.fade = 0.1f; g.vignette = 0.2f
            }
            "Kodak" -> {
                tone(g, HI, 40f, 0.45f); tone(g, MID, 30f, 0.2f); tone(g, SH, 10f, 0.15f)
                g.contrast = 0.15f; g.colors = 0.2f; g.fade = 0.15f; g.vignette = 0.15f
            }
            "Fuji" -> {
                tone(g, SH, 160f, 0.35f); tone(g, MID, 150f, 0.15f); tone(g, HI, 110f, 0.15f)
                g.contrast = 0.12f; g.colors = 0.1f; g.fade = 0.1f
            }
            "Neon" -> {
                tone(g, SH, 270f, 0.5f); tone(g, MID, 200f, 0.2f); tone(g, HI, 330f, 0.4f)
                g.contrast = 0.35f; g.colors = 0.35f; g.brightness = -0.03f; g.vignette = 0.35f
            }
            "Sunset" -> {
                tone(g, HI, 25f, 0.7f); tone(g, MID, 20f, 0.35f); tone(g, SH, 300f, 0.3f)
                g.contrast = 0.25f; g.colors = 0.3f; g.vignette = 0.25f
            }
            "Matte" -> {
                g.contrast = -0.1f; g.colors = -0.1f; g.fade = 0.6f; g.brightness = 0.03f
            }
            "Cyber" -> {
                tone(g, SH, 200f, 0.6f); tone(g, HI, 320f, 0.6f)
                g.contrast = 0.3f; g.colors = 0.25f
            }
            "Pop" -> {
                g.contrast = 0.3f; g.colors = 0.6f; g.brightness = 0.03f
            }
            "Food" -> {
                tone(g, HI, 40f, 0.3f); tone(g, MID, 30f, 0.15f)
                g.contrast = 0.2f; g.colors = 0.4f; g.brightness = 0.04f
            }
            "Skin" -> {
                tone(g, MID, 30f, 0.2f); tone(g, HI, 25f, 0.15f)
                g.contrast = 0.05f; g.colors = 0.05f; g.brightness = 0.06f; g.fade = 0.12f
            }
            "Forest" -> {
                tone(g, MID, 120f, 0.3f); tone(g, SH, 160f, 0.3f); tone(g, HI, 70f, 0.2f)
                g.contrast = 0.2f; g.colors = 0.3f
            }
            "Ocean" -> {
                tone(g, HI, 190f, 0.3f); tone(g, SH, 220f, 0.4f); tone(g, MID, 200f, 0.25f)
                g.contrast = 0.2f; g.colors = 0.3f
            }
            "Night" -> {
                tone(g, SH, 220f, 0.3f); tone(g, HI, 40f, 0.15f)
                g.brightness = 0.12f; g.contrast = 0.2f; g.colors = 0.2f
            }
        }
        return g
    }

    fun smartPick(meanY: Float, std: Float, meanU: Float, meanV: Float): String {
        val u = meanU - 128f
        val v = meanV - 128f
        return when {
            meanY < 60f -> "Teal"
            v > 8f && v > u -> if (meanY > 90f) "Golden" else "Travel"
            u > 8f -> if (meanY > 110f) "Vivid" else "Cool"
            u < -4f && v < -4f -> "Vivid"
            std < 40f -> "Film"
            else -> "Travel"
        }
    }
}
