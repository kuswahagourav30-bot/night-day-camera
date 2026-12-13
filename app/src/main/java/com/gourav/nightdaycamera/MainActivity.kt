package com.gourav.nightdaycamera

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.YuvImage
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ExifInterface
import android.media.MediaActionSound
import android.media.ToneGenerator
import android.net.Uri
import android.os.Bundle
import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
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
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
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
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var gridOverlay: GridOverlayView
    private lateinit var flashBtn: TextView
    private lateinit var timerBtn: TextView
    private lateinit var gridBtn: TextView
    private lateinit var dayBtn: TextView
    private lateinit var nightBtn: TextView
    private lateinit var countdownText: TextView
    private lateinit var thumbnail: ImageView
    private lateinit var zoomText: TextView
    private lateinit var zoom1: TextView
    private lateinit var zoom2: TextView
    private lateinit var zoom5: TextView
    private lateinit var focusRing: View
    private lateinit var exposureText: TextView
    private lateinit var flashOverlay: View
    private lateinit var gradeBtn: TextView
    private lateinit var gradePanel: View
    private lateinit var wheelSh: ColorWheelView
    private lateinit var wheelMi: ColorWheelView
    private lateinit var wheelHi: ColorWheelView
    private lateinit var amtSh: SeekBar
    private lateinit var amtMi: SeekBar
    private lateinit var amtHi: SeekBar
    private lateinit var seekBright: SeekBar
    private lateinit var seekContrast: SeekBar
    private lateinit var seekColors: SeekBar
    private lateinit var autoBtn: TextView
    private lateinit var burstBtn: TextView
    private lateinit var photoModeBtn: TextView
    private lateinit var portraitModeBtn: TextView
    private lateinit var movingModeBtn: TextView
    private lateinit var blurBtn: TextView
    private lateinit var progressText: TextView
    private lateinit var strengthBar: SeekBar
    private lateinit var vignetteView: VignetteView
    private lateinit var portraitOverlay: ImageView
    private lateinit var compareBtn: TextView
    private lateinit var lockBtn: TextView

    private var autoOn = false
    private var lastAnalysis = 0L
    private var lastPortraitFrame = 0L
    private var autoCandidate = ""
    private var autoVotes = 0
    private var autoApplied = ""
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private var burstCount = 0
    private var moving = false
    private var portrait = false
    private var blurLevel = 2
    private var busy = false

    private var filterLocked = false
    private var currentPreset = ""
    @Volatile private var sceneMean = 128f
    private var torchOn = false
    private var screenLightOn = false

    @Volatile private var fastActive = false
    @Volatile private var fastHolding = false
    @Volatile private var fastRequireHold = true
    @Volatile private var fastMax = 0
    @Volatile private var fastIssued = 0
    @Volatile private var fastLast = 0L
    private var fastList = ArrayList<Uri>()
    private var fastSnap = GradeState()
    private var holdFired = false
    private val holdRunnable = Runnable {
        holdFired = true
        startBurst(burstCount, true)
    }
    private val burstWatchdog = Runnable {
        if (fastActive) finishFast()
    }

    private var imageCapture: ImageCapture? = null
    private var camera: Camera? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashMode = ImageCapture.FLASH_MODE_OFF
    private var timerSeconds = 0
    private var lastPhotoUri: Uri? = null
    private var countDown: CountDownTimer? = null
    private var countdownRunning = false

    private val shutterSound = MediaActionSound()
    private var tone: ToneGenerator? = null
    private val handler = Handler(Looper.getMainLooper())
    private var focusActive = false
    private var exposureIndexF = 0f
    private val glass: Int = Color.argb(110, 0, 0, 0)

    private val grade = GradeState()
    private val base = GradeState()
    private val presetViews = ArrayList<TextView>()
    private val gradePrefs by lazy { getSharedPreferences("grade", Context.MODE_PRIVATE) }
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private val hideFocus = Runnable {
        focusRing.visibility = View.GONE
        exposureText.visibility = View.GONE
        focusActive = false
    }

    private val hideLabel = Runnable { progressText.visibility = View.GONE }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera()
            else Toast.makeText(this, "Camera permission is required", Toast.LENGTH_LONG).show()
        }

    private fun roundBg(color: Int, radius: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(color)
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun snapshot(): GradeState = GradeState().also { it.copyFrom(grade) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        gridOverlay = findViewById(R.id.gridOverlay)
        flashBtn = findViewById(R.id.flashBtn)
        timerBtn = findViewById(R.id.timerBtn)
        gridBtn = findViewById(R.id.gridBtn)
        dayBtn = findViewById(R.id.dayBtn)
        nightBtn = findViewById(R.id.nightBtn)
        countdownText = findViewById(R.id.countdownText)
        thumbnail = findViewById(R.id.thumbnail)
        zoomText = findViewById(R.id.zoomText)
        zoom1 = findViewById(R.id.zoom1x)
        zoom2 = findViewById(R.id.zoom2x)
        zoom5 = findViewById(R.id.zoom5x)
        focusRing = findViewById(R.id.focusRing)
        exposureText = findViewById(R.id.exposureText)
        flashOverlay = findViewById(R.id.flashOverlay)
        gradeBtn = findViewById(R.id.gradeBtn)
        gradePanel = findViewById(R.id.gradePanel)
        wheelSh = findViewById(R.id.wheelShadows)
        wheelMi = findViewById(R.id.wheelMid)
        wheelHi = findViewById(R.id.wheelHigh)
        amtSh = findViewById(R.id.amtShadows)
        amtMi = findViewById(R.id.amtMid)
        amtHi = findViewById(R.id.amtHigh)
        seekBright = findViewById(R.id.seekBright)
        seekContrast = findViewById(R.id.seekContrast)
        seekColors = findViewById(R.id.seekColors)
        autoBtn = findViewById(R.id.autoBtn)
        val shutter = findViewById<View>(R.id.shutterButton)
        val flipBtn = findViewById<View>(R.id.flipBtn)

        shutter.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
            setStroke(10, Color.DKGRAY)
        }
        thumbnail.background = roundBg(Color.DKGRAY, 16f)
        thumbnail.clipToOutline = true
        findViewById<View>(R.id.topBar).background = roundBg(glass, 60f)
        findViewById<View>(R.id.modeBar).background = roundBg(glass, 60f)
        findViewById<View>(R.id.zoomBar).background = roundBg(glass, 60f)
        flipBtn.background = roundBg(glass, 60f)
        gradeBtn.background = roundBg(glass, 60f)
        gradePanel.background = roundBg(Color.argb(242, 18, 18, 20), 48f)
        focusRing.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setStroke(4, Color.YELLOW)
            setColor(Color.TRANSPARENT)
        }
        findViewById<View>(R.id.savePresetBtn).background =
            roundBg(Color.argb(45, 255, 255, 255), 40f)
        findViewById<View>(R.id.doneBtn).background = roundBg(Color.parseColor("#FFD60A"), 40f)

        shutterSound.load(MediaActionSound.SHUTTER_CLICK)
        try {
            tone = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
        } catch (e: Exception) {
            tone = null
        }

        shutter.setOnClickListener { onShutterPressed() }
        shutter.setOnTouchListener { _, e ->
            if (burstCount > 0 && !moving && !portrait && timerSeconds == 0 && !countdownRunning) {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        holdFired = false
                        handler.postDelayed(holdRunnable, 250)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        handler.removeCallbacks(holdRunnable)
                        if (holdFired) {
                            stopHoldBurst()
                        } else if (e.actionMasked == MotionEvent.ACTION_UP && !busy) {
                            takeSingle()
                        }
                    }
                }
                true
            } else {
                false
            }
        }
        flipBtn.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            startCamera()
        }
        flashBtn.setOnClickListener { cycleFlash() }
        timerBtn.setOnClickListener { cycleTimer() }
        gridBtn.setOnClickListener { toggleGrid() }
        dayBtn.setOnClickListener { selectMode(true) }
        nightBtn.setOnClickListener { startActivity(Intent(this, NightActivity::class.java)) }
                AutoFocus.attach(this, previewView, { camera }, { startCamera() }, { !busy })
        thumbnail.setOnClickListener { openGallery() }
        autoBtn.setOnClickListener { toggleAuto() }
        zoom1.setOnClickListener { setZoom(1f) }
        zoom2.setOnClickListener { setZoom(2f) }
        zoom5.setOnClickListener { setZoom(5f) }

        buildExtraUi()
        buildGradeExtras()
        setupGrading()
        restoreLock()
        setupTouch()
        selectMode(true)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onDestroy() {
        countDown?.cancel()
        handler.removeCallbacks(hideFocus)
        handler.removeCallbacks(hideLabel)
        handler.removeCallbacks(holdRunnable)
        handler.removeCallbacks(burstWatchdog)
        stopLight()
        tone?.release()
        shutterSound.release()
        ioExecutor.shutdown()
        analysisExecutor.shutdown()
        super.onDestroy()
    }

    // ---------- Extra UI ----------

    private fun addBelowPanel(v: View) {
        val root = previewView.parent as ViewGroup
        root.addView(v, root.indexOfChild(gradePanel))
    }

    private fun modeText(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { onClick() }
        }

    private fun sideChip(label: String, topDp: Int): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = roundBg(glass, 60f)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = dp(topDp)
                marginEnd = dp(16)
            }
        }

    private fun buildExtraUi() {
        val root = previewView.parent as ViewGroup
        vignetteView = VignetteView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(vignetteView, root.indexOfChild(previewView) + 1)

        portraitOverlay = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(portraitOverlay, root.indexOfChild(previewView) + 1)

        burstBtn = sideChip("Burst: Off", 222)
        burstBtn.setOnClickListener { cycleBurst() }
        addBelowPanel(burstBtn)

        compareBtn = sideChip("Hold: Original", 274)
        compareBtn.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    applyGradePreview(true)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    applyGradePreview(false)
                    if (e.actionMasked == MotionEvent.ACTION_UP) v.performClick()
                    true
                }
                else -> true
            }
        }
        addBelowPanel(compareBtn)

        lockBtn = sideChip("Lock: Off", 326)
        lockBtn.setOnClickListener { toggleLock() }
        addBelowPanel(lockBtn)

        blurBtn = sideChip("Blur: Medium", 378)
        blurBtn.setOnClickListener { cycleBlur() }
        addBelowPanel(blurBtn)

        photoModeBtn = modeText("Photo") { setCaptureMode(0) }
        portraitModeBtn = modeText("Portrait") { setCaptureMode(1) }
        movingModeBtn = modeText("Moving") { setCaptureMode(2) }
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundBg(glass, 60f)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(212)
            }
        }
        strip.addView(photoModeBtn)
        strip.addView(portraitModeBtn)
        strip.addView(movingModeBtn)
        addBelowPanel(strip)

        progressText = TextView(this).apply {
            setTextColor(Color.YELLOW)
            textSize = 14f
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = roundBg(glass, 60f)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = dp(160)
            }
        }
        addBelowPanel(progressText)

        setCaptureMode(0)
    }

    private fun buildGradeExtras() {
        val content = (gradePanel as ScrollView).getChildAt(0) as LinearLayout
        for (id in intArrayOf(
            R.id.presetAuto, R.id.presetFilm, R.id.presetVintage,
            R.id.presetTeal, R.id.presetMine
        )) {
            findViewById<View>(id).visibility = View.GONE
        }

        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (name in GradeEngine.presetNames) {
            val chipView = TextView(this).apply {
                text = name
                setTextColor(Color.WHITE)
                textSize = 12f
                setPadding(dp(14), dp(9), dp(14), dp(9))
                background = roundBg(Color.argb(45, 255, 255, 255), 40f)
                setOnClickListener { onPresetChosen(name) }
            }
            presetViews.add(chipView)
            row.addView(
                chipView,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(dp(3), 0, dp(3), 0) }
            )
        }
        scroll.addView(row)
        content.addView(
            scroll, 2,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        )

        val strengthRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val label = TextView(this).apply {
            text = "Strength"
            setTextColor(Color.parseColor("#DDDDDD"))
            textSize = 12f
        }
        strengthRow.addView(
            label,
            LinearLayout.LayoutParams(dp(84), ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        strengthBar = SeekBar(this).apply {
            max = 100
            progress = 100
            progressTintList = ColorStateList.valueOf(Color.parseColor("#FFD60A"))
            thumbTintList = ColorStateList.valueOf(Color.WHITE)
        }
        strengthBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    grade.copyFrom(base.scaled(progress / 100f))
                    syncUi()
                    onGradeChanged()
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        strengthRow.addView(strengthBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(
            strengthRow, 3,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        )
    }

    private fun setCaptureMode(mode: Int) {
        moving = mode == 2
        portrait = mode == 1
        photoModeBtn.setTextColor(if (mode == 0) Color.YELLOW else Color.WHITE)
        portraitModeBtn.setTextColor(if (mode == 1) Color.YELLOW else Color.WHITE)
        movingModeBtn.setTextColor(if (mode == 2) Color.YELLOW else Color.WHITE)
        burstBtn.alpha = if (mode == 0) 1f else 0.4f
        blurBtn.visibility = if (mode == 1) View.VISIBLE else View.GONE
        portraitOverlay.visibility = if (mode == 1) View.VISIBLE else View.GONE
        if (mode != 1) portraitOverlay.setImageDrawable(null)
        if (mode == 1) {
            Toast.makeText(
                this, "Portrait: tap the screen to choose focus when there is no person",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun cycleBlur() {
        blurLevel = when (blurLevel) {
            1 -> 2
            2 -> 3
            else -> 1
        }
        blurBtn.text = when (blurLevel) {
            1 -> "Blur: Low"
            2 -> "Blur: Medium"
            else -> "Blur: High"
        }
    }

    private fun cycleBurst() {
        if (moving || portrait) {
            Toast.makeText(this, "Burst works in Photo mode only", Toast.LENGTH_SHORT).show()
            return
        }
        burstCount = when (burstCount) {
            0 -> 10
            10 -> 15
            15 -> 20
            else -> 0
        }
        burstBtn.text = if (burstCount == 0) "Burst: Off" else "Burst: $burstCount"
        burstBtn.setTextColor(if (burstCount == 0) Color.WHITE else Color.YELLOW)
        if (burstCount > 0 && timerSeconds == 0) {
            Toast.makeText(this, "Hold the shutter to shoot", Toast.LENGTH_SHORT).show()
        }
    }

    private fun flashLabel(text: String) {
        progressText.text = text
        progressText.visibility = View.VISIBLE
        handler.removeCallbacks(hideLabel)
        handler.postDelayed(hideLabel, 1500)
    }

    // ---------- Filter lock ----------

    private fun toggleLock() {
        filterLocked = !filterLocked
        updateLockUi()
        gradePrefs.edit()
            .putBoolean("locked", filterLocked)
            .putString("locked_state", grade.serialize())
            .putString("locked_name", currentPreset)
            .apply()
        if (filterLocked) gradePanel.visibility = View.GONE
        Toast.makeText(
            this, if (filterLocked) "Filter locked" else "Filter unlocked", Toast.LENGTH_SHORT
        ).show()
    }

    private fun updateLockUi() {
        lockBtn.text = if (filterLocked) "Lock: On" else "Lock: Off"
        lockBtn.setTextColor(if (filterLocked) Color.YELLOW else Color.WHITE)
        gradeBtn.alpha = if (filterLocked) 0.5f else 1f
    }

    private fun restoreLock() {
        if (!gradePrefs.getBoolean("locked", false)) return
        val saved = gradePrefs.getString("locked_state", null)?.let { GradeState.parse(it) }
            ?: return
        filterLocked = true
        applyPreset(saved)
        highlightPreset(gradePrefs.getString("locked_name", "") ?: "")
        updateLockUi()
    }

    private fun lockedToast() {
        Toast.makeText(this, "Filter is locked. Tap Lock to unlock.", Toast.LENGTH_SHORT).show()
    }

    // ---------- Color grading ----------

    private fun setupGrading() {
        gradeBtn.setOnClickListener {
            if (filterLocked) {
                lockedToast()
            } else {
                gradePanel.visibility =
                    if (gradePanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            }
        }
        findViewById<View>(R.id.doneBtn).setOnClickListener { gradePanel.visibility = View.GONE }
        findViewById<View>(R.id.resetBtn).setOnClickListener {
            if (filterLocked) {
                lockedToast()
            } else {
                applyPreset(GradeState())
                highlightPreset("")
            }
        }
        findViewById<View>(R.id.savePresetBtn).setOnClickListener {
            gradePrefs.edit().putString("mine", grade.serialize()).apply()
            Toast.makeText(this, "Preset saved", Toast.LENGTH_SHORT).show()
        }

        wheelSh.onChange = {
            grade.shX = wheelSh.valueX
            grade.shY = wheelSh.valueY
            onManualChange()
        }
        wheelMi.onChange = {
            grade.miX = wheelMi.valueX
            grade.miY = wheelMi.valueY
            onManualChange()
        }
        wheelHi.onChange = {
            grade.hiX = wheelHi.valueX
            grade.hiY = wheelHi.valueY
            onManualChange()
        }
        onSeek(amtSh) { grade.shAmt = it / 100f }
        onSeek(amtMi) { grade.miAmt = it / 100f }
        onSeek(amtHi) { grade.hiAmt = it / 100f }
        onSeek(seekBright) { grade.brightness = (it - 50) / 50f }
        onSeek(seekContrast) { grade.contrast = (it - 50) / 50f }
        onSeek(seekColors) { grade.colors = (it - 50) / 50f }
    }

    private fun onSeek(bar: SeekBar, block: (Int) -> Unit) {
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    block(progress)
                    onManualChange()
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun onPresetChosen(name: String) {
        if (filterLocked) {
            lockedToast()
            return
        }
        if (name == "Mine") {
            val saved = gradePrefs.getString("mine", null)?.let { GradeState.parse(it) }
            if (saved == null) {
                Toast.makeText(this, "No saved preset yet", Toast.LENGTH_SHORT).show()
                return
            }
            applyPreset(saved)
        } else {
            applyPreset(GradeEngine.preset(name))
        }
        highlightPreset(name)
    }

    private fun highlightPreset(name: String) {
        currentPreset = name
        for (v in presetViews) {
            v.setTextColor(if (v.text.toString() == name) Color.YELLOW else Color.WHITE)
        }
    }

    private fun applyPreset(p: GradeState) {
        base.copyFrom(p)
        grade.copyFrom(p)
        strengthBar.progress = 100
        syncUi()
        onGradeChanged()
    }

    private fun onManualChange() {
        base.copyFrom(grade)
        strengthBar.progress = 100
        highlightPreset("")
        onGradeChanged()
    }

    private fun syncUi() {
        wheelSh.setValue(grade.shX, grade.shY)
        wheelMi.setValue(grade.miX, grade.miY)
        wheelHi.setValue(grade.hiX, grade.hiY)
        amtSh.progress = (grade.shAmt * 100f).toInt()
        amtMi.progress = (grade.miAmt * 100f).toInt()
        amtHi.progress = (grade.hiAmt * 100f).toInt()
        seekBright.progress = (grade.brightness * 50f + 50f).toInt()
        seekContrast.progress = (grade.contrast * 50f + 50f).toInt()
        seekColors.progress = (grade.colors * 50f + 50f).toInt()
    }

    private fun onGradeChanged() {
        applyGradePreview()
        gradeBtn.setTextColor(if (GradeEngine.isNeutral(grade)) Color.WHITE else Color.YELLOW)
    }

    private fun findTextureView(group: ViewGroup): TextureView? {
        for (i in 0 until group.childCount) {
            val c = group.getChildAt(i)
            if (c is TextureView) return c
            if (c is ViewGroup) {
                val found = findTextureView(c)
                if (found != null) return found
            }
        }
        return null
    }

    private fun applyGradePreview(showOriginal: Boolean = false) {
        vignetteView.amount = if (showOriginal) 0f else grade.vignette
        portraitOverlay.colorFilter =
            if (showOriginal || GradeEngine.isNeutral(grade)) null else GradeEngine.filter(grade)
        val tv = findTextureView(previewView) ?: return
        if (showOriginal || GradeEngine.isNeutral(grade)) {
            tv.setLayerType(View.LAYER_TYPE_NONE, null)
        } else {
            val paint = Paint()
            paint.colorFilter = GradeEngine.filter(grade)
            tv.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        }
    }

    private fun readRotation(uri: Uri): Int {
        return try {
            contentResolver.openInputStream(uri)?.use { s ->
                when (ExifInterface(s).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        } catch (e: Exception) {
            0
        }
    }

    private fun gradeSavedPhoto(uri: Uri, snap: GradeState) {
        ioExecutor.execute {
            try {
                val rotation = readRotation(uri)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                }
                var sample = 1
                while ((bounds.outWidth / sample) * (bounds.outHeight / sample) > 20_000_000) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                val bmp = contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                } ?: return@execute
                val sideways = rotation % 180 != 0
                val w = if (sideways) bmp.height else bmp.width
                val h = if (sideways) bmp.width else bmp.height
                val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val mat = Matrix()
                mat.postRotate(rotation.toFloat())
                when (rotation) {
                    90 -> mat.postTranslate(bmp.height.toFloat(), 0f)
                    180 -> mat.postTranslate(bmp.width.toFloat(), bmp.height.toFloat())
                    270 -> mat.postTranslate(0f, bmp.width.toFloat())
                }
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                paint.colorFilter = GradeEngine.filter(snap)
                val canvas = Canvas(out)
                canvas.drawBitmap(bmp, mat, paint)
                bmp.recycle()
                GradeEngine.drawVignette(canvas, w.toFloat(), h.toFloat(), snap.vignette)
                contentResolver.openOutputStream(uri, "wt")?.use {
                    out.compress(Bitmap.CompressFormat.JPEG, 100, it)
                }
                out.recycle()
                runOnUiThread { showThumbnail(uri) }
            } catch (t: Throwable) {
                runOnUiThread {
                    Toast.makeText(this, "Could not apply grading to the photo", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // ---------- Camera ----------

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setJpegQuality(100)
                .setFlashMode(flashMode)
                .build()
            exposureIndexF = 0f
            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            try {
                imageCapture = null
                provider.unbindAll()
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(1080, 1440))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analysisExecutor) { image -> analyzeFrame(image) }
                camera = provider.bindToLifecycle(this, selector, preview, capture, analysis)
                imageCapture = capture
                portraitOverlay.scaleX =
                    if (lensFacing == CameraSelector.LENS_FACING_FRONT) -1f else 1f
                camera?.cameraInfo?.zoomState?.observe(this) { state ->
                    val r = state.zoomRatio
                    zoomText.text = "%.1fx".format(r)
                    zoom1.setTextColor(if (r < 1.5f) Color.YELLOW else Color.WHITE)
                    zoom2.setTextColor(if (r >= 1.5f && r < 3.5f) Color.YELLOW else Color.WHITE)
                    zoom5.setTextColor(if (r >= 3.5f) Color.YELLOW else Color.WHITE)
                }
                previewView.post { applyGradePreview() }
                handler.postDelayed({ applyGradePreview() }, 500)
            } catch (e: Exception) {
                Toast.makeText(this, "Could not start camera: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun toggleAuto() {
        autoOn = !autoOn
        autoBtn.setTextColor(if (autoOn) Color.YELLOW else Color.WHITE)
        autoCandidate = ""
        autoVotes = 0
        autoApplied = ""
        if (autoOn) {
            flashMode = ImageCapture.FLASH_MODE_AUTO
            imageCapture?.flashMode = flashMode
            flashBtn.text = "Flash: Auto"
            Toast.makeText(this, "Auto is on", Toast.LENGTH_SHORT).show()
        } else {
            camera?.cameraControl?.setExposureCompensationIndex(0)
            exposureIndexF = 0f
            if (!filterLocked) {
                applyPreset(GradeState())
                highlightPreset("")
            }
        }
    }

    private fun planeMean(p: ImageProxy.PlaneProxy, w: Int, h: Int): Float {
        val b = p.buffer
        val rs = p.rowStride
        val ps = p.pixelStride
        var s = 0L
        var n = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val idx = y * rs + x * ps
                if (idx < b.limit()) {
                    s += b.get(idx).toInt() and 0xFF
                    n++
                }
                x += 8
            }
            y += 8
        }
        return if (n == 0) 128f else s.toFloat() / n
    }

    private fun portraitFrame(image: ImageProxy) {
        val now = System.currentTimeMillis()
        if (now - lastPortraitFrame < 100) return
        lastPortraitFrame = now
        val bmp: Bitmap? = try {
            PortraitEngine.liveOverlay(image, blurLevel)
        } catch (t: Throwable) {
            null
        }
        if (bmp == null) return
        runOnUiThread {
            if (portrait) portraitOverlay.setImageBitmap(bmp)
        }
    }

    private fun analyzeFrame(image: ImageProxy) {
        try {
            if (fastActive) {
                handleBurstFrame(image)
                return
            }
            if (portrait && !busy) {
                portraitFrame(image)
                return
            }
            val now = System.currentTimeMillis()
            if (now - lastAnalysis < 700) return
            lastAnalysis = now
            val plane = image.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            var sum = 0L
            var sumSq = 0L
            var n = 0
            var y = 0
            while (y < image.height) {
                var x = 0
                while (x < image.width) {
                    val v = buf.get(y * rowStride + x).toInt() and 0xFF
                    sum += v
                    sumSq += v * v
                    n++
                    x += 16
                }
                y += 16
            }
            if (n == 0) return
            val mean = sum.toFloat() / n
            sceneMean = mean
            if (!autoOn) return
            val variance = sumSq.toFloat() / n - mean * mean
            val std = Math.sqrt(variance.coerceAtLeast(0f).toDouble()).toFloat()
            var u = 128f
            var v = 128f
            if (image.planes.size >= 3) {
                u = planeMean(image.planes[1], image.width / 2, image.height / 2)
                v = planeMean(image.planes[2], image.width / 2, image.height / 2)
            }
            runOnUiThread { applyAuto(mean, std, u, v) }
        } finally {
            image.close()
        }
    }

    private fun applyAuto(mean: Float, std: Float, u: Float, v: Float) {
        if (!autoOn) return
        val cam = camera ?: return
        val state = cam.cameraInfo.exposureState
        if (state.isExposureCompensationSupported) {
            val cur = state.exposureCompensationIndex
            val range = state.exposureCompensationRange
            val target = 118f
            val next = when {
                mean < target - 14f -> cur + 1
                mean > target + 14f -> cur - 1
                else -> cur
            }.coerceIn(range.lower, range.upper)
            if (next != cur) {
                cam.cameraControl.setExposureCompensationIndex(next)
                exposureIndexF = next.toFloat()
            }
        }
        if (filterLocked) return
        val name = GradeEngine.smartPick(mean, std, u, v)
        if (name == autoCandidate) {
            autoVotes++
        } else {
            autoCandidate = name
            autoVotes = 1
        }
        if (autoVotes >= 2 && name != autoApplied) {
            autoApplied = name
            applyPreset(GradeEngine.preset(name).scaled(0.7f))
            highlightPreset(name)
            if (!busy) flashLabel("Auto look: $name")
        }
    }

    private fun setZoom(ratio: Float) {
        val cam = camera ?: return
        val state = cam.cameraInfo.zoomState.value ?: return
        val r = ratio.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        cam.cameraControl.setZoomRatio(r)
    }

    private fun cycleFlash() {
        flashMode = when (flashMode) {
            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
            ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
            else -> ImageCapture.FLASH_MODE_OFF
        }
        imageCapture?.flashMode = flashMode
        flashBtn.text = when (flashMode) {
            ImageCapture.FLASH_MODE_AUTO -> "Flash: Auto"
            ImageCapture.FLASH_MODE_ON -> "Flash: On"
            else -> "Flash: Off"
        }
    }

    private fun cycleTimer() {
        timerSeconds = when (timerSeconds) {
            0 -> 3
            3 -> 5
            5 -> 10
            else -> 0
        }
        timerBtn.text = if (timerSeconds == 0) "Timer: Off" else "Timer: ${timerSeconds}s"
    }

    private fun toggleGrid() {
        val show = gridOverlay.visibility != View.VISIBLE
        gridOverlay.visibility = if (show) View.VISIBLE else View.GONE
        gridBtn.text = if (show) "Grid: On" else "Grid: Off"
    }

    private fun selectMode(day: Boolean) {
        dayBtn.setTextColor(if (day) Color.YELLOW else Color.WHITE)
        nightBtn.setTextColor(if (day) Color.WHITE else Color.YELLOW)
        if (!day) Toast.makeText(this, "Night mode is coming soon", Toast.LENGTH_SHORT).show()
    }

    private fun onShutterPressed() {
        if (countdownRunning) {
            countDown?.cancel()
            countdownRunning = false
            countdownText.visibility = View.GONE
            return
        }
        if (timerSeconds == 0) {
            takePhoto()
            return
        }
        countdownRunning = true
        countdownText.visibility = View.VISIBLE
        countDown = object : CountDownTimer(timerSeconds * 1000L, 1000L) {
            override fun onTick(msLeft: Long) {
                countdownText.text = ((msLeft + 999) / 1000).toString()
                tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
            }

            override fun onFinish() {
                countdownRunning = false
                countdownText.visibility = View.GONE
                takePhoto()
            }
        }.start()
    }

    // ---------- Light for burst and moving ----------

    private fun startLight() {
        val wantLight = flashMode == ImageCapture.FLASH_MODE_ON ||
            (flashMode == ImageCapture.FLASH_MODE_AUTO && sceneMean < 80f)
        if (!wantLight) return
        if (lensFacing == CameraSelector.LENS_FACING_BACK) {
            if (camera?.cameraInfo?.hasFlashUnit() == true) {
                camera?.cameraControl?.enableTorch(true)
                torchOn = true
            }
        } else {
            val lp = window.attributes
            lp.screenBrightness = 1f
            window.attributes = lp
            flashOverlay.animate().cancel()
            flashOverlay.alpha = 0.9f
            flashOverlay.visibility = View.VISIBLE
            screenLightOn = true
        }
    }

    private fun stopLight() {
        if (torchOn) {
            camera?.cameraControl?.enableTorch(false)
            torchOn = false
        }
        if (screenLightOn) {
            flashOverlay.animate().cancel()
            flashOverlay.visibility = View.GONE
            flashOverlay.alpha = 0f
            val lp = window.attributes
            lp.screenBrightness = -1f
            window.attributes = lp
            screenLightOn = false
        }
    }

    // ---------- Capture: single, portrait, fast burst, moving ----------

    private fun newPhotoValues(tag: String): ContentValues = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "NDC_${System.currentTimeMillis()}_$tag")
        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/NightDayCamera")
    }

    private fun takePhoto() {
        if (busy) return
        when {
            moving -> takeMoving()
            portrait -> takePortrait()
            burstCount > 0 -> startBurst(burstCount, false)
            else -> takeSingle()
        }
    }

    private fun takeSingle() {
        val capture = imageCapture ?: return
        val snap = snapshot()
        shutterSound.play(MediaActionSound.SHUTTER_CLICK)
        playCaptureEffect()
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, newPhotoValues("P")
        ).build()

        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    val uri = result.savedUri ?: return
                    showThumbnail(uri)
                    if (!GradeEngine.isNeutral(snap)) gradeSavedPhoto(uri, snap)
                }

                override fun onError(e: ImageCaptureException) {
                    Toast.makeText(this@MainActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    private fun takePortrait() {
        val capture = imageCapture ?: return
        val snap = snapshot()
        val level = blurLevel
        busy = true
        shutterSound.play(MediaActionSound.SHUTTER_CLICK)
        playCaptureEffect()
        handler.removeCallbacks(hideLabel)
        progressText.text = "Portrait: capturing..."
        progressText.visibility = View.VISIBLE

        capture.takePicture(ioExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                var bytes: ByteArray? = null
                var rot = 0
                try {
                    val buf = image.planes[0].buffer
                    val b = ByteArray(buf.remaining())
                    buf.get(b)
                    bytes = b
                    rot = image.imageInfo.rotationDegrees
                } catch (t: Throwable) {
                    // handled below
                } finally {
                    image.close()
                }
                val data = bytes
                if (data == null) {
                    runOnUiThread {
                        busy = false
                        flashLabel("Capture failed")
                    }
                    return
                }
                runOnUiThread { progressText.text = "Portrait: processing..." }
                val result = try {
                    PortraitEngine.process(data, rot, snap, level)
                } catch (t: Throwable) {
                    null
                }
                if (result == null) {
                    saveJpegBytes(data, rot, snap)
                    runOnUiThread {
                        busy = false
                        flashLabel("Portrait failed, saved a normal photo")
                    }
                } else {
                    val uri = try {
                        writeJpeg(result.bytes, 0, "Q")
                    } catch (t: Throwable) {
                        null
                    }
                    runOnUiThread {
                        busy = false
                        uri?.let { showThumbnail(it) }
                        flashLabel(
                            if (result.person) "Portrait saved"
                            else "No person found: focus point used"
                        )
                    }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                runOnUiThread {
                    busy = false
                    flashLabel("Capture failed")
                }
            }
        })
    }

    // Fast burst: frames are taken from the live camera stream

    private fun startBurst(max: Int, requireHold: Boolean) {
        if (busy || max <= 0 || imageCapture == null) return
        busy = true
        fastList = ArrayList()
        fastSnap = snapshot()
        fastMax = max
        fastIssued = 0
        fastLast = 0L
        fastRequireHold = requireHold
        fastHolding = true
        playCaptureEffect()
        startLight()
        handler.removeCallbacks(hideLabel)
        progressText.text = "Burst 0/$max"
        progressText.visibility = View.VISIBLE
        handler.removeCallbacks(burstWatchdog)
        handler.postDelayed(burstWatchdog, 8000)
        fastActive = true
    }

    private fun handleBurstFrame(image: ImageProxy) {
        val now = System.currentTimeMillis()
        if (now - fastLast < 100) return
        if (fastIssued >= fastMax) return
        if (fastRequireHold && !fastHolding) return
        fastLast = now
        val n = fastIssued + 1
        fastIssued = n
        val rotation = image.imageInfo.rotationDegrees
        val bytes = try {
            yuvToJpeg(image, 95)
        } catch (t: Throwable) {
            return
        }
        val target = fastList
        ioExecutor.execute {
            val uri = try {
                writeJpeg(bytes, rotation, "F$n")
            } catch (t: Throwable) {
                null
            }
            if (uri != null) {
                synchronized(target) { target.add(uri) }
            }
        }
        runOnUiThread {
            shutterSound.play(MediaActionSound.SHUTTER_CLICK)
            if (fastActive) progressText.text = "Burst $n/$fastMax"
            checkFastEnd()
        }
    }

    private fun checkFastEnd() {
        if (!fastActive) return
        val ended = fastIssued >= fastMax || (fastRequireHold && !fastHolding)
        if (ended) finishFast()
    }

    private fun stopHoldBurst() {
        fastHolding = false
        checkFastEnd()
    }

    private fun finishFast() {
        fastActive = false
        fastHolding = false
        busy = false
        handler.removeCallbacks(burstWatchdog)
        stopLight()
        val target = fastList
        val snap = fastSnap
        val needsGrading = !GradeEngine.isNeutral(snap)
        ioExecutor.execute {
            val uris = synchronized(target) { ArrayList(target) }
            runOnUiThread {
                progressText.text =
                    if (needsGrading) "Burst done: ${uris.size} photos (grading...)"
                    else "Burst done: ${uris.size} photos"
                handler.removeCallbacks(hideLabel)
                handler.postDelayed(hideLabel, 1800)
                uris.lastOrNull()?.let { showThumbnail(it) }
            }
            if (needsGrading) {
                for (u in uris) gradeSavedPhoto(u, snap)
            }
        }
    }

    private fun yuvToJpeg(image: ImageProxy, quality: Int): ByteArray {
        val w = image.width
        val h = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val nv21 = ByteArray(w * h * 3 / 2)

        val yBuf = yPlane.buffer
        val yRow = yPlane.rowStride
        var pos = 0
        for (row in 0 until h) {
            yBuf.position(row * yRow)
            yBuf.get(nv21, pos, w)
            pos += w
        }

        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val uvRow = uPlane.rowStride
        val uvPix = uPlane.pixelStride
        var o = w * h
        for (row in 0 until h / 2) {
            for (col in 0 until w / 2) {
                val idx = row * uvRow + col * uvPix
                nv21[o++] = vBuf.get(idx)
                nv21[o++] = uBuf.get(idx)
            }
        }

        val yuv = YuvImage(nv21, ImageFormat.NV21, w, h, null)
        val out = ByteArrayOutputStream()
        yuv.compressToJpeg(Rect(0, 0, w, h), quality, out)
        return out.toByteArray()
    }

    private fun writeJpeg(bytes: ByteArray, rotation: Int, tag: String): Uri? {
        val uri = contentResolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, newPhotoValues(tag)
        ) ?: return null
        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
        try {
            contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                val exif = ExifInterface(pfd.fileDescriptor)
                val orientation = when (rotation) {
                    90 -> ExifInterface.ORIENTATION_ROTATE_90
                    180 -> ExifInterface.ORIENTATION_ROTATE_180
                    270 -> ExifInterface.ORIENTATION_ROTATE_270
                    else -> ExifInterface.ORIENTATION_NORMAL
                }
                exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                exif.saveAttributes()
            }
        } catch (e: Exception) {
            // orientation fix is best effort
        }
        return uri
    }

    // Moving mode: 4 quick photos, keep the sharpest

    private fun takeMoving() {
        val capture = imageCapture ?: return
        val snap = snapshot()
        busy = true
        capture.flashMode = ImageCapture.FLASH_MODE_OFF
        shutterSound.play(MediaActionSound.SHUTTER_CLICK)
        playCaptureEffect()
        startLight()
        handler.removeCallbacks(hideLabel)
        progressText.text = "Capturing..."
        progressText.visibility = View.VISIBLE

        val total = 4
        val lock = Any()
        var returned = 0
        var bestBytes: ByteArray? = null
        var bestScore = -1.0
        var bestRotation = 0

        fun finishMoving() {
            val bytes = bestBytes
            val rot = bestRotation
            runOnUiThread {
                stopLight()
                capture.flashMode = flashMode
                busy = false
                progressText.text = if (bytes == null) "Capture failed" else "Saved the sharpest photo"
                handler.removeCallbacks(hideLabel)
                handler.postDelayed(hideLabel, 1500)
            }
            if (bytes != null) saveJpegBytes(bytes, rot, snap)
        }

        fun onFrameDone() {
            val finished = synchronized(lock) {
                returned++
                returned >= total
            }
            if (finished) finishMoving()
        }

        for (i in 0 until total) {
            capture.takePicture(ioExecutor, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    try {
                        val buf = image.planes[0].buffer
                        val bytes = ByteArray(buf.remaining())
                        buf.get(bytes)
                        val rot = image.imageInfo.rotationDegrees
                        val score = sharpness(bytes)
                        synchronized(lock) {
                            if (score > bestScore) {
                                bestScore = score
                                bestBytes = bytes
                                bestRotation = rot
                            }
                        }
                    } catch (t: Throwable) {
                        // skip this frame
                    } finally {
                        image.close()
                        onFrameDone()
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    onFrameDone()
                }
            })
        }
    }

    private fun sharpness(bytes: ByteArray): Double {
        val opts = BitmapFactory.Options()
        opts.inSampleSize = 8
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return 0.0
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        val g = IntArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            g[i] = (((c shr 16) and 0xFF) * 3 + ((c shr 8) and 0xFF) * 6 + (c and 0xFF)) / 10
        }
        var sum = 0.0
        var sumSq = 0.0
        var n = 0
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                val lap = 4 * g[i] - g[i - 1] - g[i + 1] - g[i - w] - g[i + w]
                sum += lap
                sumSq += lap.toDouble() * lap
                n++
            }
        }
        if (n == 0) return 0.0
        val mean = sum / n
        return sumSq / n - mean * mean
    }

    private fun saveJpegBytes(bytes: ByteArray, rotation: Int, snap: GradeState) {
        try {
            val uri = writeJpeg(bytes, rotation, "M") ?: return
            runOnUiThread { showThumbnail(uri) }
            if (!GradeEngine.isNeutral(snap)) gradeSavedPhoto(uri, snap)
        } catch (t: Throwable) {
            runOnUiThread {
                Toast.makeText(this, "Could not save the photo", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun playCaptureEffect() {
        flashOverlay.visibility = View.VISIBLE
        flashOverlay.alpha = 0.85f
        flashOverlay.animate().alpha(0f).setDuration(220).withEndAction {
            flashOverlay.visibility = View.GONE
        }.start()
    }

    private fun showThumbnail(uri: Uri) {
        lastPhotoUri = uri
        try {
            val bmp = contentResolver.loadThumbnail(uri, Size(200, 200), null)
            thumbnail.setImageBitmap(bmp)
        } catch (e: Exception) {
            // thumbnail is optional
        }
    }

    private fun openGallery() {
        val uri = lastPhotoUri
        if (uri == null) {
            Toast.makeText(this, "No photo taken yet", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "image/jpeg")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "No gallery app found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun focusAt(x: Float, y: Float) {
        val cam = camera ?: return
        val point = previewView.meteringPointFactory.createPoint(x, y)
        cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(point).build())

        val vw = previewView.width.toFloat()
        val vh = previewView.height.toFloat()
        if (vw > 0f && vh > 0f) {
            val fx = x / vw
            val fy = y / vh
            val viewAspect = vw / vh
            val imgAspect = 0.75f
            var nx = fx
            var ny = fy
            if (viewAspect < imgAspect) {
                nx = 0.5f + (fx - 0.5f) * (viewAspect / imgAspect)
            } else {
                ny = 0.5f + (fy - 0.5f) * (imgAspect / viewAspect)
            }
            PortraitEngine.focusX =
                if (lensFacing == CameraSelector.LENS_FACING_FRONT) 1f - nx else nx
            PortraitEngine.focusY = ny
        }

        val density = resources.displayMetrics.density
        val size = 80f * density
        focusRing.x = x - size / 2f
        focusRing.y = y - size / 2f
        focusRing.visibility = View.VISIBLE

        val idx = exposureIndexF.toInt()
        val step = cam.cameraInfo.exposureState.exposureCompensationStep.toFloat()
        exposureText.text = "Brightness %+.1f".format(idx * step)
        exposureText.x = (x + size / 2f + 8f).coerceAtMost(previewView.width - 200f * density)
        exposureText.y = y - 10f * density
        exposureText.visibility = View.VISIBLE

        focusActive = true
        handler.removeCallbacks(hideFocus)
        handler.postDelayed(hideFocus, 4000)
    }

    private fun adjustExposure(dy: Float) {
        val cam = camera ?: return
        val state = cam.cameraInfo.exposureState
        if (!state.isExposureCompensationSupported) return
        val range = state.exposureCompensationRange
        exposureIndexF = (exposureIndexF + dy / 25f)
            .coerceIn(range.lower.toFloat(), range.upper.toFloat())
        val idx = exposureIndexF.toInt()
        cam.cameraControl.setExposureCompensationIndex(idx)
        exposureText.text = "Brightness %+.1f".format(idx * state.exposureCompensationStep.toFloat())
        handler.removeCallbacks(hideFocus)
        handler.postDelayed(hideFocus, 4000)
    }

    private fun setupTouch() {
        val scaleDetector = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val cam = camera ?: return true
                    val state = cam.cameraInfo.zoomState.value ?: return true
                    val newRatio = (state.zoomRatio * detector.scaleFactor)
                        .coerceIn(state.minZoomRatio, state.maxZoomRatio)
                    cam.cameraControl.setZoomRatio(newRatio)
                    return true
                }
            })
        val gestureDetector = GestureDetector(this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    focusAt(e.x, e.y)
                    return true
                }

                override fun onScroll(
                    e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float
                ): Boolean {
                    if (focusActive && !scaleDetector.isInProgress) adjustExposure(distanceY)
                    return true
                }
            })
        previewView.setOnTouchListener { v, event ->
            scaleDetector.onTouchEvent(event)
            if (!scaleDetector.isInProgress) gestureDetector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP) v.performClick()
            true
        }
    }
}
