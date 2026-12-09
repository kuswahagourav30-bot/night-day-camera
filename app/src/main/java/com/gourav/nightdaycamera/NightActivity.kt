package com.gourav.nightdaycamera

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ExifInterface
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.pow

class NightActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var info: TextView
    private lateinit var framesBtn: TextView
    private lateinit var expBtn: TextView
    private var imageCapture: ImageCapture? = null
    private var frames = 12
    private var expMs = 2000
    private var running = false
    private var cancel = false
    private val io = Executors.newSingleThreadExecutor()

    private val permission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) startCamera() else finish()
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun chip(label: String): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 13f
        setPadding(dp(16), dp(10), dp(16), dp(10))
        background = GradientDrawable().apply {
            cornerRadius = 60f
            setColor(Color.argb(140, 0, 0, 0))
        }
    }

    private fun lp(g: Int, top: Int, end: Int = 0): FrameLayout.LayoutParams =
        FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = g
            topMargin = dp(top)
            marginEnd = dp(end)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        previewView = PreviewView(this)
        root.addView(
            previewView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        info = chip("Night Sky: starting...")
        root.addView(info, lp(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 60))
        framesBtn = chip("Frames: $frames")
        root.addView(framesBtn, lp(Gravity.TOP or Gravity.END, 140, 16))
        expBtn = chip("Shutter: ${expMs / 1000}s")
        root.addView(expBtn, lp(Gravity.TOP or Gravity.END, 192, 16))
        val shutter = View(this)
        shutter.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
            setStroke(10, Color.DKGRAY)
        }
        root.addView(
            shutter,
            FrameLayout.LayoutParams(dp(76), dp(76)).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(48)
            }
        )
        setContentView(root)

        shutter.setOnClickListener { if (running) cancel = true else takeShots() }
        framesBtn.setOnClickListener {
            frames = when (frames) {
                8 -> 12
                12 -> 20
                else -> 8
            }
            framesBtn.text = "Frames: $frames"
        }
        expBtn.setOnClickListener {
            if (!running) {
                expMs = when (expMs) {
                    1000 -> 2000
                    2000 -> 4000
                    else -> 1000
                }
                expBtn.text = "Shutter: ${expMs / 1000}s"
                startCamera()
            }
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    private fun applyManual(builder: ImageCapture.Builder): String {
        try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            var chars: CameraCharacteristics? = null
            for (id in cm.cameraIdList) {
                val c = cm.getCameraCharacteristics(id)
                if (c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                    chars = c
                    break
                }
            }
            val c = chars ?: return "Night: back camera info not found"
            val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            val manual = caps != null &&
                caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
            val expRange = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            val isoRange = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            if (!manual || expRange == null || isoRange == null) {
                return "This phone does not allow manual exposure to apps"
            }
            val wantNs = expMs * 1_000_000L
            val expNs = Math.min(wantNs, expRange.upper).coerceAtLeast(expRange.lower)
            val iso = 3200.coerceIn(isoRange.lower, isoRange.upper)
            val ext = Camera2Interop.Extender(builder)
            ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            ext.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, expNs)
            ext.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, iso)
            ext.setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, expNs)
            ext.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            ext.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, 0f)
            return "Exposure ${expNs / 1_000_000L} ms, ISO $iso (phone max ${expRange.upper / 1_000_000L} ms)"
        } catch (t: Throwable) {
            return "Manual exposure setup failed"
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val builder = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setJpegQuality(100)
                .setFlashMode(ImageCapture.FLASH_MODE_OFF)
            val msg = applyManual(builder)
            val capture = builder.build()
            imageCapture = null
            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                imageCapture = capture
                info.text = msg
            } catch (e: Exception) {
                info.text = "Camera error: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun takeShots() {
        val capture = imageCapture ?: return
        val total = frames
        val stack = NightStack()
        var done = 0
        var expText = ""
        running = true
        cancel = false
        info.text = "Night 0/$total: keep the phone still"

        fun finishNight() {
            info.text = "Stacking..."
            io.execute {
                val bytes = try {
                    stack.finish()
                } catch (t: Throwable) {
                    null
                }
                var ok = false
                if (bytes != null) {
                    try {
                        val v = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, "NDC_${System.currentTimeMillis()}_N")
                            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/NightDayCamera")
                        }
                        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
                        if (uri != null) {
                            contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                            ok = true
                        }
                    } catch (t: Throwable) {
                        ok = false
                    }
                }
                runOnUiThread {
                    running = false
                    info.text =
                        if (ok) "Saved. Check gallery (NightDayCamera)" else "Night photo failed"
                }
            }
        }

        fun next() {
            if (done >= total || cancel) {
                if (stack.count > 0) {
                    finishNight()
                } else {
                    running = false
                    info.text = "Cancelled"
                }
                return
            }
            capture.takePicture(io, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    var data: ByteArray? = null
                    var rot = 0
                    try {
                        val buf = image.planes[0].buffer
                        val b = ByteArray(buf.remaining())
                        buf.get(b)
                        data = b
                        rot = image.imageInfo.rotationDegrees
                    } catch (t: Throwable) {
                        // frame skipped
                    } finally {
                        image.close()
                    }
                    val d = data
                    if (d != null) {
                        try {
                            stack.add(d, rot)
                        } catch (t: Throwable) {
                            // frame skipped
                        }
                        if (done == 0) {
                            val e = try {
                                ExifInterface(ByteArrayInputStream(d))
                                    .getAttribute(ExifInterface.TAG_EXPOSURE_TIME)
                            } catch (t: Throwable) {
                                null
                            }
                            expText = " (frame " + (e ?: "?") + " s)"
                        }
                    }
                    done++
                    runOnUiThread {
                        info.text = "Night $done/$total$expText"
                        next()
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    runOnUiThread {
                        running = false
                        info.text = "Capture failed: ${exception.message}"
                    }
                }
            })
        }
        next()
    }
}

