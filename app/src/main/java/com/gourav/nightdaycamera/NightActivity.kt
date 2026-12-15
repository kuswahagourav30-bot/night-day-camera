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
    private val modeKeys = arrayOf("photo", "stars", "trails", "lapse")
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
    private var starFrames = 60
    private var alignOn = true
    private var boost = 50
    private var trailN = 150
    private var trailVideo = true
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
    @Volatile private var trailStack: TrailStack? = null
    @Volatile private var trailWriter: VideoWriter? = null
    @Volatile private var trailFrames = 0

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
        for (key in listOf(
            "day", "photo", "stars", "trails", "lapse", "video", "pro", "timer", "grid", "filter"
        )) {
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
        if (key == "video") {
            try {
                startActivity(Intent(this, Class.forName("com.gourav.nightdaycamera.VideoActivity")))
            } catch (t: Throwable) {
                info.text = "Video screen not installed yet"
            }
            return
        }
        if (running) return
        val mi = modeKeys.indexOf(key)
        if (mi >= 0 && mi != modeIdx) {
            modeIdx = mi
            afOn = mi == 0 || mi == 3
            focP = 0
            selected = key
            applyLive()
        } else {
            selected = if (selected == key) "" else key
        }
        buildPanel()
        refreshChips()
    }

    private fun refreshChips() {
        chips["day"]?.text = "DAY"
        chips["photo"]?.text = "Photo"
        chips["stars"]?.text = "Stars"
        chips["trails"]?.text = "Trails"
        chips["lapse"]?.text = "Time-lapse"
        chips["video"]?.text = "VIDEO"
        chips["pro"]?.text = "Pro"
        chips["timer"]?.text = "Timer: " + (if (timerVals[timerIdx] == 0) "Off" else "${timerVals[timerIdx]}s")
        chips["grid"]?.text = "Grid: " + (if (gridOn) "On" else "Off")
        chips["filter"]?.text = "Filter: " + filterNames[filterIdx]
        for ((k, c) in chips) {
            val active = k == selected || k == modeKeys[modeIdx]
            c.setTextColor(if (active) Color.YELLOW else Color.WHITE)
        }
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

    private fun timerStepper() = addStepper(
        "Timer", { if (timerVals[timerIdx] == 0) "Off" else "${timerVals[timerIdx]} s" }, false
    ) { d -> timerIdx = (timerIdx + d + timerVals.size) % timerVals.size }

    private fun buildPanel() {
        panel.removeAllViews()
        panelScroll.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        when (selected) {
            "photo" -> {
                addText("Photo", true)
                timerStepper()
                addText("Open Pro for ISO, shutter, EV, WB and focus")
            }
            "stars" -> {
                addText("Stars (stacked photo)", true)
                addStepper("Frames", { starFrames.toString() }, true) { d ->
                    starFrames = (starFrames + d * 20).coerceIn(20, 200)
                }
                val per = if (shValue() != 0L) shValue() else expMax
                addText(String.format("Each frame %s, total about %.0f s", shText(per), starFrames * (per / 1e9 + 0.3)))
                addToggle("Align stars", { alignOn }, { alignOn = it })
                addSlider("Star boost", { boost }, { boost = it }, { "$boost%" })
                addText("Use a tripod, dark sky. Focus is set to infinity.")
            }
            "trails" -> {
                addText("Star trails", true)
                addStepper("Frames", { trailN.toString() }, true) { d ->
                    trailN = (trailN + d * 30).coerceIn(60, 300)
                }
                val per = if (shValue() != 0L) shValue() else expMax
                addText(String.format("Capture about %.0f s", trailN * per / 1e9))
                addText(String.format("Video about %.0f s", trailN / 30f))
                addToggle("Make video", { trailVideo }, { trailVideo = it })
                addText("Tripod needed. Gives a trail photo and a growing-trails video.")
            }
            "lapse" -> {
                addText("Time-lapse video", true)
                addStepper("Speed", { speeds[speedIdx].toString() + "x" }, true) { d ->
                    speedIdx = (speedIdx + d + speeds.size) % speeds.size
                }
                addStepper("Record up to", { lapseMins[lapseMinIdx].toString() + " min" }, true) { d ->
                    lapseMinIdx = (lapseMinIdx + d + lapseMins.size) % lapseMins.size
                }
                val sec = lapseMins[lapseMinIdx] * 60f
                addText(String.format("Video about %.0f s at 30 fps", sec / speeds[speedIdx]))
                addText("Exposure and white balance stay locked while recording")
                focusControls()
            }
            "pro" -> {
                addText("Pro controls", true)
                isoSlider()
                shSlider("Shutter")
                addSlider("EV", { evP }, { evP = it }, { String.format("%+.1f", evValue()) })
                addSlider("White balance", { wbP }, { wbP = it }, { wbNames[wbIdx()] })
                focusControls()
                val reset = chip("Reset Pro")
                reset.setOnClickListener {
                    isoP = 0
                    shP = 0
                    evP = 50
                    wbP = 0
                    afOn = true
                    focP = 0
                    refreshChips()
                    applyLive()
                    buildPanel()
                }
                panel.addView(
                    reset,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(8) }
                )
            }
            "timer" -> timerStepper()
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
        val night = modeIdx == 1 || modeIdx == 2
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

    private fun yuvToArgb(image: ImageProxy): IntArray {
        val w = image.width
        val h = image.height
        val yP = image.planes[0]
        val uP = image.planes[1]
        val vP = image.planes[2]
        val yb = yP.buffer
        val ub = uP.buffer
        val vb = vP.buffer
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val yr = y * yP.rowStride
            val ur = (y shr 1) * uP.rowStride
            val vr = (y shr 1) * vP.rowStride
            for (x in 0 until w) {
                val yy = yb.get(yr + x * yP.pixelStride).toInt() and 0xFF
                val u = (ub.get(ur + (x shr 1) * uP.pixelStride).toInt() and 0xFF) - 128
                val v = (vb.get(vr + (x shr 1) * vP.pixelStride).toInt() and 0xFF) - 128
                val r = (yy + 1.402f * v).toInt().coerceIn(0, 255)
                val g = (yy - 0.344f * u - 0.714f * v).toInt().coerceIn(0, 255)
                val b = (yy + 1.772f * u).toInt().coerceIn(0, 255)
                out[y * w + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    private fun onFrame(image: ImageProxy) {
        try {
            val ts = trailStack
            if (ts != null) {
                val argb = yuvToArgb(image)
                ts.add(argb, image.width, image.height, image.imageInfo.rotationDegrees)
                if (trailVideo) {
                    val bmp = ts.frameBitmap()
                    val land = bmp.width >= bmp.height
                    val tw = if (land) 1440 else 1080
                    val th = if (land) 1080 else 1440
                    val sc = Bitmap.createScaledBitmap(bmp, tw, th, true)
                    var wr = trailWriter
                    if (wr == null) {
                        val nw = VideoWriter(contentResolver, tw, th)
                        if (nw.open("ST")) {
                            trailWriter = nw
                            wr = nw
                        }
                    }
                    if (wr != null) {
                        val px = IntArray(tw * th)
                        sc.getPixels(px, 0, tw, 0, 0, tw, th)
                        wr.add(px)
                    }
                    if (sc !== bmp) sc.recycle()
                    bmp.recycle()
                }
                trailFrames++
                return
            }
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
            1 -> shootStars()
            2 -> shootTrails()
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

    private fun shootStars() {
        val total = starFrames
        val stack = StarStack()
        val align = alignOn
        val bst = boost
        var done = 0
        info.text = "Stars 0/$total: keep the phone still"

        fun finishStars() {
            info.text = "Stacking..."
            ring.setP(0f, false)
            io.execute {
                val bytes = try {
                    stack.finish(bst)
                } catch (t: Throwable) {
                    null
                }
                var uri: Uri? = null
                if (bytes != null) {
                    val g = gradeBytes(bytes, 0)
                    uri = save(g.first, g.second, "S")
                }
                runOnUiThread {
                    running = false
                    showThumb(uri, "image/jpeg")
                    info.text = if (uri != null) "Saved. Check gallery" else "Stars photo failed"
                }
            }
        }

        fun next() {
            if (done >= total || cancel) {
                if (stack.count > 0) {
                    finishStars()
                } else {
                    running = false
                    ring.setP(0f, false)
                    info.text = "Cancelled"
                }
                return
            }
            grab({ d, rot ->
                try {
                    stack.add(d, rot, align)
                } catch (t: Throwable) {
                    // frame skipped
                }
                done++
                runOnUiThread {
                    info.text = "Stars $done/$total"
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

    private fun shootTrails() {
        val target = trailN
        val ts = TrailStack()
        trailWriter = null
        trailFrames = 0
        trailStack = ts
        info.text = "Trails 0/$target"

        fun finishTrails() {
            trailStack = null
            ring.setP(0f, false)
            info.text = "Making trail photo and video..."
            analysisExec.execute {
                val writer = trailWriter
                trailWriter = null
                val vUri = try {
                    writer?.finish()
                } catch (t: Throwable) {
                    null
                }
                var pUri: Uri? = null
                if (ts.count > 0) {
                    val g = gradeBytes(ts.photoBytes(), 0)
                    pUri = save(g.first, g.second, "TR")
                }
                runOnUiThread {
                    running = false
                    if (vUri != null) showThumb(vUri, "video/mp4") else showThumb(pUri, "image/jpeg")
                    info.text = if (pUri != null) "Trails saved (photo + video)" else "Trails failed"
                }
            }
        }

        fun ui() {
            val n = trailFrames
            info.text = "Trails $n/$target"
            ring.setP(n.toFloat() / target, true)
            if (cancel || n >= target) {
                finishTrails()
            } else {
                handler.postDelayed({ ui() }, 300)
            }
        }
        ui()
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
            makeLapseVideo(dir, lapseCount)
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

    private fun makeLapseVideo(dir: File, count: Int) {
        info.text = "Making video..."
        ring.setP(0f, false)
        val rot = lapseRot
        val g = filterState()
        io.execute {
            var uri: Uri? = null
            try {
                uri = encodeLapse(dir, count, rot, g)
            } catch (t: Throwable) {
                uri = null
            }
            dir.listFiles()?.forEach { it.delete() }
            runOnUiThread {
                running = false
                showThumb(uri, "video/mp4")
                info.text = if (uri != null) "Time-lapse video saved" else "Video failed"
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
        val writer = VideoWriter(contentResolver, w, h)
        if (!writer.open("TL")) return null
        val work = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(work)
        val px = IntArray(w * h)
        for (i in 0 until count) {
            val bmp = BitmapFactory.decodeFile(File(dir, "f$i.jpg").path) ?: continue
            canvas.drawBitmap(bmp, m, paint)
            bmp.recycle()
            work.getPixels(px, 0, w, 0, 0, w, h)
            writer.add(px)
            if (i % 10 == 0) runOnUiThread { info.text = "Making video $i/$count" }
        }
        work.recycle()
        return writer.finish()
    }
}
