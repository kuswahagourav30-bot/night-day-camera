package com.gourav.nightdaycamera

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.view.PreviewView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max

object AutoFocus {

    private val seg by lazy {
        Segmentation.getClient(
            SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
                .build()
        )
    }

    fun attach(
        activity: AppCompatActivity,
        pv: PreviewView,
        cam: () -> Camera?,
        onRestart: () -> Unit,
        enabled: () -> Boolean
    ) {
        val handler = Handler(Looper.getMainLooper())
        var first = true
        var on = false
        var busy = false
        var lastX = -1f
        var lastY = -1f
        var lastAt = 0L

        val tick = object : Runnable {
            override fun run() {
                if (!on) return
                if (enabled() && !busy) {
                    busy = true
                    try {
                        val bmp = pv.bitmap
                        if (bmp == null) {
                            busy = false
                        } else {
                            val sw = 160
                            val sh = max(2, (160f * bmp.height / bmp.width).toInt())
                            val small = Bitmap.createScaledBitmap(bmp, sw, sh, true)
                            seg.process(InputImage.fromBitmap(small, 0))
                                .addOnSuccessListener { m ->
                                    try {
                                        val bb = m.buffer
                                        bb.rewind()
                                        val mw = m.width
                                        val mh = m.height
                                        var cnt = 0
                                        var sx = 0f
                                        var sy = 0f
                                        for (y in 0 until mh) {
                                            for (x in 0 until mw) {
                                                if (bb.float > 0.6f) {
                                                    cnt++
                                                    sx += x
                                                    sy += y
                                                }
                                            }
                                        }
                                        if (cnt > mw * mh * 0.03f) {
                                            val nx = sx / cnt / mw
                                            val ny = sy / cnt / mh
                                            val now = System.currentTimeMillis()
                                            val moved = lastX < 0f || abs(nx - lastX) > 0.08f ||
                                                abs(ny - lastY) > 0.08f
                                            if (moved || now - lastAt > 6000L) {
                                                lastX = nx
                                                lastY = ny
                                                lastAt = now
                                                val p = pv.meteringPointFactory
                                                    .createPoint(nx * pv.width, ny * pv.height)
                                                cam()?.cameraControl?.startFocusAndMetering(
                                                    FocusMeteringAction.Builder(
                                                        p, FocusMeteringAction.FLAG_AF
                                                    ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
                                                )
                                            }
                                        }
                                    } catch (t: Throwable) {
                                        // ignore
                                    }
                                    busy = false
                                }
                                .addOnFailureListener { busy = false }
                        }
                    } catch (t: Throwable) {
                        busy = false
                    }
                }
                handler.postDelayed(this, 1200)
            }
        }

        activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                if (first) first = false else onRestart()
                on = true
                handler.removeCallbacks(tick)
                handler.postDelayed(tick, 1500)
            } else if (event == Lifecycle.Event.ON_STOP) {
                on = false
                handler.removeCallbacks(tick)
            }
        })
    }
}
