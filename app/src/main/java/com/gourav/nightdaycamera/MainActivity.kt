package com.gourav.nightdaycamera

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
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
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat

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
        focusRing.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setStroke(4, Color.YELLOW)
            setColor(Color.TRANSPARENT)
        }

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
        zoom1.setOnClickListener { setZoom(1f) }
        zoom2.setOnClickListener { setZoom(2f) }
        zoom5.setOnClickListener { setZoom(5f) }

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
        super.onDestroy()
    }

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
                camera = provider.bindToLifecycle(this, selector, preview, capture)
                camera?.cameraInfo?.zoomState?.observe(this) { state ->
                    val r = state.zoomRatio
                    zoomText.text = "%.1fx".format(r)
                    zoom1.setTextColor(if (r < 1.5f) Color.YELLOW else Color.WHITE)
                    zoom2.setTextColor(if (r >= 1.5f && r < 3.5f) Color.YELLOW else Color.WHITE)
                    zoom5.setTextColor(if (r >= 3.5f) Color.YELLOW else Color.WHITE)
                }
            } catch (e: Exception) {
                Toast.makeText(this, "Could not start camera: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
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
                    result.savedUri?.let { showThumbnail(it) }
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
