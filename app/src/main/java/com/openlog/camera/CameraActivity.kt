package com.openlog.camera

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CameraActivity : AppCompatActivity() {

    private val TAG = "CameraActivity"

    private lateinit var textureView: AutoFitTextureView
    private lateinit var matteView: CinematicMatteView
    private lateinit var tvRecTimer: TextView
    private lateinit var tvTelemetry: TextView
    private lateinit var tvDiagnostics: TextView

    // Top Bar Cinema Selectors
    private lateinit var btnResolution: Button
    private lateinit var btnAspect: Button
    private lateinit var btnFps: Button
    private lateinit var btnGamut: Button
    private lateinit var btnCurve: Button
    private lateinit var btnBitrate: Button
    private lateinit var btnCodec: Button
    private lateinit var btnNoiseReduction: Button

    // Bottom Bar Buttons
    private lateinit var btnViewLog: Button
    private lateinit var btnExp: Button
    private lateinit var btnWb: Button
    private lateinit var btnFocus: Button
    private lateinit var btnAeLock: Button
    private lateinit var btnAwbLock: Button
    private lateinit var btnRecord: Button

    // Interactive Parameter Panel
    private lateinit var panelParameter: LinearLayout
    private lateinit var tvParamTitle: TextView
    private lateinit var btnParamLock: Button
    private lateinit var btnParamAuto: Button
    private lateinit var btnParamClose: Button
    private lateinit var layoutSlider1: LinearLayout
    private lateinit var tvSlider1Label: TextView
    private lateinit var seekBar1: SeekBar
    private lateinit var tvSlider1Value: TextView
    private lateinit var layoutSlider2: LinearLayout
    private lateinit var tvSlider2Label: TextView
    private lateinit var seekBar2: SeekBar
    private lateinit var tvSlider2Value: TextView

    // Engine, GPU Pipeline & State
    private var cameraEngine: CameraEngine? = null
    private var videoEncoder: LogVideoEncoder? = null
    private var gpuPipeline: ZeroCopyGpuPipeline? = null
    private var activeRecordingFile: File? = null
    private var renderThread: HandlerThread? = null
    private var renderHandler: Handler? = null
    private lateinit var prefsRepo: CameraPreferencesRepository

    private var sensorStreamSize = Size(3840, 2160)
    private var isRecording = false
    private var isLogViewfinder = true
    private var recordingSeconds = 0
    private var orientationListener: OrientationEventListener? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val timerRunnable = object : Runnable {
        override fun run() {
            if (isRecording) {
                recordingSeconds++
                val hrs = recordingSeconds / 3600
                val mins = (recordingSeconds % 3600) / 60
                val secs = recordingSeconds % 60
                tvRecTimer.text = String.format(Locale.US, "REC %02d:%02d:%02d", hrs, mins, secs)
                mainHandler.postDelayed(this, 1000)
            }
        }
    }

    private enum class ActiveParamPanel { NONE, EXP, WB, FOCUS }
    private var currentPanel = ActiveParamPanel.NONE

    private val PERMISSION_REQUEST_CODE = 2001

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_camera)

        prefsRepo = CameraPreferencesRepository(this)
        bindViews()
        setupListeners()
        setupOrientationListener()

        if (checkPermissions()) {
            initCamera()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
                PERMISSION_REQUEST_CODE
            )
        }
    }

    private fun bindViews() {
        textureView = findViewById(R.id.textureView)
        matteView = findViewById(R.id.matteView)
        tvRecTimer = findViewById(R.id.tvRecTimer)
        tvTelemetry = findViewById(R.id.tvTelemetry)
        tvDiagnostics = findViewById(R.id.tvDiagnostics)

        btnResolution = findViewById(R.id.btnResolution)
        btnAspect = findViewById(R.id.btnAspect)
        btnFps = findViewById(R.id.btnFps)
        btnGamut = findViewById(R.id.btnGamut)
        btnCurve = findViewById(R.id.btnCurve)
        btnBitrate = findViewById(R.id.btnBitrate)
        btnCodec = findViewById(R.id.btnCodec)
        btnNoiseReduction = findViewById(R.id.btnNoiseReduction)

        btnViewLog = findViewById(R.id.btnViewLog)
        btnExp = findViewById(R.id.btnExp)
        btnWb = findViewById(R.id.btnWb)
        btnFocus = findViewById(R.id.btnFocus)
        btnAeLock = findViewById(R.id.btnAeLock)
        btnAwbLock = findViewById(R.id.btnAwbLock)
        btnRecord = findViewById(R.id.btnRecord)

        panelParameter = findViewById(R.id.panelParameter)
        tvParamTitle = findViewById(R.id.tvParamTitle)
        btnParamLock = findViewById(R.id.btnParamLock)
        btnParamAuto = findViewById(R.id.btnParamAuto)
        btnParamClose = findViewById(R.id.btnParamClose)
        layoutSlider1 = findViewById(R.id.layoutSlider1)
        tvSlider1Label = findViewById(R.id.tvSlider1Label)
        seekBar1 = findViewById(R.id.seekBar1)
        tvSlider1Value = findViewById(R.id.tvSlider1Value)
        layoutSlider2 = findViewById(R.id.layoutSlider2)
        tvSlider2Label = findViewById(R.id.tvSlider2Label)
        seekBar2 = findViewById(R.id.seekBar2)
        tvSlider2Value = findViewById(R.id.tvSlider2Value)
    }

    private fun checkPermissions(): Boolean {
        val cam = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val aud = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        return cam && aud
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                initCamera()
            } else {
                Toast.makeText(this, "Camera & Audio permissions required for LOG recording", Toast.LENGTH_LONG).show()
                tvDiagnostics.text = "Error: Permissions not granted"
            }
        }
    }

    private fun initCamera() {
        cameraEngine = CameraEngine(
            context = this,
            onTelemetryUpdate = { tele ->
                runOnUiThread { tvTelemetry.text = tele }
            },
            onError = { err ->
                runOnUiThread {
                    tvDiagnostics.text = "Engine: $err"
                }
            }
        ).apply {
            prefsRepo.loadConfiguration(config)
            this@CameraActivity.isLogViewfinder = prefsRepo.isLogViewfinder()
            start()
        }

        runOnUiThread {
            refreshButtonLabels()
        }

        if (textureView.isAvailable) {
            startCameraPreview()
        } else {
            textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
                    startCameraPreview()
                }
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                    configureTransform(width, height)
                    renderHandler?.post {
                        gpuPipeline?.updateDisplayDimensions(width, height)
                    }
                }
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                    stopPipeline()
                    return true
                }
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
        }
    }

    private fun startCameraPreview() {
        val surfaceTexture = textureView.surfaceTexture ?: return
        val engine = cameraEngine ?: return
        val config = engine.config

        // Default to full 4K UHD sensor stream matching MotionCam (3840x2160)
        val optimalSize = engine.getOptimalSensorSize(config.resolution)
        sensorStreamSize = optimalSize

        updateTextureViewAspect()

        // Start high-performance GPU render thread
        renderThread?.quitSafely()
        renderThread = HandlerThread("GpuRenderThread").also { it.start() }
        val handler = Handler(renderThread!!.looper)
        renderHandler = handler

        val displaySurface = Surface(surfaceTexture)
        val dispW = if (textureView.width > 0) textureView.width else 1920
        val dispH = if (textureView.height > 0) textureView.height else 1080

        handler.post {
            try {
                val pipeline = ZeroCopyGpuPipeline(
                    sensorWidth = optimalSize.width,
                    sensorHeight = optimalSize.height,
                    transferFunction = config.transferFunction,
                    colorSpace = config.colorSpace
                ).apply {
                    isLogViewfinder = this@CameraActivity.isLogViewfinder
                    initEgl(displaySurface, dispW, dispH, optimalSize.width, optimalSize.height)
                }
                gpuPipeline = pipeline

                val camInputSurface = pipeline.cameraInputSurface ?: return@post
                val camST = pipeline.cameraSurfaceTexture ?: return@post

                camST.setOnFrameAvailableListener({
                    handler.post {
                        try {
                            pipeline.drawFrame(System.nanoTime())
                        } catch (e: Exception) {
                            Log.e(TAG, "Frame render error", e)
                        }
                    }
                }, handler)

                // Single Camera2 stream connection - 0% risk of MediaTek Error 3
                engine.openCamera(camInputSurface) {
                    runOnUiThread {
                        tvDiagnostics.text = "Status: Live 4K Log (${optimalSize.width}x${optimalSize.height})"
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "GPU Pipeline init error", e)
                runOnUiThread {
                    tvDiagnostics.text = "GPU Init Error: ${e.message}"
                }
            }
        }
    }

    private fun stopPipeline() {
        renderHandler?.post {
            gpuPipeline?.release()
            gpuPipeline = null
        }
        renderThread?.quitSafely()
        renderThread = null
        renderHandler = null
    }

    private fun updateTextureViewAspect() {
        val rotation = windowManager.defaultDisplay.rotation
        val isPortrait = (rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180)
        matteView.isPortrait = isPortrait

        if (isPortrait) {
            textureView.setAspectRatio(sensorStreamSize.height, sensorStreamSize.width)
        } else {
            textureView.setAspectRatio(sensorStreamSize.width, sensorStreamSize.height)
        }
        textureView.post {
            configureTransform(textureView.width, textureView.height)
        }
    }

    /**
     * Configures the TextureView transform matrix using MotionCam's exact setPolyToPoly algorithm,
     * fully supporting Landscape Left, Landscape Right, and upright Portrait.
     */
    private fun configureTransform(viewWidth: Int, viewHeight: Int) {
        if (viewWidth == 0 || viewHeight == 0) return
        val rotation = windowManager.defaultDisplay.rotation
        val matrix = Matrix()
        val fW = viewWidth.toFloat()
        val fH = viewHeight.toFloat()

        when (rotation) {
            Surface.ROTATION_90 -> {
                val src = floatArrayOf(0f, 0f, fW, 0f, 0f, fH, fW, fH)
                val dst = floatArrayOf(0f, fH, 0f, 0f, fW, fH, fW, 0f)
                matrix.setPolyToPoly(src, 0, dst, 0, 4)
            }
            Surface.ROTATION_270 -> {
                val src = floatArrayOf(0f, 0f, fW, 0f, 0f, fH, fW, fH)
                val dst = floatArrayOf(fW, 0f, fW, fH, 0f, 0f, 0f, fH)
                matrix.setPolyToPoly(src, 0, dst, 0, 4)
            }
            Surface.ROTATION_180 -> {
                matrix.postRotate(180f, fW / 2f, fH / 2f)
            }
            Surface.ROTATION_0 -> {
                // Portrait mode: sensor buffer is 16:9 landscape; rotate 90 deg and scale to fill
                matrix.postRotate(90f, fW / 2f, fH / 2f)
                if (fW > 0) {
                    val scale = fH / fW
                    matrix.postScale(1f / scale, scale, fW / 2f, fH / 2f)
                }
            }
        }
        textureView.setTransform(matrix)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        updateTextureViewAspect()
    }

    private fun refreshButtonLabels() {
        val config = cameraEngine?.config ?: return
        btnResolution.text = config.resolution.shortName
        btnAspect.text = config.aspectRatio.shortName
        btnFps.text = config.frameRate.shortName
        btnGamut.text = "GAMUT: ${config.colorSpace.shortName}"
        btnCurve.text = "CURVE: ${config.transferFunction.shortName}"
        btnBitrate.text = config.bitrate.shortName
        btnCodec.text = config.codecFormat.shortName
        btnNoiseReduction.text = config.noiseReduction.shortName
        btnViewLog.text = if (isLogViewfinder) "VIEW: LOG" else "VIEW: 709"
        btnViewLog.setTextColor(ContextCompat.getColor(this, if (isLogViewfinder) R.color.cinema_gold else R.color.white))
        matteView.targetRatio = config.aspectRatio.ratio
    }

    private fun setupListeners() {
        // --- TOP BAR SELECTORS ---

        // 1. Resolution Selector Dialog
        btnResolution.setOnClickListener {
            val config = cameraEngine?.config ?: return@setOnClickListener
            val options = VideoResolution.values().map { it.displayName }.toTypedArray()
            val currentIdx = VideoResolution.values().indexOf(config.resolution)

            AlertDialog.Builder(this)
                .setTitle("Select Resolution")
                .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                    config.resolution = VideoResolution.values()[which]
                    btnResolution.text = config.resolution.shortName
                    prefsRepo.saveConfiguration(config, isLogViewfinder)
                    dialog.dismiss()
                    Toast.makeText(this, "Resolution: ${config.resolution.displayName}", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        // 2. Cinema Aspect Ratio Selector Dialog
        btnAspect.setOnClickListener {
            val config = cameraEngine?.config ?: return@setOnClickListener
            val options = CinemaAspectRatio.values().map { it.displayName }.toTypedArray()
            val currentIdx = CinemaAspectRatio.values().indexOf(config.aspectRatio)

            AlertDialog.Builder(this)
                .setTitle("Select Cinema Aspect Ratio")
                .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                    val chosen = CinemaAspectRatio.values()[which]
                    config.aspectRatio = chosen
                    btnAspect.text = chosen.shortName
                    matteView.targetRatio = chosen.ratio
                    prefsRepo.saveConfiguration(config, isLogViewfinder)
                    dialog.dismiss()
                    Toast.makeText(this, "Aspect Ratio: ${chosen.displayName}", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        // 3. Frame Rate Selector Dialog
        btnFps.setOnClickListener {
            val config = cameraEngine?.config ?: return@setOnClickListener
            val options = VideoFrameRate.values().map { it.displayName }.toTypedArray()
            val currentIdx = VideoFrameRate.values().indexOf(config.frameRate)

            AlertDialog.Builder(this)
                .setTitle("Select Frame Rate (FPS)")
                .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                    config.frameRate = VideoFrameRate.values()[which]
                    btnFps.text = config.frameRate.shortName
                    cameraEngine?.refreshStream()
                    prefsRepo.saveConfiguration(config, isLogViewfinder)
                    dialog.dismiss()
                    Toast.makeText(this, "Frame Rate: ${config.frameRate.displayName}", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        // 4. Color Space / Gamut Selector Dialog
        btnGamut.setOnClickListener {
            val config = cameraEngine?.config ?: return@setOnClickListener
            val options = ColorSpaceGamut.values().map { it.displayName }.toTypedArray()
            val currentIdx = ColorSpaceGamut.values().indexOf(config.colorSpace)

            AlertDialog.Builder(this)
                .setTitle("Select Color Space / Gamut")
                .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                    config.colorSpace = ColorSpaceGamut.values()[which]
                    btnGamut.text = "GAMUT: ${config.colorSpace.shortName}"
                    cameraEngine?.refreshStream()
                    renderHandler?.post {
                        gpuPipeline?.updateProfile(config.transferFunction, config.colorSpace)
                    }
                    prefsRepo.saveConfiguration(config, isLogViewfinder)
                    dialog.dismiss()
                    Toast.makeText(this, "Color Space: ${config.colorSpace.displayName}", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        // 5. Transfer Function / Log Curve Selector Dialog
        btnCurve.setOnClickListener {
            val config = cameraEngine?.config ?: return@setOnClickListener
            val options = TransferFunction.values().map { it.displayName }.toTypedArray()
            val currentIdx = TransferFunction.values().indexOf(config.transferFunction)

            AlertDialog.Builder(this)
                .setTitle("Select Transfer Curve (Log)")
                .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                    config.transferFunction = TransferFunction.values()[which]
                    btnCurve.text = "CURVE: ${config.transferFunction.shortName}"
                    cameraEngine?.refreshStream()
                    renderHandler?.post {
                        gpuPipeline?.updateProfile(config.transferFunction, config.colorSpace)
                    }
                    prefsRepo.saveConfiguration(config, isLogViewfinder)
                    dialog.dismiss()
                    Toast.makeText(this, "Transfer Curve: ${config.transferFunction.displayName}", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        // 6. Bitrate Selector Dialog
        btnBitrate.setOnClickListener {
            val config = cameraEngine?.config ?: return@setOnClickListener
            val options = VideoBitrate.values().map { it.displayName }.toTypedArray()
            val currentIdx = VideoBitrate.values().indexOf(config.bitrate)

            AlertDialog.Builder(this)
                .setTitle("Select Target Bitrate")
                .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                    config.bitrate = VideoBitrate.values()[which]
                    btnBitrate.text = config.bitrate.shortName
                    prefsRepo.saveConfiguration(config, isLogViewfinder)
                    dialog.dismiss()
                    Toast.makeText(this, "Bitrate: ${config.bitrate.displayName}", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        // 7. Codec Format Selector Dialog
        btnCodec.setOnClickListener {
            val config = cameraEngine?.config ?: return@setOnClickListener
            val options = VideoCodecFormat.values().map { it.displayName }.toTypedArray()
            val currentIdx = VideoCodecFormat.values().indexOf(config.codecFormat)

            AlertDialog.Builder(this)
                .setTitle("Select Video Codec")
                .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                    config.codecFormat = VideoCodecFormat.values()[which]
                    btnCodec.text = config.codecFormat.shortName
                    prefsRepo.saveConfiguration(config, isLogViewfinder)
                    dialog.dismiss()
                    Toast.makeText(this, "Codec: ${config.codecFormat.displayName}", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        // 8. Noise Reduction / Grain Mode Selector Dialog
        btnNoiseReduction.setOnClickListener {
            val config = cameraEngine?.config ?: return@setOnClickListener
            val options = CinemaNoiseReduction.values().map { it.displayName }.toTypedArray()
            val currentIdx = CinemaNoiseReduction.values().indexOf(config.noiseReduction)

            AlertDialog.Builder(this)
                .setTitle("Select Noise Reduction / Grain Mode")
                .setSingleChoiceItems(options, currentIdx) { dialog, which ->
                    config.noiseReduction = CinemaNoiseReduction.values()[which]
                    btnNoiseReduction.text = config.noiseReduction.shortName
                    cameraEngine?.refreshStream()
                    prefsRepo.saveConfiguration(config, isLogViewfinder)
                    dialog.dismiss()
                    Toast.makeText(this, "Noise Reduction: ${config.noiseReduction.displayName}", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        // --- BOTTOM BAR CONTROLS ---

        btnViewLog.setOnClickListener {
            isLogViewfinder = !isLogViewfinder
            btnViewLog.text = if (isLogViewfinder) "VIEW: LOG" else "VIEW: 709"
            btnViewLog.setTextColor(ContextCompat.getColor(this, if (isLogViewfinder) R.color.cinema_gold else R.color.white))
            renderHandler?.post {
                gpuPipeline?.isLogViewfinder = isLogViewfinder
            }
            cameraEngine?.let { engine ->
                prefsRepo.saveConfiguration(engine.config, isLogViewfinder)
            }
            Toast.makeText(this, if (isLogViewfinder) "Viewfinder: Flat LOG Preview" else "Viewfinder: Rec.709 Preview", Toast.LENGTH_SHORT).show()
        }

        btnExp.setOnClickListener { togglePanel(ActiveParamPanel.EXP) }
        btnWb.setOnClickListener { togglePanel(ActiveParamPanel.WB) }
        btnFocus.setOnClickListener { togglePanel(ActiveParamPanel.FOCUS) }

        // Live AE Lock Toggle
        btnAeLock.setOnClickListener {
            val engine = cameraEngine ?: return@setOnClickListener
            val newLocked = !engine.isAeLocked
            engine.setAeLock(newLocked)
            updateAeLockUi(newLocked)
            Toast.makeText(this, if (newLocked) "Exposure Locked" else "Exposure Unlocked (Auto)", Toast.LENGTH_SHORT).show()
        }

        // Live AWB Lock Toggle
        btnAwbLock.setOnClickListener {
            val engine = cameraEngine ?: return@setOnClickListener
            val newLocked = !engine.isAwbLocked
            engine.setAwbLock(newLocked)
            updateAwbLockUi(newLocked)
            Toast.makeText(this, if (newLocked) "White Balance Locked" else "White Balance Unlocked (Auto)", Toast.LENGTH_SHORT).show()
        }

        btnParamClose.setOnClickListener { hideParameterPanel() }

        btnRecord.setOnClickListener {
            if (!isRecording) {
                startRecording()
            } else {
                stopRecording()
            }
        }
    }

    private fun updateAeLockUi(isLocked: Boolean) {
        btnAeLock.text = if (isLocked) "AE: LOCKED" else "AE: UNLOCKED"
        btnAeLock.setTextColor(ContextCompat.getColor(this, if (isLocked) R.color.cinema_gold else R.color.white))
        btnAeLock.backgroundTintList = ContextCompat.getColorStateList(this, if (isLocked) R.color.cinema_gold_dark else R.color.panel_bg)
        if (currentPanel == ActiveParamPanel.EXP) {
            btnParamLock.text = if (isLocked) "AE-L: ON" else "AE-L: OFF"
            btnParamLock.setTextColor(ContextCompat.getColor(this, if (isLocked) R.color.cinema_gold else R.color.white))
        }
    }

    private fun updateAwbLockUi(isLocked: Boolean) {
        btnAwbLock.text = if (isLocked) "AWB: LOCKED" else "AWB: UNLOCKED"
        btnAwbLock.setTextColor(ContextCompat.getColor(this, if (isLocked) R.color.cinema_gold else R.color.white))
        btnAwbLock.backgroundTintList = ContextCompat.getColorStateList(this, if (isLocked) R.color.cinema_gold_dark else R.color.panel_bg)
        if (currentPanel == ActiveParamPanel.WB) {
            btnParamLock.text = if (isLocked) "AWB-L: ON" else "AWB-L: OFF"
            btnParamLock.setTextColor(ContextCompat.getColor(this, if (isLocked) R.color.cinema_gold else R.color.white))
        }
    }

    private fun togglePanel(panel: ActiveParamPanel) {
        if (currentPanel == panel) {
            hideParameterPanel()
            return
        }
        currentPanel = panel
        panelParameter.visibility = View.VISIBLE

        when (panel) {
            ActiveParamPanel.EXP -> setupExpPanel()
            ActiveParamPanel.WB -> setupWbPanel()
            ActiveParamPanel.FOCUS -> setupFocusPanel()
            ActiveParamPanel.NONE -> hideParameterPanel()
        }
    }

    private fun hideParameterPanel() {
        currentPanel = ActiveParamPanel.NONE
        panelParameter.visibility = View.GONE
    }

    // --- PARAMETER PANELS WITH DEDICATED LOCK BUTTONS ---

    private fun setupExpPanel() {
        val config = cameraEngine?.config ?: return
        val engine = cameraEngine ?: return
        tvParamTitle.text = "EXPOSURE (SHUTTER & ISO)"
        updateExpAutoUi(config.shutter.isAuto && config.iso.isAuto)

        // Lock button inside panel
        btnParamLock.visibility = View.VISIBLE
        btnParamLock.text = if (engine.isAeLocked) "AE-L: ON" else "AE-L: OFF"
        btnParamLock.setTextColor(ContextCompat.getColor(this, if (engine.isAeLocked) R.color.cinema_gold else R.color.white))
        btnParamLock.setOnClickListener {
            val newLocked = !engine.isAeLocked
            engine.setAeLock(newLocked)
            updateAeLockUi(newLocked)
        }

        btnParamAuto.setOnClickListener {
            val wasAuto = config.shutter.isAuto
            val newAuto = !wasAuto
            config.shutter = config.shutter.copy(isAuto = newAuto)
            config.iso = config.iso.copy(isAuto = newAuto)
            updateExpAutoUi(newAuto)
            cameraEngine?.refreshStream()
        }

        layoutSlider1.visibility = View.VISIBLE
        tvSlider1Label.text = "SHUTTER"
        val shutterSteps = intArrayOf(24, 25, 30, 48, 50, 60, 100, 120, 250, 500, 1000)
        seekBar1.max = shutterSteps.size - 1
        val initialShutterIdx = shutterSteps.indexOf(config.shutter.denominator).coerceAtLeast(3)
        seekBar1.progress = initialShutterIdx
        tvSlider1Value.text = "1/${shutterSteps[initialShutterIdx]}s"

        seekBar1.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val denom = shutterSteps[progress]
                tvSlider1Value.text = "1/${denom}s"
                if (fromUser) {
                    config.shutter = ShutterSpeed(numerator = 1, denominator = denom, isAuto = false)
                    config.iso = config.iso.copy(isAuto = false)
                    updateExpAutoUi(false)
                    cameraEngine?.refreshStream()
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        layoutSlider2.visibility = View.VISIBLE
        tvSlider2Label.text = "ISO"
        val isoSteps = intArrayOf(100, 200, 400, 800, 1600, 3200, 6400)
        seekBar2.max = isoSteps.size - 1
        val initialIsoIdx = isoSteps.indexOf(config.iso.value).coerceAtLeast(0)
        seekBar2.progress = initialIsoIdx
        tvSlider2Value.text = "ISO ${isoSteps[initialIsoIdx]}"

        seekBar2.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val isoVal = isoSteps[progress]
                tvSlider2Value.text = "ISO $isoVal"
                if (fromUser) {
                    config.iso = IsoSetting(value = isoVal, isAuto = false)
                    config.shutter = config.shutter.copy(isAuto = false)
                    updateExpAutoUi(false)
                    cameraEngine?.refreshStream()
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun updateExpAutoUi(isAuto: Boolean) {
        btnParamAuto.text = if (isAuto) "AUTO: ON" else "AUTO: OFF"
        btnParamAuto.backgroundTintList = ContextCompat.getColorStateList(this, if (isAuto) R.color.cinema_cyan else R.color.panel_border)
        btnParamAuto.setTextColor(ContextCompat.getColor(this, if (isAuto) R.color.black else R.color.cinema_gold))
        layoutSlider1.alpha = if (isAuto) 0.45f else 1.0f
        layoutSlider2.alpha = if (isAuto) 0.45f else 1.0f
    }

    private fun setupWbPanel() {
        val config = cameraEngine?.config ?: return
        val engine = cameraEngine ?: return
        tvParamTitle.text = "WHITE BALANCE & TINT"
        updateWbAutoUi(config.whiteBalance.isAuto)

        // Lock button inside panel
        btnParamLock.visibility = View.VISIBLE
        btnParamLock.text = if (engine.isAwbLocked) "AWB-L: ON" else "AWB-L: OFF"
        btnParamLock.setTextColor(ContextCompat.getColor(this, if (engine.isAwbLocked) R.color.cinema_gold else R.color.white))
        btnParamLock.setOnClickListener {
            val newLocked = !engine.isAwbLocked
            engine.setAwbLock(newLocked)
            updateAwbLockUi(newLocked)
        }

        btnParamAuto.setOnClickListener {
            val wasAuto = config.whiteBalance.isAuto
            val newAuto = !wasAuto
            config.whiteBalance = config.whiteBalance.copy(isAuto = newAuto)
            updateWbAutoUi(newAuto)
            cameraEngine?.refreshStream()
        }

        layoutSlider1.visibility = View.VISIBLE
        tvSlider1Label.text = "KELVIN"
        seekBar1.max = 60
        seekBar1.progress = ((config.whiteBalance.kelvin - 2500) / 100).coerceIn(0, 60)
        tvSlider1Value.text = "${config.whiteBalance.kelvin}K"

        seekBar1.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val kelvin = 2500 + progress * 100
                tvSlider1Value.text = "${kelvin}K"
                if (fromUser) {
                    config.whiteBalance = config.whiteBalance.copy(kelvin = kelvin, isAuto = false)
                    updateWbAutoUi(false)
                    cameraEngine?.refreshStream()
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        layoutSlider2.visibility = View.VISIBLE
        tvSlider2Label.text = "TINT"
        seekBar2.max = 100
        seekBar2.progress = config.whiteBalance.tint + 50
        tvSlider2Value.text = if (config.whiteBalance.tint >= 0) "+${config.whiteBalance.tint}" else "${config.whiteBalance.tint}"

        seekBar2.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val tint = progress - 50
                tvSlider2Value.text = if (tint >= 0) "+$tint" else "$tint"
                if (fromUser) {
                    config.whiteBalance = config.whiteBalance.copy(tint = tint, isAuto = false)
                    updateWbAutoUi(false)
                    cameraEngine?.refreshStream()
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun updateWbAutoUi(isAuto: Boolean) {
        btnParamAuto.text = if (isAuto) "AWB: ON" else "AWB: OFF"
        btnParamAuto.backgroundTintList = ContextCompat.getColorStateList(this, if (isAuto) R.color.cinema_cyan else R.color.panel_border)
        btnParamAuto.setTextColor(ContextCompat.getColor(this, if (isAuto) R.color.black else R.color.cinema_gold))
        layoutSlider1.alpha = if (isAuto) 0.45f else 1.0f
        layoutSlider2.alpha = if (isAuto) 0.45f else 1.0f
    }

    private fun setupFocusPanel() {
        val config = cameraEngine?.config ?: return
        tvParamTitle.text = "FOCUS CONTROL"
        updateFocusAutoUi(config.focus.isAuto)

        btnParamLock.visibility = View.GONE

        btnParamAuto.setOnClickListener {
            val wasAuto = config.focus.isAuto
            val newAuto = !wasAuto
            config.focus = config.focus.copy(isAuto = newAuto)
            updateFocusAutoUi(newAuto)
            cameraEngine?.refreshStream()
        }

        layoutSlider1.visibility = View.VISIBLE
        layoutSlider2.visibility = View.GONE
        tvSlider1Label.text = "DISTANCE"
        seekBar1.max = 100
        seekBar1.progress = (config.focus.distanceDiopters * 10).toInt().coerceIn(0, 100)
        tvSlider1Value.text = if (config.focus.distanceDiopters <= 0.1f) "∞ (Inf)" else String.format(Locale.US, "%.1f dpt", config.focus.distanceDiopters)

        seekBar1.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val dist = progress / 10.0f
                tvSlider1Value.text = if (dist <= 0.1f) "∞ (Inf)" else String.format(Locale.US, "%.1f dpt", dist)
                if (fromUser) {
                    config.focus = FocusSetting(distanceDiopters = dist, isAuto = false)
                    updateFocusAutoUi(false)
                    cameraEngine?.refreshStream()
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun updateFocusAutoUi(isAuto: Boolean) {
        btnParamAuto.text = if (isAuto) "AF-C: ON" else "AF-C: OFF"
        btnParamAuto.backgroundTintList = ContextCompat.getColorStateList(this, if (isAuto) R.color.cinema_cyan else R.color.panel_border)
        btnParamAuto.setTextColor(ContextCompat.getColor(this, if (isAuto) R.color.black else R.color.cinema_gold))
        layoutSlider1.alpha = if (isAuto) 0.45f else 1.0f
    }

    // --- TRUE 10-BIT 4K CINEMA LOG RECORDING ---

    private fun startRecording() {
        val config = cameraEngine?.config ?: return
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

        val safeGamut = config.colorSpace.shortName.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val safeCurve = config.transferFunction.shortName.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val safeAspect = config.aspectRatio.shortName.replace(":", "x").replace(Regex("[^a-zA-Z0-9_.-]"), "_")
        val fileName = "OPENLOG_${safeGamut}_${safeCurve}_${safeAspect}_$timeStamp.mp4"

        val storageDir = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir
        if (!storageDir.exists()) {
            storageDir.mkdirs()
        }
        val outputFile = File(storageDir, fileName)
        activeRecordingFile = outputFile

        try {
            val effectiveSize = config.getEffectiveRecordingSize()
            val is10Bit = config.codecFormat == VideoCodecFormat.HEVC_10BIT

            val rotation = windowManager.defaultDisplay.rotation
            val displayRotationDeg = when (rotation) {
                Surface.ROTATION_0 -> 0
                Surface.ROTATION_90 -> 90
                Surface.ROTATION_180 -> 180
                Surface.ROTATION_270 -> 270
                else -> 0
            }
            // Invert display rotation to align upright with MotionCam Pro baseline
            val encoderRotation = (360 - displayRotationDeg) % 360

            // Optical 1:1 sensor crop scales (prevents aspect squishing and matches optical FOV)
            val optimalW = sensorStreamSize.width.toFloat()
            val optimalH = sensorStreamSize.height.toFloat()
            val cropScaleX = (effectiveSize.width.toFloat() / optimalW).coerceAtMost(1.0f)
            val cropScaleY = (effectiveSize.height.toFloat() / optimalH).coerceAtMost(1.0f)

            // Always 0 for MediaMuxer because GPU renders pixels physically upright
            val orientationHint = 0

            // 1. Prepare 10-Bit Hardware HEVC Video Encoder matching target 4K UHD
            val encoder = LogVideoEncoder(
                width = effectiveSize.width,
                height = effectiveSize.height,
                frameRate = config.frameRate.fps,
                bitRate = config.bitrate.bps,
                is10BitRequested = is10Bit
            ).apply {
                prepareEncoder(outputFile, orientationHint)
                startDraining()
            }
            videoEncoder = encoder
            val actualDepth = if (encoder.is10BitActive) "10-BIT" else "8-BIT"
            tvDiagnostics.text = "Recording $actualDepth HEVC (${config.aspectRatio.shortName})"
            Toast.makeText(this, "REC: $actualDepth HEVC (${config.aspectRatio.shortName})", Toast.LENGTH_SHORT).show()

            val encoderInputSurface = encoder.inputSurface ?: throw IllegalStateException("Encoder input surface null")

            // 2. Attach MediaCodec input surface to GPU Blit Pipeline with upright rotation & cinema crop
            renderHandler?.post {
                gpuPipeline?.startRecording(
                    encoderInputSurface,
                    effectiveSize.width,
                    effectiveSize.height,
                    rotationDegrees = encoderRotation,
                    cropScaleX = cropScaleX,
                    cropScaleY = cropScaleY
                )
            }

            isRecording = true
            recordingSeconds = 0
            tvRecTimer.setTextColor(ContextCompat.getColor(this, R.color.cinema_red))
            tvRecTimer.text = "REC 00:00:00"
            mainHandler.post(timerRunnable)

            btnRecord.text = "■ STOP"
            btnRecord.backgroundTintList = ContextCompat.getColorStateList(this, R.color.cinema_red_dark)
            Toast.makeText(this, "Recording ${config.colorSpace.displayName} / ${config.transferFunction.displayName}", Toast.LENGTH_SHORT).show()
            tvDiagnostics.text = "Recording: ${outputFile.name}"
        } catch (e: Exception) {
            Log.e(TAG, "Recording start error", e)
            Toast.makeText(this, "Recording error: ${e.message}", Toast.LENGTH_LONG).show()
            tvDiagnostics.text = "Record Error: ${e.message}"
        }
    }

    private fun stopRecording() {
        isRecording = false
        mainHandler.removeCallbacks(timerRunnable)
        tvRecTimer.setTextColor(ContextCompat.getColor(this, R.color.gray_text))
        tvRecTimer.text = "STANDBY"

        btnRecord.text = "● RECORD"
        btnRecord.backgroundTintList = ContextCompat.getColorStateList(this, R.color.cinema_red)

        // Detach encoder from GPU pipeline without interrupting Camera2 preview
        renderHandler?.post {
            gpuPipeline?.stopRecording()
        }

        videoEncoder?.stopAndRelease()
        videoEncoder = null

        val recFile = activeRecordingFile
        if (recFile != null && recFile.exists() && recFile.length() > 0) {
            exportToPublicMovies(recFile)
            val mb = recFile.length() / (1024 * 1024)
            tvDiagnostics.text = "Saved: ${recFile.name} ($mb MB)"
            Toast.makeText(this, "Saved: ${recFile.name} ($mb MB)", Toast.LENGTH_LONG).show()
        }
    }

    private fun exportToPublicMovies(file: File) {
        try {
            MediaScannerConnection.scanFile(
                this,
                arrayOf(file.absolutePath),
                arrayOf("video/mp4", "video/quicktime")
            ) { _, uri ->
                Log.i(TAG, "Scanned into MediaStore: $uri")
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/OpenLog")
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)?.let { uri ->
                    contentResolver.openOutputStream(uri)?.use { outStream ->
                        file.inputStream().use { inStream ->
                            inStream.copyTo(outStream)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Gallery export notice: ${e.message}")
        }
    }

    override fun onResume() {
        super.onResume()
        if (checkPermissions() && cameraEngine == null) {
            initCamera()
        }
    }

    override fun onPause() {
        if (isRecording) {
            stopRecording()
        }
        cameraEngine?.let { engine ->
            prefsRepo.saveConfiguration(engine.config, isLogViewfinder)
        }
        super.onPause()
    }

    private fun setupOrientationListener() {
        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
            }
        }
        if (orientationListener?.canDetectOrientation() == true) {
            orientationListener?.enable()
        }
    }

    override fun onDestroy() {
        if (isRecording) {
            stopRecording()
        }
        orientationListener?.disable()
        orientationListener = null
        stopPipeline()
        cameraEngine?.close()
        cameraEngine = null
        super.onDestroy()
    }
}
