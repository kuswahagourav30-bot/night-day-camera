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
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ExifInterface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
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
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.max

class NightActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var previewView: PreviewView
    private lateinit var gridView: GridOverlayView
    private lateinit var info: TextView
    private lateinit var levelChip: TextView
    private val chips = HashMap<String, TextView>()
    private var imageCapture: ImageCapture? = null
    private var chars: CameraCharacteristics? = null

    private val isoVals = intArrayOf(0, 100, 200, 400, 800, 1600, 3200)
    private val shNames = arrayOf(
        "Auto", "1/1000", "1/500", "1/250", "1/125", "1/60", "1/30", "1/15", "1/8", "1/4", "0.4s"
    )
    private val shNs = longArrayOf(
        0L, 1_000_000L, 2_000_000L, 4_000_000L, 8_000_000L, 16_666_667L,
        33_333_333L, 66_666_667L, 125_000_000L, 250_000_000L, 400_000_000L
    )
    private val evVals = intArrayOf(-3, -2, -1, 0, 1, 2, 3)
    private val wbNames = arrayOf("Auto", "Daylight", "Cloudy", "Tungsten", "Fluor")
    private val wbModes = intArrayOf(
        CaptureRequest.CONTROL_AWB_MODE_AUTO,
        CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT,
        CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,
        CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT,
        CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT
    )
    private val focusNames = arrayOf("Auto", "Inf", "3m", "1m", "0.3m")
    private val focusDiopter = floatArrayOf(-1f, 0f, 0.33f, 1f, 3.3f)
    private val timerVals = intArrayOf(0, 3, 5, 10)
    private val modeNames = arrayOf("Photo", "Night stack", "Time-lapse")
    private val framesVals = intArrayOf(20, 40, 60)
    private val intervalVals = intArrayOf(2, 5, 10)

    private var isoIdx = 0
    private var shIdx = 0
    private var evIdx = 3
    private var wbIdx = 0
    private var focusIdx = 0
    private var timerIdx = 0
    private var modeIdx = 0
    private var framesIdx = 1
    private var intervalIdx = 1
    private var gridOn = false
    private var running = false
    private var cancel = false
    private var levelTick = 0
    private val io = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private val permission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) startCamera() else finish()
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun chip(label: String): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 13f
        setPadding(dp(14), dp(9), dp(14), dp(9))
        background = GradientDrawable().apply {
            cornerRadius = 60f
            setColor(Color.argb(150, 0, 0, 0))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        val full = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        previewView = PreviewView(this)
        root.addView(previewView, FrameLayout.LayoutParams(full, full))
        gridView = GridOverlayView(this)
        gridView.visibility = View.GONE
        root.addView(gridView, FrameLayout.LayoutParams(full, full))

        info = chip("Starting...")
        root.addView(
            info,
            FrameLayout.LayoutParams(wrap, wrap).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = dp(50)
            }
        )
        levelChip = chip("Level: --")
        root.addView(
            levelChip,
            FrameLayout.LayoutParams(wrap, wrap).apply {
                gravity = Gravity.TOP or Gravity.START
                topMargin = dp(110)
                marginStart = dp(12)
            }
        )

        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        for (key in listOf("mode", "iso", "sh", "ev", "wb", "focus", "timer", "grid", "frames", "interval")) {
            val c = chip("")
            chips[key] = c
            c.setOnClickListener { onChip(key) }
            column.addView(
                c,
                LinearLayout.LayoutParams(wrap, wrap).apply {
                    topMargin = dp(6)
                    gravity = Gravity.END
                }
            )
        }
        val scroll = ScrollView(this)
        scroll.addView(column)
        root.addView(
            scroll,
            FrameLayout.LayoutParams(wrap, full).apply {
                gravity = Gravity.END
                topMargin = dp(100)
                bottomMargin = dp(150)
                marginEnd = dp(12)
            }
        )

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
        shutter.setOnClickListener { onShutter() }
        refreshChips()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permission.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        val sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        sm.registerListener(
            this, sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER), SensorManager.SENSOR_DELAY_UI
        )
    }

    override fun onPause() {
        super.onPause()
        (getSystemService(Context.SENSOR_SERVICE) as SensorManager).unregisterListener(this)
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    override fun onSensorChanged(e: SensorEvent) {
        levelTick++
        if (levelTick % 5 != 0) return
        val a = Math.toDegrees(atan2(e.values[0].toDouble(), e.values[1].toDouble()))
        levelChip.text = "Level: " + String.format("%.1f", a) + "°"
        levelChip.setTextColor(if (abs(a) < 1.0) Color.YELLOW else Color.WHITE)
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    // ---------- Chips ----------

    private fun onChip(key: String) {
        if (running) return
        when (key) {
            "mode" -> modeIdx = (modeIdx + 1) % modeNames.size
            "iso" -> isoIdx = (isoIdx + 1) % isoVals.size
            "sh" -> shIdx = (shIdx + 1) % shNames.size
            "ev" -> evIdx = (evIdx + 1) % evVals.size
            "wb" -> wbIdx = (wbIdx + 1) % wbNames.size
            "focus" -> focusIdx = (focusIdx + 1) % focusNames.size
            "timer" -> timerIdx = (timerIdx + 1) % timerVals.size
            "grid" -> gridOn = !gridOn
            "frames" -> framesIdx = (framesIdx + 1) % framesVals.size
            "interval" -> intervalIdx = (intervalIdx + 1) % intervalVals.size
        }
        refreshChips()
        if (key != "timer" && key != "grid" && key != "frames" && key != "interval") startCamera()
    }

    private fun refreshChips() {
        chips["mode"]?.text = "Mode: " + modeNames[modeIdx]
        chips["iso"]?.text = "ISO: " + (if (isoVals[isoIdx] == 0) "Auto" else isoVals[isoIdx].toString())
        chips["sh"]?.text = "Shutter: " + shNames[shIdx]
        val ev = evVals[evIdx]
        chips["ev"]?.text = "EV: " + (if (ev > 0) "+$ev" else "$ev")
        chips["wb"]?.text = "WB: " + wbNames[wbIdx]
        chips["focus"]?.text = "Focus: " + focusNames[focusIdx]
        chips["timer"]?.text = "Timer: " + (if (timerVals[timerIdx] == 0) "Off" else "${timerVals[timerIdx]}s")
        chips["grid"]?.text = "Grid: " + (if (gridOn) "On" else "Off")
        chips["frames"]?.text =
            (if (modeIdx == 2) "Shots: " else "Frames: ") + framesVals[framesIdx]
        chips["interval"]?.text = "Every: ${intervalVals[intervalIdx]}s"
        chips["frames"]?.visibility = if (modeIdx == 0) View.GONE else View.VISIBLE
        chips["interval"]?.visibility = if (modeIdx == 2) View.VISIBLE else View.GONE
        gridView.visibility = if (gridOn) View.VISIBLE else View.GONE
    }

    // ---------- Camera ----------

    private fun loadChars() {
        try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            for (id in cm.cameraIdList) {
                val c = cm.getCameraCharacteristics(id)
                if (c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                    chars = c
                    return
                }
            }
        } catch (t: Throwable) {
            chars = null
        }
    }

    private fun applyOpts(ext: Camera2Interop.Extender<*>): String {
        val c = chars ?: return "Auto"
        val night = modeIdx == 1
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
        val expRange = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val isoRange = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val manualOk = caps != null &&
            caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
        val wantManual = isoIdx != 0 || shIdx != 0 || night
        var text = "Auto exposure"
        if (manualOk && wantManual && expRange != null && isoRange != null) {
            val isoWant = if (isoVals[isoIdx] != 0) isoVals[isoIdx] else if (night) 3200 else 800
            val nsWant = if (shNs[shIdx] != 0L) shNs[shIdx] else if (night) 400_000_000L else 33_333_333L
            val iso = isoWant.coerceIn(isoRange.lower, isoRange.upper)
            val ns = Math.min(nsWant, expRange.upper).coerceAtLeast(expRange.lower)
            ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            ext.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, ns)
            ext.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, iso)
            ext.setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, Math.max(ns, 33_333_333L))
            text = "ISO $iso, ${ns / 1_000_000L} ms (phone max ${expRange.upper / 1_000_000L} ms)"
        } else {
            val step = try {
                c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f
            } catch (t: Throwable) {
                0f
            }
            if (step > 0f) {
                ext.setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                    Math.round(evVals[evIdx] / step)
                )
            }
        }
        if (wbIdx != 0) {
            ext.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, wbModes[wbIdx])
        }
        if (focusIdx != 0 || night) {
            ext.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            ext.setCaptureRequestOption(
                CaptureRequest.LENS_FOCUS_DISTANCE,
                if (focusIdx != 0) focusDiopter[focusIdx] else 0f
            )
        }
        return text
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            loadChars()
            val pb = Preview.Builder()
            val quality = modeIdx == 0 && isoIdx == 0 && shIdx == 0
            val cb = ImageCapture.Builder()
                .setCaptureMode(
                    if (quality) ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
                    else ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
                )
                .setJpegQuality(100)
                .setFlashMode(ImageCapture.FLASH_MODE_OFF)
            var summary = "Auto exposure"
            try {
                summary = applyOpts(Camera2Interop.Extender(pb))
                applyOpts(Camera2Interop.Extender(cb))
            } catch (t: Throwable) {
                summary = "Manual setup failed"
            }
            val preview = pb.build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val capture = cb.build()
            imageCapture = null
            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                imageCapture = capture
                info.text = summary
            } catch (e: Exception) {
                info.text = "Camera error: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun grab(onOk: (ByteArray, Int) -> Unit, onFail: (String) -> Unit) {
        val capture = imageCapture
        if (capture == null) {
            onFail("Camera not ready")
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
                    // handled below
                } finally {
                    image.close()
                }
                val d = data
                if (d != null) onOk(d, rot) else runOnUiThread { onFail("Empty frame") }
            }

            override fun onError(exception: ImageCaptureException) {
                runOnUiThread { onFail(exception.message ?: "error") }
            }
        })
    }

    private fun save(bytes: ByteArray, rot: Int, tag: String): Boolean {
        return try {
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "NDC_${System.currentTimeMillis()}_$tag")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/NightDayCamera")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
                ?: return false
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            try {
                contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                    val e = ExifInterface(pfd.fileDescriptor)
                    val o = when (rot) {
                        90 -> ExifInterface.ORIENTATION_ROTATE_90
                        180 -> ExifInterface.ORIENTATION_ROTATE_180
                        270 -> ExifInterface.ORIENTATION_ROTATE_270
                        else -> ExifInterface.ORIENTATION_NORMAL
                    }
                    e.setAttribute(ExifInterface.TAG_ORIENTATION, o.toString())
                    e.saveAttributes()
                }
            } catch (t: Throwable) {
                // orientation fix is best effort
            }
            true
        } catch (t: Throwable) {
            false
        }
    }

    // ---------- Shooting ----------

    private fun onShutter() {
        if (running) {
            cancel = true
            info.text = "Stopping..."
            return
        }
        running = true
        cancel = false
        val t = timerVals[timerIdx]
        if (t > 0) countdown(t) else start()
    }

    private fun countdown(left: Int) {
        if (cancel) {
            running = false
            info.text = "Cancelled"
            return
        }
        if (left <= 0) {
            start()
            return
        }
        info.text = "Starting in $left..."
        handler.postDelayed({ countdown(left - 1) }, 1000)
    }

    private fun start() {
        when (modeIdx) {
            0 -> shootPhoto()
            1 -> shootNight()
            else -> shootLapse()
        }
    }

    private fun shootPhoto() {
        info.text = "Capturing..."
        grab({ d, rot ->
            val ok = save(d, rot, "X")
            runOnUiThread {
                running = false
                info.text = if (ok) "Saved" else "Save failed"
            }
        }, { msg ->
            running = false
            info.text = "Capture failed: $msg"
        })
    }

    private fun shootNight() {
        val total = framesVals[framesIdx]
        val stack = NightStack()
        var done = 0
        info.text = "Night 0/$total: keep the phone still"

        fun finishNight() {
            info.text = "Stacking..."
            io.execute {
                val bytes = try {
                    stack.finish()
                } catch (t: Throwable) {
                    null
                }
                val ok = bytes != null && save(bytes, 0, "N")
                runOnUiThread {
                    running = false
                    info.text = if (ok) "Saved. Check gallery" else "Night photo failed"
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
            grab({ d, rot ->
                try {
                    stack.add(d, rot)
                } catch (t: Throwable) {
                    // frame skipped
                }
                done++
                runOnUiThread {
                    info.text = "Night $done/$total"
                    next()
                }
            }, { msg ->
                running = false
                info.text = "Capture failed: $msg"
            })
        }
        next()
    }

    private fun shootLapse() {
        val total = framesVals[framesIdx]
        val every = intervalVals[intervalIdx] * 1000L
        var done = 0

        fun next() {
            if (done >= total || cancel) {
                running = false
                info.text = "Time-lapse done: $done photos"
                return
            }
            val t0 = System.currentTimeMillis()
            grab({ d, rot ->
                save(d, rot, "T$done")
                done++
                val wait = (every - (System.currentTimeMillis() - t0)).coerceAtLeast(0L)
                runOnUiThread {
                    info.text = "Time-lapse $done/$total"
                    handler.postDelayed({ next() }, wait)
                }
            }, { msg ->
                running = false
                info.text = "Capture failed: $msg"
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
        val hist = Array(3) { IntArray(256) }
        for (i in 0 until n) {
            val j = i * 3
            for (c in 0..2) hist[c][(s[j + c] * inv).toInt().coerceIn(0, 255)]++
        }
        val black = IntArray(3)
        val lo = (n * 0.01f).toInt()
        for (c in 0..2) {
            var acc = 0
            for (v in 0..255) {
                acc += hist[c][v]
                if (acc >= lo) {
                    black[c] = v
                    break
                }
            }
        }
        val lh = IntArray(256)
        for (i in 0 until n) {
            val j = i * 3
            val r = (s[j] * inv - black[0]).coerceAtLeast(0f)
            val g = (s[j + 1] * inv - black[1]).coerceAtLeast(0f)
            val b = (s[j + 2] * inv - black[2]).coerceAtLeast(0f)
            lh[(0.299f * r + 0.587f * g + 0.114f * b).toInt().coerceIn(0, 255)]++
        }
        var acc = 0
        var med = 1
        for (v in 0..255) {
            acc += lh[v]
            if (acc >= n / 2) {
                med = max(1, v)
                break
            }
        }
        val gain = (70f / med).coerceIn(1f, 16f)
        val lut = IntArray(2048) { (255f * (1f - exp(-1.6f * it / 256f))).toInt().coerceIn(0, 255) }
        val out = IntArray(n)
        for (i in 0 until n) {
            val j = i * 3
            val r = lut[(((s[j] * inv - black[0]).coerceAtLeast(0f) * gain / 255f) * 256f).toInt().coerceIn(0, 2047)]
            val g = lut[(((s[j + 1] * inv - black[1]).coerceAtLeast(0f) * gain / 255f) * 256f).toInt().coerceIn(0, 2047)]
            val b = lut[(((s[j + 2] * inv - black[2]).coerceAtLeast(0f) * gain / 255f) * 256f).toInt().coerceIn(0, 2047)]
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        sum = null
        var bmp = Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
        if (rotation != 0) {
            val m = Matrix()
            m.postRotate(rotation.toFloat())
            bmp = Bitmap.createBitmap(bmp, 0, 0, w, h, m, true)
            val cropTop = (bmp.height * 0.126f).toInt()
            bmp = Bitmap.createBitmap(bmp, 0, cropTop, bmp.width, bmp.height - cropTop)
        }
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 100, bos)
        return bos.toByteArray()
    }
}
