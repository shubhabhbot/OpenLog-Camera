package com.openlog.camera

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.util.Log
import android.util.Size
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
import kotlin.math.max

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

    // Bottom Bar Buttons
    private lateinit var btnViewLog: Button
    private lateinit var btnExp: Button
    private lateinit var btnWb: Button
    private lateinit var btnFocus: Button
    private lateinit var btnRecord: Button

    // Interactive Parameter Panel
    private lateinit var panelParameter: LinearLayout
    private lateinit var tvParamTitle: TextView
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

    private var previewSize = Size(1920, 1080)
    private var isRecording = false
    private var isLogViewfinder = false
    private var recordingSeconds = 0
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

        bindViews()
        setupListeners()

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

        btnViewLog = findViewById(R.id.btnViewLog)
        btnExp = findViewById(R.id.btnExp)
        btnWb = findViewById(R.id.btnWb)
        btnFocus = findViewById(R.id.btnFocus)
        btnRecord = findViewById(R.id.btnRecord)

        panelParameter = findViewById(R.id.panelParameter)
        tvParamTitle = findViewById(R.id.tvParamTitle)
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
        ).apply { start() }

        if (textureView.isAvailable) {
            startCameraPreview()
        } else {
            textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
                    startCameraPreview()
                }
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                    configureTransform(width, height)
                }
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
        }
    }

    private fun startCameraPreview() {
        val surfaceTexture = textureView.surfaceTexture ?: return
        val optimalSize = cameraEngine?.getOptimalPreviewSize(textureView.width, textureView.height) ?: Size(1920, 1080)
        previewSize = optimalSize

        surfaceTexture.setDefaultBufferSize(optimalSize.width, optimalSize.height)
        updateTextureViewAspect()

        val surface = Surface(surfaceTexture)
        cameraEngine?.openCamera(surface) {
            runOnUiThread {
                tvDiagnostics.text = "Status: Live (${optimalSize.width}x${optimalSize.height})"
            }
        }
    }

    private fun updateTextureViewAspect() {
        val rotation = windowManager.defaultDisplay.rotation
        val isPortrait = (rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180)
        matteView.isPortrait = isPortrait

        if (isPortrait) {
            textureView.setAspectRatio(previewSize.height, previewSize.width)
        } else {
            textureView.setAspectRatio(previewSize.width, previewSize.height)
        }
        textureView.post {
            configureTransform(textureView.width, textureView.height)
        }
    }

    /**
     * Configures the TextureView transform matrix to eliminate sideways rotation and stretching.
     * Ensures people and objects are 100% distortion-free and upright in both portrait and landscape.
     */
    private fun configureTransform(viewWidth: Int, viewHeight: Int) {
        if (viewWidth == 0 || viewHeight == 0) return
        val rotation = windowManager.defaultDisplay.rotation
        val matrix = Matrix()
        val viewRect = RectF(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat())
        val bufferRect = RectF(0f, 0f, previewSize.height.toFloat(), previewSize.width.toFloat())
        val centerX = viewRect.centerX()
        val centerY = viewRect.centerY()

        if (Surface.ROTATION_90 == rotation || Surface.ROTATION_270 == rotation) {
            bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY())
            matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
            val scale = max(
                viewHeight.toFloat() / previewSize.height,
                viewWidth.toFloat() / previewSize.width
            )
            matrix.postScale(scale, scale, centerX, centerY)
            matrix.postRotate((90 * (rotation - 2)).toFloat(), centerX, centerY)
        } else if (Surface.ROTATION_180 == rotation) {
            matrix.postRotate(180f, centerX, centerY)
        }
        // In Surface.ROTATION_0 (Portrait):
        // Matrix is left as identity because textureView aspect ratio is (previewSize.height, previewSize.width).
        // TextureView renders the Camera2 preview completely upright without distortion or tilt.
        textureView.setTransform(matrix)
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
                    dialog.dismiss()
                    Toast.makeText(this, "Resolution: ${config.resolution.displayName}", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        // 2. Cinema Aspect Ratio Selector Dialog (1.85, 2.0, 2.35, 2.37, 2.40, 2.44, 2.76, 3.20)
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
                    gpuPipeline?.updateProfile(config.transferFunction, config.colorSpace)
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
                    gpuPipeline?.updateProfile(config.transferFunction, config.colorSpace)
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
                    dialog.dismiss()
                    Toast.makeText(this, "Codec: ${config.codecFormat.displayName}", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        // --- BOTTOM BAR CONTROLS ---

        btnViewLog.setOnClickListener {
            isLogViewfinder = !isLogViewfinder
            btnViewLog.text = if (isLogViewfinder) "VIEW: LOG" else "VIEW: 709"
            btnViewLog.setTextColor(ContextCompat.getColor(this, if (isLogViewfinder) R.color.cinema_gold else R.color.white))
            Toast.makeText(this, if (isLogViewfinder) "Viewfinder: Flat LOG Preview" else "Viewfinder: Standard Rec.709 Preview", Toast.LENGTH_SHORT).show()
        }

        btnExp.setOnClickListener { togglePanel(ActiveParamPanel.EXP) }
        btnWb.setOnClickListener { togglePanel(ActiveParamPanel.WB) }
        btnFocus.setOnClickListener { togglePanel(ActiveParamPanel.FOCUS) }
        btnParamClose.setOnClickListener { hideParameterPanel() }

        btnRecord.setOnClickListener {
            if (!isRecording) {
                startRecording()
            } else {
                stopRecording()
            }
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

    // --- INDIVIDUAL AUTO CONTROLS PER PARAMETER ---

    private fun setupExpPanel() {
        val config = cameraEngine?.config ?: return
        tvParamTitle.text = "EXPOSURE (SHUTTER & ISO)"
        updateExpAutoUi(config.shutter.isAuto && config.iso.isAuto)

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
        tvParamTitle.text = "WHITE BALANCE & TINT"
        updateWbAutoUi(config.whiteBalance.isAuto)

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

    // --- TRUE 10-BIT CINEMA LOG GPU RECORDING PIPELINE ---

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
            val orientationHint = when (rotation) {
                Surface.ROTATION_0 -> 90
                Surface.ROTATION_90 -> 0
                Surface.ROTATION_180 -> 270
                Surface.ROTATION_270 -> 180
                else -> 0
            }

            // 1. Prepare 10-Bit Hardware HEVC Video Encoder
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

            val encoderInputSurface = encoder.inputSurface ?: throw IllegalStateException("Encoder input surface null")

            // 2. Initialize Zero-Copy GPU Shader Pipeline (Color Gamut + Log Curve LUT)
            val pipeline = ZeroCopyGpuPipeline(
                width = effectiveSize.width,
                height = effectiveSize.height,
                transferFunction = config.transferFunction,
                colorSpace = config.colorSpace
            ).apply {
                initEgl(encoderInputSurface)
            }
            gpuPipeline = pipeline

            // 3. Start high-frequency render thread to pipe transformed frames to encoder
            renderThread = HandlerThread("GpuRenderThread").also { it.start() }
            renderHandler = Handler(renderThread!!.looper)

            pipeline.cameraSurfaceTexture?.setOnFrameAvailableListener({
                renderHandler?.post {
                    if (isRecording) {
                        try {
                            pipeline.drawFrame(System.nanoTime())
                        } catch (e: Exception) {
                            Log.e(TAG, "Render frame error", e)
                        }
                    }
                }
            }, renderHandler)

            // 4. Attach GPU pipeline input surface to Camera2 stream
            cameraEngine?.attachRecordSurface(pipeline.cameraInputSurface)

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

        cameraEngine?.detachRecordSurface()

        renderThread?.quitSafely()
        try {
            renderThread?.join(500)
            renderThread = null
            renderHandler = null
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping render thread", e)
        }

        gpuPipeline?.release()
        gpuPipeline = null

        videoEncoder?.stopAndRelease()
        videoEncoder = null

        val recFile = activeRecordingFile
        if (recFile != null && recFile.exists() && recFile.length() > 0) {
            exportToPublicMovies(recFile)
            val mb = recFile.length() / (1024 * 1024)
            tvDiagnostics.text = "Saved: ${recFile.name} ($mb MB)"
            Toast.makeText(this, "Video saved to Movies/OpenLog ($mb MB)", Toast.LENGTH_LONG).show()
        } else {
            tvDiagnostics.text = "Record stopped (0 bytes)"
        }
    }

    private fun exportToPublicMovies(sourceFile: File) {
        Thread {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, sourceFile.name)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/OpenLog")
                        put(MediaStore.Video.Media.IS_PENDING, 1)
                    }
                }

                val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    contentResolver.openOutputStream(uri)?.use { outStream ->
                        sourceFile.inputStream().use { inStream ->
                            inStream.copyTo(outStream)
                        }
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        values.clear()
                        values.put(MediaStore.Video.Media.IS_PENDING, 0)
                        contentResolver.update(uri, values, null, null)
                    }

                    MediaScannerConnection.scanFile(this, arrayOf(sourceFile.absolutePath), null, null)
                    Log.i(TAG, "Exported video successfully to MediaStore: $uri")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed exporting video to MediaStore", e)
            }
        }.start()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        updateTextureViewAspect()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isRecording) {
            stopRecording()
        }
        cameraEngine?.close()
        cameraEngine = null
    }
}
