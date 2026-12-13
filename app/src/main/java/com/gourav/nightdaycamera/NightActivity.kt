package com.gourav.nightdaycamera

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.YuvImage
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ExifInterface
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow

class RingView(context: Context) : View(context) {
    private var progress = 0f
    private var active = false
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 8f
        color = Color.argb(90, 255, 255, 255)
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 10f
        color = Color.parseColor("#FFD60A")
        strokeCap = Paint.Cap.ROUND
    }
    private val rect = RectF()

    fun setP(p: Float, on: Boolean) {
        progress = p
        active = on
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        rect.set(8f, 8f, width - 8f, height - 8f)
        c.drawOval(rect, track)
        if (active) c.drawArc(rect, -90f, 360f * progress, false, arc)
    }
}

class NightActivity : AppCompatActivity(), SensorEventListener {

    private lateinit var previewView: PreviewView
    private lateinit var gridView: GridOverlayView
    private lateinit var ring: RingView
    private lateinit var info: TextView
    private lateinit var levelChip: TextView
    private lateinit var thumb: ImageView
    private lateinit var panel: LinearLayout
    private lateinit var panelScroll: ScrollView
    private val chips = LinkedHashMap<String, TextView>()
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var manualOk = false
    private var expMin = 100_000L
    private var expMax = 400_000_000L
    private var isoMin = 100
    private var isoMax = 3200
    private var evStep = 0f
    private var lastUri: Uri? = null
    private var lastMime = "image/jpeg"

    private val wbNames = arrayOf("Auto", "Daylight", "Cloudy", "Tungsten", "Fluor")
    private val wbModes = intArrayOf(
        CaptureRequest.CONTROL_AWB_MODE_AUTO,
        CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT,
        CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,
        CaptureRequest.CONTROL_AWB_MODE_INCANDESCENT,
        CaptureRequest.CONTROL_AWB_MODE_FLUORESCENT
    )
    private val modeNames = arrayOf("Photo", "Night stack", "Time-lapse")
    private val timerVals = intArrayOf(0, 3, 5, 10)
    private val speeds = intArrayOf(15, 30, 60, 120, 240, 480, 960)
    private val lapseMins = intArrayOf(1, 2, 5, 10, 30)
    private val filterNames = listOf("None") + GradeEngine.presetNames.filter { it != "Mine" }

    private var isoP = 0
    private var shP = 0
    private var evP = 50
    private var wbP = 0
    private var focP = 0
    private var afOn = true
    private var selected = ""
    private var modeIdx = 0
    private var timerIdx = 0
    private var framesN = 40
    private var speedIdx = 1
    private var lapseMinIdx = 1
    private var filterIdx = 0
    private var filterStrength = 100
    private var gridOn = false
    private var running = false
    private var cancel = false
    private var lapseLock = false
    private var levelTick = 0

    @Volatile private var wantFrame = false
    @Volatile private var lapseCount = 0
    @Volatile private var lapseRot = 0
    @Volatile private var lapseDir: File? = null

    private val io = Executors.newSingleThreadExecutor()
    private val analysisExec = Executors.newSingleThreadExecutor()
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

    // ---------- Values ----------

    private fun isoValue(): Int =
        if (isoP == 0) 0
        else (isoMin * (isoMax.toDouble() / isoMin).pow(isoP / 100.0)).toInt().coerceIn(isoMin, isoMax)

    private fun shValue(): Long =
        if (shP == 0) 0L
        else (500_000.0 * (expMax.toDouble() / 500_000.0).pow(shP / 100.0)).toLong()
            .coerceIn(expMin, expMax)

    private fun evValue(): Float = (evP - 50) / 50f * 3f
    private fun wbIdx(): Int = (wbP * 4 + 50) / 100
    private fun diopter(): Float = focP / 100f * 8f

    private fun shText(ns: Long): String =
        if (ns >= 100_000_000L) String.format("%.1fs", ns / 1e9) else "1/" + (1e9 / ns).toInt()

    private fun focusText(): String =
        if (afOn) "Auto" else if (focP == 0) "Inf" else String.format("%.2fm", 1f / diopter())