class NightStack {
    private var sum: FloatArray? = null
    private var w = 0
    private var h = 0
    private var rotation = 0
    var count = 0
        private set

    fun add(jpeg: ByteArray, rot: Int) {
        val opts = BitmapFactory.Options()
        opts.inSampleSize = 2
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: return
        val bw = bmp.width
        val bh = bmp.height
        var s = sum
        if (s == null) {
            s = FloatArray(bw * bh * 3)
            sum = s
            w = bw
            h = bh
            rotation = rot
        }
        if (bw != w || bh != h) {
            bmp.recycle()
            return
        }
        val px = IntArray(bw * bh)
        bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
        bmp.recycle()
        for (i in px.indices) {
            val c = px[i]
            val j = i * 3
            s[j] += ((c shr 16) and 0xFF).toFloat()
            s[j + 1] += ((c shr 8) and 0xFF).toFloat()
            s[j + 2] += (c and 0xFF).toFloat()
        }
        count++
    }

    fun finish(): ByteArray? {
        val s = sum ?: return null
        if (count == 0) return null
        val n = w * h
        val inv = 1f / count
        val hist = IntArray(256)
        for (i in 0 until n) {
            val j = i * 3
            val l = (0.299f * s[j] + 0.587f * s[j + 1] + 0.114f * s[j + 2]) * inv
            hist[l.toInt().coerceIn(0, 255)]++
        }
        var acc = 0
        var black = 0
        val lo = (n * 0.02f).toInt()
        for (v in 0..255) {
            acc += hist[v]
            if (acc >= lo) {
                black = v
                break
            }
        }
        acc = 0
        var white = 255
        val hi = (n * 0.997f).toInt()
        for (v in 0..255) {
            acc += hist[v]
            if (acc >= hi) {
                white = v
                break
            }
        }
        if (white - black < 24) white = min(255, black + 24)
        val scale = 255f / (white - black).toFloat()
        val lut = IntArray(256) { (255f * (it / 255f).pow(0.8f)).toInt().coerceIn(0, 255) }
        val out = IntArray(n)
        for (i in 0 until n) {
            val j = i * 3
            val r = lut[((s[j] * inv - black) * scale).toInt().coerceIn(0, 255)]
            val g = lut[((s[j + 1] * inv - black) * scale).toInt().coerceIn(0, 255)]
            val b = lut[((s[j + 2] * inv - black) * scale).toInt().coerceIn(0, 255)]
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        sum = null
        var bmp = Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
        if (rotation != 0) {
            val m = Matrix()
            m.postRotate(rotation.toFloat())
            bmp = Bitmap.createBitmap(bmp, 0, 0, w, h, m, true)
        }
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 100, bos)
        return bos.toByteArray()
    }
}
