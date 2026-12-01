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
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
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
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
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
    private var autoOn = false
    private var lastAnalysis = 0L
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()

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
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private val hideFocus = Runnable {
        focusRing.visibility = View.GONE
        exposureText.visibility = View.GONE
        focusActive = false
    }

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
        val chip = Color.argb(45, 255, 255, 255)
        for (id in intArrayOf(
            R.id.presetAuto, R.id.presetFilm, R.id.presetVintage,
            R.id.presetTeal, R.id.presetMine, R.id.savePresetBtn
        )) {
            findViewById<View>(id).background = roundBg(chip, 40f)
        }
        findViewById<View>(R.id.doneBtn).background = roundBg(Color.parseColor("#FFD60A"), 40f)

        shutterSound.load(MediaActionSound.SHUTTER_CLICK)
        try {
            tone = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
        } catch (e: Exception) {
            tone = null
        }

        shutter.setOnClickListener { onShutterPressed() }
        flipBtn.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            startCamera()
        }
        flashBtn.setOnClickListener { cycleFlash() }
        timerBtn.setOnClickListener { cycleTimer() }
        gridBtn.setOnClickListener { toggleGrid() }
        dayBtn.setOnClickListener { selectMode(true) }
        nightBtn.setOnClickListener { selectMode(false) }
        thumbnail.setOnClickListener { openGallery() }
        autoBtn.setOnClickListener { toggleAuto() }
        zoom1.setOnClickListener { setZoom(1f) }
        zoom2.setOnClickListener { setZoom(2f) }
        zoom5.setOnClickListener { setZoom(5f) }

        setupGrading()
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
        tone?.release()
        shutterSound.release()
        ioExecutor.shutdown()
        analysisExecutor.shutdown()
        super.onDestroy()
    }

    // ---------- Color grading ----------

    private fun setupGrading() {
        gradeBtn.setOnClickListener {
            gradePanel.visibility =
                if (gradePanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        findViewById<View>(R.id.doneBtn).setOnClickListener { gradePanel.visibility = View.GONE }
        findViewById<View>(R.id.resetBtn).setOnClickListener { applyPreset(GradeState()) }
        findViewById<View>(R.id.presetAuto).setOnClickListener { applyPreset(GradeEngine.preset("Auto")) }
        findViewById<View>(R.id.presetFilm).setOnClickListener { applyPreset(GradeEngine.preset("Film")) }
        findViewById<View>(R.id.presetVintage).setOnClickListener { applyPreset(GradeEngine.preset("Vintage")) }
        findViewById<View>(R.id.presetTeal).setOnClickListener { applyPreset(GradeEngine.preset("Teal")) }

        val prefs = getSharedPreferences("grade", Context.MODE_PRIVATE)
        findViewById<View>(R.id.presetMine).setOnClickListener {
            val saved = prefs.getString("mine", null)?.let { GradeState.parse(it) }
            if (saved == null) {
                Toast.makeText(this, "No saved preset yet", Toast.LENGTH_SHORT).show()
            } else {
                applyPreset(saved)
            }
        }
        findViewById<View>(R.id.savePresetBtn).setOnClickListener {
            prefs.edit().putString("mine", grade.serialize()).apply()
            Toast.makeText(this, "Preset saved", Toast.LENGTH_SHORT).show()
        }

        wheelSh.onChange = {
            grade.shX = wheelSh.valueX
            grade.shY = wheelSh.valueY
            onGradeChanged()
        }
        wheelMi.onChange = {
            grade.miX = wheelMi.valueX
            grade.miY = wheelMi.valueY
            onGradeChanged()
        }
        wheelHi.onChange = {
            grade.hiX = wheelHi.valueX
            grade.hiY = wheelHi.valueY
            onGradeChanged()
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
                    onGradeChanged()
                }
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun applyPreset(p: GradeState) {
        grade.copyFrom(p)
        syncUi()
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

    private fun applyGradePreview() {
        val tv = findTextureView(previewView) ?: return
        if (GradeEngine.isNeutral(grade)) {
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

    private fun gradeSavedPhoto(uri: Uri, filter: ColorMatrixColorFilter) {
        ioExecutor.execute {
            try {
                val rotation = readRotation(uri)
                val bmp = contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it)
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
                paint.colorFilter = filter
                Canvas(out).drawBitmap(bmp, mat, paint)
                bmp.recycle()
                contentResolver.openOutputStream(uri, "wt")?.use {
                    out.compress(Bitmap.CompressFormat.JPEG, 95, it)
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
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setFlashMode(flashMode)
                .build()
            imageCapture = capture
            exposureIndexF = 0f
            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            try {
                provider.unbindAll()
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analysisExecutor) { image -> analyzeFrame(image) }
                camera = provider.bindToLifecycle(this, selector, preview, capture, analysis)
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
        if (autoOn) {
            flashMode = ImageCapture.FLASH_MODE_AUTO
            imageCapture?.flashMode = flashMode
            flashBtn.text = "Flash: Auto"
            Toast.makeText(this, "Auto is on", Toast.LENGTH_SHORT).show()
        } else {
            camera?.cameraControl?.setExposureCompensationIndex(0)
            exposureIndexF = 0f
            applyPreset(GradeState())
        }
    }

    private fun analyzeFrame(image: ImageProxy) {
        try {
            val now = System.currentTimeMillis()
            if (!autoOn || now - lastAnalysis < 700) return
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
            val variance = sumSq.toFloat() / n - mean * mean
            val std = Math.sqrt(variance.coerceAtLeast(0f).toDouble()).toFloat()
            runOnUiThread { applyAuto(mean, std) }
        } finally {
            image.close()
        }
    }

    private fun applyAuto(mean: Float, std: Float) {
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
        val g = GradeState()
        g.contrast = if (std < 45f) 0.25f else if (std < 60f) 0.12f else 0f
        g.colors = 0.12f
        if (Math.abs(g.contrast - grade.contrast) > 0.01f || Math.abs(g.colors - grade.colors) > 0.01f) {
            applyPreset(g)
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

    private fun takePhoto() {
        val capture = imageCapture ?: return
        shutterSound.play(MediaActionSound.SHUTTER_CLICK)
        playCaptureEffect()
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "NDC_${System.currentTimeMillis()}")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/NightDayCamera")
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).build()

        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    val uri = result.savedUri ?: return
                    showThumbnail(uri)
                    if (!GradeEngine.isNeutral(grade)) {
                        gradeSavedPhoto(uri, GradeEngine.filter(grade))
                    }
                }

                override fun onError(e: ImageCaptureException) {
                    Toast.makeText(this@MainActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        )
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