    private fun filterState(): GradeState? =
        if (filterIdx == 0) null
        else GradeEngine.preset(filterNames[filterIdx]).scaled(filterStrength / 100f)

    // ---------- UI ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val full = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        previewView = PreviewView(this)
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        root.addView(previewView, FrameLayout.LayoutParams(full, full))
        gridView = GridOverlayView(this)
        gridView.visibility = View.GONE
        root.addView(gridView, FrameLayout.LayoutParams(full, full))

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        for (key in listOf("day", "mode", "iso", "sh", "ev", "wb", "focus", "timer", "grid", "filter")) {
            val c = chip("")
            chips[key] = c
            c.setOnClickListener { onChip(key) }
            bar.addView(
                c,
                LinearLayout.LayoutParams(wrap, wrap).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
            )
        }
        val hs = HorizontalScrollView(this)
        hs.isHorizontalScrollBarEnabled = false
        hs.addView(bar)
        root.addView(hs, FrameLayout.LayoutParams(full, wrap).apply { topMargin = dp(36) })

        info = chip("Starting...")
        root.addView(
            info,
            FrameLayout.LayoutParams(wrap, wrap).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = dp(104)
            }
        )
        levelChip = chip("Level: --")
        root.addView(
            levelChip,
            FrameLayout.LayoutParams(wrap, wrap).apply {
                gravity = Gravity.TOP or Gravity.START
                topMargin = dp(152)
                marginStart = dp(12)
            }
        )

        panel = LinearLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        panel.setPadding(dp(10), dp(8), dp(10), dp(10))
        panel.background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(Color.argb(175, 0, 0, 0))
        }
        panelScroll = ScrollView(this)
        panelScroll.visibility = View.GONE
        panelScroll.addView(panel)
        root.addView(
            panelScroll,
            FrameLayout.LayoutParams(dp(190), wrap).apply {
                gravity = Gravity.END or Gravity.TOP
                topMargin = dp(150)
                marginEnd = dp(8)
            }
        )

        thumb = ImageView(this)
        thumb.scaleType = ImageView.ScaleType.CENTER_CROP
        thumb.background = GradientDrawable().apply {
            cornerRadius = 16f
            setColor(Color.DKGRAY)
        }
        thumb.clipToOutline = true
        root.addView(
            thumb,
            FrameLayout.LayoutParams(dp(56), dp(56)).apply {
                gravity = Gravity.BOTTOM or Gravity.START
                bottomMargin = dp(50)
                marginStart = dp(30)
            }
        )
        thumb.setOnClickListener {
            val u = lastUri
            if (u != null) {
                try {
                    startActivity(
                        Intent(Intent.ACTION_VIEW).setDataAndType(u, lastMime)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    )
                } catch (t: Throwable) {
                    // no viewer
                }
            }
        }

        val box = FrameLayout(this)
        ring = RingView(this)
        box.addView(ring, FrameLayout.LayoutParams(dp(96), dp(96)))
        val shutter = View(this)
        shutter.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        box.addView(shutter, FrameLayout.LayoutParams(dp(68), dp(68)).apply { gravity = Gravity.CENTER })
        root.addView(
            box,
            FrameLayout.LayoutParams(dp(96), dp(96)).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(40)
            }
        )
        setContentView(root)

        box.setOnClickListener { onShutter() }
        previewView.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_UP && afOn) {
                val p = previewView.meteringPointFactory.createPoint(e.x, e.y)
                camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(p).build())
            }
            if (e.action == MotionEvent.ACTION_UP) v.performClick()
            true
        }
        refreshChips()
        AutoFocus.attach(this, previewView, { camera }, { }, { afOn && !running })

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
        analysisExec.shutdown()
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

    // ---------- Chips and right-side panel ----------

    private fun onChip(key: String) {
        if (key == "day") {
            finish()
            return
        }
        if (running) return
        selected = if (selected == key) "" else key
        buildPanel()
        refreshChips()
    }

    private fun refreshChips() {
        val iso = isoValue()
        val sh = shValue()
        chips["day"]?.text = "DAY"
        chips["mode"]?.text = "Mode: " + modeNames[modeIdx]
        chips["iso"]?.text = "ISO: " + (if (iso == 0) "Auto" else iso.toString())
        chips["sh"]?.text = "Shutter: " + (if (sh == 0L) "Auto" else shText(sh))
        chips["ev"]?.text = String.format("EV: %+.1f", evValue())
        chips["wb"]?.text = "WB: " + wbNames[wbIdx()]
        chips["focus"]?.text = "Focus: " + focusText()
        chips["timer"]?.text = "Timer: " + (if (timerVals[timerIdx] == 0) "Off" else "${timerVals[timerIdx]}s")
        chips["grid"]?.text = "Grid: " + (if (gridOn) "On" else "Off")
        chips["filter"]?.text = "Filter: " + filterNames[filterIdx]
        for ((k, c) in chips) c.setTextColor(if (k == selected) Color.YELLOW else Color.WHITE)
        gridView.visibility = if (gridOn) View.VISIBLE else View.GONE
        applyPreviewFilter()
    }

    private fun addText(t: String, hot: Boolean = false): TextView {
        val tv = TextView(this)
        tv.text = t
        tv.setTextColor(if (hot) Color.YELLOW else Color.WHITE)
        tv.textSize = 13f
        tv.setPadding(0, dp(6), 0, dp(2))
        panel.addView(tv)
        return tv
    }

    private fun addSlider(label: String, get: () -> Int, set: (Int) -> Unit, text: () -> String) {
        val tv = addText(label + ": " + text())
        val sb = SeekBar(this)
        sb.max = 100
        sb.progress = get()
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                set(p)
                tv.text = label + ": " + text()
                refreshChips()
                applyLive()
            }

            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        panel.addView(sb)
    }

    private fun addStepper(label: String, text: () -> String, rebuild: Boolean, onStep: (Int) -> Unit) {
        addText(label)
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        val minus = chip("-")
        val plus = chip("+")
        val value = TextView(this)
        value.text = text()
        value.setTextColor(Color.YELLOW)
        value.textSize = 13f
        value.gravity = Gravity.CENTER
        val step = { d: Int ->
            onStep(d)
            refreshChips()
            applyLive()
            if (rebuild) buildPanel() else value.text = text()
        }
        minus.setOnClickListener { step(-1) }
        plus.setOnClickListener { step(1) }
        row.addView(minus)
        row.addView(value, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(plus)
        panel.addView(row)
    }

    private fun addToggle(label: String, get: () -> Boolean, set: (Boolean) -> Unit) {
        val c = chip(label + ": " + (if (get()) "On" else "Off"))
        c.setOnClickListener {
            set(!get())
            c.text = label + ": " + (if (get()) "On" else "Off")
            refreshChips()
            applyLive()
        }
        panel.addView(
            c,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        )
    }

    private fun isoSlider() = addSlider(
        "ISO", { isoP }, { isoP = it },
        { if (isoValue() == 0) "Auto" else isoValue().toString() }
    )

    private fun shSlider(label: String) = addSlider(
        label, { shP }, { shP = it },
        { if (shValue() == 0L) "Auto" else shText(shValue()) }
    )

    private fun focusControls() {
        addToggle("Autofocus", { afOn }, { afOn = it })
        addSlider(
            "Manual focus", { focP }, {
                focP = it
                afOn = false
            }, { if (focP == 0) "Inf" else String.format("%.2fm", 1f / diopter()) }
        )
    }

    private fun buildPanel() {
        panel.removeAllViews()
        panelScroll.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        when (selected) {
            "mode" -> {
                addStepper("Mode", { modeNames[modeIdx] }, true) { d ->
                    modeIdx = (modeIdx + d + 3) % 3
                    afOn = modeIdx != 1
                    if (modeIdx == 1) focP = 0
                }
                when (modeIdx) {
                    0 -> addStepper(
                        "Timer", { if (timerVals[timerIdx] == 0) "Off" else "${timerVals[timerIdx]} s" }, false
                    ) { d -> timerIdx = (timerIdx + d + timerVals.size) % timerVals.size }
                    1 -> {
                        addStepper("Frames", { framesN.toString() }, true) { d ->
                            framesN = (framesN + d * 10).coerceIn(10, 100)
                        }
                        shSlider("Shutter per frame")
                        isoSlider()
                        focusControls()
                        val per = if (shValue() != 0L) shValue() else expMax
                        addText(String.format("Total about %.0f s", framesN * per / 1e9), true)
                    }
                    else -> {
                        addStepper("Speed", { speeds[speedIdx].toString() + "x" }, true) { d ->
                            speedIdx = (speedIdx + d + speeds.size) % speeds.size
                        }
                        addStepper("Record up to", { lapseMins[lapseMinIdx].toString() + " min" }, true) { d ->
                            lapseMinIdx = (lapseMinIdx + d + lapseMins.size) % lapseMins.size
                        }
                        val sec = lapseMins[lapseMinIdx] * 60f
                        addText(String.format("Video about %.0f s at 30 fps", sec / speeds[speedIdx]), true)
                        addText("Exposure and white balance stay locked while recording")
                        focusControls()
                    }
                }
            }
            "iso" -> isoSlider()
            "sh" -> shSlider("Shutter")
            "ev" -> addSlider("EV", { evP }, { evP = it }, { String.format("%+.1f", evValue()) })
            "wb" -> addSlider("White balance", { wbP }, { wbP = it }, { wbNames[wbIdx()] })
            "focus" -> focusControls()
            "timer" -> addStepper(
                "Timer", { if (timerVals[timerIdx] == 0) "Off" else "${timerVals[timerIdx]} s" }, false
            ) { d -> timerIdx = (timerIdx + d + timerVals.size) % timerVals.size }
            "grid" -> addToggle("Grid", { gridOn }, { gridOn = it })
            "filter" -> {
                addStepper("Filter", { filterNames[filterIdx] }, false) { d ->
                    filterIdx = (filterIdx + d + filterNames.size) % filterNames.size
                }
                addSlider("Strength", { filterStrength }, { filterStrength = it }, { "$filterStrength%" })
            }
        }
    }

    private fun findTexture(g: ViewGroup): TextureView? {
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c is TextureView) return c
            if (c is ViewGroup) {
                val f = findTexture(c)
                if (f != null) return f
            }
        }
        return null
    }

    private fun applyPreviewFilter() {
        val tv = findTexture(previewView) ?: return
        val g = filterState()
        if (g == null) {
            tv.setLayerType(View.LAYER_TYPE_NONE, null)
        } else {
            val p = Paint()
            p.colorFilter = GradeEngine.filter(g)
            tv.setLayerType(View.LAYER_TYPE_HARDWARE, p)
        }
    }

    // ---------- Camera ----------

    private fun loadChars() {
        try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            for (id in cm.cameraIdList) {
                val c = cm.getCameraCharacteristics(id)
                if (c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                    val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                    manualOk = caps != null &&
                        caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
                    c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let {
                        expMin = it.lower
                        expMax = it.upper
                    }
                    c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let {
                        isoMin = it.lower
                        isoMax = Math.min(it.upper, 6400)
                    }
                    evStep = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f
                    return
                }
            }
        } catch (t: Throwable) {
            // keep defaults
        }
    }

    private fun applyLive() {
        val cam = camera ?: return
        val night = modeIdx == 1
        val iso = isoValue()
        val ns = shValue()
        val manual = manualOk && (iso != 0 || ns != 0L || night)
        val b = CaptureRequestOptions.Builder()
        var text: String
        if (manual) {
            val isoUse = (if (iso != 0) iso else if (night) 3200 else 800).coerceIn(isoMin, isoMax)
            val nsUse = (if (ns != 0L) ns else if (night) expMax else 33_333_333L).coerceIn(expMin, expMax)
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, nsUse)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, isoUse)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, Math.max(nsUse, 33_333_333L))
            text = "ISO $isoUse, " + shText(nsUse) + " (phone max " + shText(expMax) + ")"
        } else {
            if (evStep > 0f) {
                b.setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                    Math.round(evValue() / evStep)
                )
            }
            if (lapseLock) {
                b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, true)
            }
            text = "Auto exposure, " + String.format("EV %+.1f", evValue())
        }
        if (wbIdx() != 0) {
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, wbModes[wbIdx()])
        }
        if (lapseLock) {
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, true)
        }
        if (afOn) {
            b.setCaptureRequestOption(
                CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            )
        } else {
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            b.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, diopter())
        }
        try {
            Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(b.build())
        } catch (t: Throwable) {
            text = "Manual controls failed"
        }
        if (!running) info.text = text
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            loadChars()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setJpegQuality(100)
                .setFlashMode(ImageCapture.FLASH_MODE_OFF)
                .build()
            val analysis = ImageAnalysis.Builder()
                .setTargetResolution(Size(1080, 1440))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(analysisExec) { image -> onFrame(image) }
            imageCapture = null
            try {
                provider.unbindAll()
                camera = provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture, analysis
                )
                imageCapture = capture
                applyLive()
                previewView.post { applyPreviewFilter() }
            } catch (e: Exception) {
                info.text = "Camera error: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun onFrame(image: ImageProxy) {
        try {
            val dir = lapseDir
            if (wantFrame && dir != null) {
                wantFrame = false
                val bytes = yuvToJpeg(image, 90)
                val n = lapseCount
                File(dir, "f$n.jpg").writeBytes(bytes)
                lapseRot = image.imageInfo.rotationDegrees
                lapseCount = n + 1
            }
        } catch (t: Throwable) {
            // skip frame
        } finally {
            image.close()
        }
    }

    private fun yuvToJpeg(image: ImageProxy, quality: Int): ByteArray {
        val w = image.width
        val h = image.height
        val yP = image.planes[0]
        val uP = image.planes[1]
        val vP = image.planes[2]
        val nv21 = ByteArray(w * h * 3 / 2)
        val yb = yP.buffer
        var pos = 0
        for (row in 0 until h) {
            yb.position(row * yP.rowStride)
            yb.get(nv21, pos, w)
            pos += w
        }
        val ub = uP.buffer
        val vb = vP.buffer
        var o = w * h
        for (row in 0 until h / 2) {
            for (col in 0 until w / 2) {
                nv21[o++] = vb.get(row * vP.rowStride + col * vP.pixelStride)
                nv21[o++] = ub.get(row * uP.rowStride + col * uP.pixelStride)
            }
        }
        val yuv = YuvImage(nv21, ImageFormat.NV21, w, h, null)
        val bos = ByteArrayOutputStream()
        yuv.compressToJpeg(Rect(0, 0, w, h), quality, bos)
        return bos.toByteArray()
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

    private fun gradeBytes(jpeg: ByteArray, rot: Int): Pair<ByteArray, Int> {
        val g = filterState() ?: return Pair(jpeg, rot)
        return try {
            val bo = BitmapFactory.Options()
            bo.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bo)
            var s = 1
            while ((bo.outWidth / s) * (bo.outHeight / s) > 12_600_000) s *= 2
            val o = BitmapFactory.Options()
            o.inSampleSize = s
            val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
                ?: return Pair(jpeg, rot)
            val sideways = rot % 180 != 0
            val w = if (sideways) bmp.height else bmp.width
            val h = if (sideways) bmp.width else bmp.height
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val m = Matrix()
            m.postRotate(rot.toFloat())
            when (rot) {
                90 -> m.postTranslate(bmp.height.toFloat(), 0f)
                180 -> m.postTranslate(bmp.width.toFloat(), bmp.height.toFloat())
                270 -> m.postTranslate(0f, bmp.width.toFloat())
            }
            val p = Paint(Paint.FILTER_BITMAP_FLAG)
            p.colorFilter = GradeEngine.filter(g)
            val c = Canvas(out)
            c.drawBitmap(bmp, m, p)
            bmp.recycle()
            GradeEngine.drawVignette(c, w.toFloat(), h.toFloat(), g.vignette)
            val bos = ByteArrayOutputStream()
            out.compress(Bitmap.CompressFormat.JPEG, 95, bos)
            out.recycle()
            Pair(bos.toByteArray(), 0)
        } catch (t: Throwable) {
            Pair(jpeg, rot)
        }
    }

    private fun save(bytes: ByteArray, rot: Int, tag: String): Uri? {
        return try {
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "NDC_${System.currentTimeMillis()}_$tag")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/NightDayCamera")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v)
                ?: return null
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
            uri
        } catch (t: Throwable) {
            null
        }
    }

    private fun showThumb(uri: Uri?, mime: String) {
        if (uri == null) return
        lastUri = uri
        lastMime = mime
        try {
            thumb.setImageBitmap(contentResolver.loadThumbnail(uri, Size(200, 200), null))
        } catch (t: Throwable) {
            // preview is optional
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
        selected = ""
        buildPanel()
        refreshChips()
        val t = timerVals[timerIdx]
        if (t > 0) countdown(t, t) else start()
    }

    private fun countdown(total: Int, left: Int) {
        if (cancel) {
            running = false
            ring.setP(0f, false)
            info.text = "Cancelled"
            return
        }
        if (left <= 0) {
            ring.setP(0f, false)
            start()
            return
        }
        info.text = "Starting in $left..."
        ring.setP((total - left + 1f) / total, true)
        handler.postDelayed({ countdown(total, left - 1) }, 1000)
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
            val g = gradeBytes(d, rot)
            val uri = save(g.first, g.second, "X")
            runOnUiThread {
                running = false
                showThumb(uri, "image/jpeg")
                info.text = if (uri != null) "Saved" else "Save failed"
            }
        }, { msg ->
            running = false
            info.text = "Capture failed: $msg"
        })
    }

    private fun shootNight() {
        val total = framesN
        val stack = NightStack()
        var done = 0
        info.text = "Night 0/$total: keep the phone still"

        fun finishNight() {
            info.text = "Stacking..."
            ring.setP(0f, false)
            io.execute {
                val bytes = try {
                    stack.finish()
                } catch (t: Throwable) {
                    null
                }
                var uri: Uri? = null
                if (bytes != null) {
                    val g = gradeBytes(bytes, 0)
                    uri = save(g.first, g.second, "N")
                }
                runOnUiThread {
                    running = false
                    showThumb(uri, "image/jpeg")
                    info.text = if (uri != null) "Saved. Check gallery" else "Night photo failed"
                }
            }
        }

        fun next() {
            if (done >= total || cancel) {
                if (stack.count > 0) {
                    finishNight()
                } else {
                    running = false
                    ring.setP(0f, false)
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
                    ring.setP(done.toFloat() / total, true)
                    next()
                }
            }, { msg ->
                running = false
                ring.setP(0f, false)
                info.text = "Capture failed: $msg"
            })
        }
        next()
    }

    private fun shootLapse() {
        val intervalMs = speeds[speedIdx] * 1000L / 30L
        val maxMs = lapseMins[lapseMinIdx] * 60_000L
        val dir = File(cacheDir, "tl")
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        lapseCount = 0
        lapseDir = dir
        lapseLock = true
        applyLive()
        val t0 = System.currentTimeMillis()
        var k = 0
        var active = true

        fun stop() {
            active = false
            wantFrame = false
            lapseDir = null
            lapseLock = false
            applyLive()
            makeVideo(dir, lapseCount)
        }

        fun ui() {
            if (!active) return
            val now = System.currentTimeMillis()
            val el = (now - t0) / 1000
            info.text = String.format("Time-lapse %d:%02d (%d frames)", el / 60, el % 60, lapseCount)
            ring.setP(((now - t0) % 60000L) / 60000f, true)
            handler.postDelayed({ ui() }, 400)
        }

        fun tick() {
            if (!active) return
            val now = System.currentTimeMillis()
            if (cancel || now - t0 >= maxMs || lapseCount >= 1800) {
                stop()
                return
            }
            wantFrame = true
            k++
            val wait = (t0 + k * intervalMs - System.currentTimeMillis()).coerceAtLeast(1L)
            handler.postDelayed({ tick() }, wait)
        }
        ui()
        tick()
    }

    private fun makeVideo(dir: File, count: Int) {
        info.text = "Making video..."
        ring.setP(0f, false)
        val rot = lapseRot
        val g = filterState()
        io.execute {
            val uri = try {
                encodeLapse(dir, count, rot, g)
            } catch (t: Throwable) {
                null
            }
            dir.listFiles()?.forEach { it.delete() }
            runOnUiThread {
                running = false
                showThumb(uri, "video/mp4")
                info.text = if (uri != null) "Time-lapse video saved" else "Video failed"
            }
        }
    }

    private fun fillImage(img: Image, argb: IntArray, w: Int, h: Int) {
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

    private fun encodeLapse(dir: File, count: Int, rot: Int, grade: GradeState?): Uri? {
        if (count < 2) return null
        val bo = BitmapFactory.Options()
        bo.inJustDecodeBounds = true
        BitmapFactory.decodeFile(File(dir, "f0.jpg").path, bo)
        val sw = bo.outWidth
        val sh = bo.outHeight
        if (sw <= 0 || sh <= 0) return null
        val sideways = rot % 180 != 0
        val w0 = if (sideways) sh else sw
        val h0 = if (sideways) sw else sh
        val w = w0 and 1.inv()
        val h = h0 and 1.inv()
        val m = Matrix()
        m.postRotate(rot.toFloat())
        when (rot) {
            90 -> m.postTranslate(sh.toFloat(), 0f)
            180 -> m.postTranslate(sw.toFloat(), sh.toFloat())
            270 -> m.postTranslate(0f, sw.toFloat())
        }
        m.postScale(w.toFloat() / w0, h.toFloat() / h0)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        if (grade != null) paint.colorFilter = GradeEngine.filter(grade)

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "NDC_${System.currentTimeMillis()}_TL.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/NightDayCamera")
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        val pfd = contentResolver.openFileDescriptor(uri, "rw") ?: return null

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
        format.setInteger(
            MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
        )
        format.setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
        format.setInteger(MediaFormat.KEY_FRAME_RATE, 30)
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        var started = false
        val bi = MediaCodec.BufferInfo()

        fun drain(end: Boolean) {
            var guard = 0
            while (true) {
                val idx = codec.dequeueOutputBuffer(bi, if (end) 10_000L else 0L)
                if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!end) return
                    guard++
                    if (guard > 300) return
                } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                    started = true
                } else if (idx >= 0) {
                    val buf = codec.getOutputBuffer(idx)
                    if ((bi.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) bi.size = 0
                    if (bi.size > 0 && started && buf != null) {
                        buf.position(bi.offset)
                        buf.limit(bi.offset + bi.size)
                        muxer.writeSampleData(track, buf, bi)
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if ((bi.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                }
            }
        }

        val work = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(work)
        val px = IntArray(w * h)
        var pts = 0L
        for (i in 0 until count) {
            val bmp = BitmapFactory.decodeFile(File(dir, "f$i.jpg").path) ?: continue
            canvas.drawBitmap(bmp, m, paint)
            bmp.recycle()
            work.getPixels(px, 0, w, 0, 0, w, h)
            var inIdx = -1
            while (inIdx < 0) {
                inIdx = codec.dequeueInputBuffer(10_000L)
                drain(false)
            }
            val img = codec.getInputImage(inIdx)
            if (img != null) fillImage(img, px, w, h)
            codec.queueInputBuffer(inIdx, 0, w * h * 3 / 2, pts, 0)
            pts += 1_000_000L / 30L
            drain(false)
            if (i % 10 == 0) runOnUiThread { info.text = "Making video $i/$count" }
        }
        var eos = -1
        while (eos < 0) {
            eos = codec.dequeueInputBuffer(10_000L)
            drain(false)
        }
        codec.queueInputBuffer(eos, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        drain(true)
        codec.stop()
        codec.release()
        if (started) muxer.stop()
        muxer.release()
        work.recycle()
        pfd.close()
        return if (started) uri else null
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
