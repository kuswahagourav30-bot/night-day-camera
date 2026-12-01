package com.gourav.nightdaycamera

import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import kotlin.math.abs
import kotlin.math.atan2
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

    fun copyFrom(o: GradeState) {
        shX = o.shX; shY = o.shY; shAmt = o.shAmt
        miX = o.miX; miY = o.miY; miAmt = o.miAmt
        hiX = o.hiX; hiY = o.hiY; hiAmt = o.hiAmt
        brightness = o.brightness; contrast = o.contrast; colors = o.colors
    }

    fun serialize(): String =
        listOf(shX, shY, shAmt, miX, miY, miAmt, hiX, hiY, hiAmt, brightness, contrast, colors)
            .joinToString(",")

    companion object {
        fun parse(s: String): GradeState? {
            val p = s.split(",").mapNotNull { it.toFloatOrNull() }
            if (p.size != 12) return null
            val g = GradeState()
            g.shX = p[0]; g.shY = p[1]; g.shAmt = p[2]
            g.miX = p[3]; g.miY = p[4]; g.miAmt = p[5]
            g.hiX = p[6]; g.hiY = p[7]; g.hiAmt = p[8]
            g.brightness = p[9]; g.contrast = p[10]; g.colors = p[11]
            return g
        }
    }
}

object GradeEngine {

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
            abs(s.brightness) + abs(s.contrast) + abs(s.colors) < 0.01f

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
        sat.setSaturation(1f + s.colors * 0.8f)
        val result = ColorMatrix(tint)
        result.postConcat(contrast)
        result.postConcat(sat)
        return result
    }

    fun filter(s: GradeState): ColorMatrixColorFilter = ColorMatrixColorFilter(build(s))

    fun preset(name: String): GradeState {
        val g = GradeState()
        when (name) {
            "Auto" -> {
                g.contrast = 0.15f; g.colors = 0.15f; g.brightness = 0.03f
            }
            "Film" -> {
                g.shX = -0.4f; g.shY = -0.05f; g.hiX = 0.35f; g.hiY = 0.2f
                g.contrast = 0.12f; g.colors = -0.05f
            }
            "Vintage" -> {
                g.shX = 0.15f; g.shY = -0.26f; g.hiX = 0.5f; g.hiY = 0.3f
                g.contrast = -0.15f; g.colors = -0.2f; g.brightness = 0.04f
            }
            "Teal" -> {
                g.shX = -0.7f; g.shY = -0.1f; g.hiX = 0.52f; g.hiY = 0.3f
                g.contrast = 0.2f; g.colors = 0.1f
            }
        }
        return g
    }
}
