package com.openlog.camera

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaScannerConnection
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class CameraActivity : AppCompatActivity() {

    private lateinit var textureView: TextureView
    private lateinit var tvRecTimer: TextView
    private lateinit var tvTelemetry: TextView
    private lateinit var tvDiagnostics: TextView

    // Top Bar Buttons
    private lateinit var btnResolution: Button
    private lateinit var btnFps: Button
    private lateinit var btnLogProfile: Button
    private lateinit var btnBitrate: Button
    private lateinit var btnCodec: Button

    // Bottom Bar Buttons
    private lateinit var btnAutoAll: Button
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

    // Engine & State
    private var cameraEngine: CameraEngine? = null
    private var videoEncoder: LogVideoEncoder? = null
    private var isRecording = false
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
        tvRecTimer = findViewById(R.id.tvRecTimer)
        tvTelemetry = findViewById(R.id.tvTelemetry)
        tvDiagnostics = findViewById(R.id.tvDiagnostics)

        btnResolution = findViewById(R.id.btnResolution)
        btnFps = findViewById(R.id.btnFps)
        btnLogProfile = findViewById(R.id.btnLogProfile)
        btnBitrate = findViewById(R.id.btnBitrate)
        btnCodec = findViewById(R.id.btnCodec)

        btnAutoAll = findViewById(R.id.btnAutoAll)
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
                    Toast.makeText(this@CameraActivity, err, Toast.LENGTH_SHORT).show()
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
                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
        }
    }

    private fun startCameraPreview() {
        val surfaceTexture = textureView.surfaceTexture ?: return
        val optimalSize = cameraEngine?.getOptimalPreviewSize(textureView.width, textureView.height)
        if (optimalSize != null) {
            surfaceTexture.setDefaultBufferSize(optimalSize.width, optimalSize.height)
        }
        val surface = Surface(surfaceTexture)
        cameraEngine?.openCamera(surface) {
            runOnUiThread {
                tvDiagnostics.text = "Status: Live (${optimalSize?.width}x${optimalSize?.height})"
            }
        }
    }

    private fun setupListeners() {
        // --- TOP BAR CONTROLS ---

        // Resolution Cycling
        btnResolution.setOnClickListener {
            val config = cameraEngine?.config ?: return@setOnClickListener
            config.resolution = when (config.resolution) {
                VideoResolution.UHD_4K -> VideoResolution.FHD_1080P
                VideoResolution.FHD_1080P -> VideoResolution.HD_720P
                VideoResolution.HD_720P -> VideoResolution.UHD_4K
            }
            btnResolution.text = when (config.resolution) {
                VideoResolution.UHD_4K -> "4K UHD"
                VideoResolution.FHD_1080P -> "1080p FHD"
                VideoResolution.HD_720P -> "720p HD"
            }
            Toast.makeText(this, "Resolution: ${btnResolution.text}", Toast.LENGTH_SHORT).show()
        }

        // Frame Rate Cycling
        btnFps.setOnClickListener {
            val config = cameraEngine?.config ?: return@setOnClickListener
            config.frameRate = when (config.frameRate) {
                VideoFrameRate.FPS_24 -> VideoFrameRate.FPS_30
                VideoFrameRate.FPS_30 -> VideoFrameRate.FPS_60
                VideoFrameRate.FPS_60 -> VideoFrameRate.FPS_24
                else -> VideoFrameRate.FPS_30
            }
            btnFps.text = "${config.frameRate.fps} FPS"
            cameraEngine?.refreshStream()
            Toast.makeText(this, "Frame Rate: ${btnFps.text}", Toast.LENGTH_SHORT).show()
        }

        // LOG Color Space Selector
        btnLogProfile.setOnClickListener {
            val config = cameraEngine?.config ?: return@setOnClickListener
            config.logProfile = when (config.logProfile) {
                LogProfile.SONY_SLOG3 -> LogProfile.ARRI_LOGC3
                LogProfile.ARRI_LOGC3 -> LogProfile.RED_LOG3G10
                LogProfile.RED_LOG3G10 -> LogProfile.APPLE_LOG
                LogProfile.APPLE_LOG -> LogProfile.REC709_LINEAR
                LogProfile.REC709_LINEAR -> LogProfile.SONY_SLOG3
            }
            btnLogProfile.text = "LOG: ${config.logProfile.name.replace('_', ' ')}"
            cameraEngine?.refreshStream()
            Toast.makeText(this, "Profile: ${btnLogProfile.text}", Toast.LENGTH_SHORT).show()
        }

        // Bitrate Cycling
        btnBitrate.setOnClickListener {
            val config = cameraEngine?.config ?: return@setOnClickListener
            config.bitrateBps = when (config.bitrateBps) {
                50_000_000 -> 100_000_000
                100_000_000 -> 150_000_000
                150_000_000 -> 50_000_000
                else -> 100_000_000
            }
            btnBitrate.text = "${config.bitrateBps / 1_000_000} Mbps"
            Toast.makeText(this, "Bitrate: ${btnBitrate.text}", Toast.LENGTH_SHORT).show()
        }

        // Codec Bit-depth Cycling
        btnCodec.setOnClickListener {
            val config = cameraEngine?.config ?: return@setOnClickListener
            config.codecFormat = when (config.codecFormat) {
                VideoCodecFormat.HEVC_10BIT -> VideoCodecFormat.HEVC_8BIT
                VideoCodecFormat.HEVC_8BIT -> VideoCodecFormat.HEVC_10BIT
                else -> VideoCodecFormat.HEVC_10BIT
            }
            btnCodec.text = when (config.codecFormat) {
                VideoCodecFormat.HEVC_10BIT -> "10-BIT HEVC"
                VideoCodecFormat.HEVC_8BIT -> "8-BIT HEVC"
                else -> "10-BIT HEVC"
            }
            Toast.makeText(this, "Codec: ${btnCodec.text}", Toast.LENGTH_SHORT).show()
        }

        // --- BOTTOM BAR CONTROLS ---

        btnAutoAll.setOnClickListener {
            val config = cameraEngine?.config ?: return@setOnClickListener
            config.shutter = ShutterSpeed(isAuto = true)
            config.iso = IsoSetting(isAuto = true)
            config.whiteBalance = WhiteBalanceSetting(isAuto = true)
            config.focus = FocusSetting(isAuto = true)
            cameraEngine?.refreshStream()
            hideParameterPanel()
            Toast.makeText(this, "All parameters reset to AUTO", Toast.LENGTH_SHORT).show()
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

    private fun setupExpPanel() {
        val config = cameraEngine?.config ?: return
        tvParamTitle.text = "EXPOSURE (SHUTTER & ISO)"
        btnParamAuto.text = if (config.shutter.isAuto && config.iso.isAuto) "MODE: AUTO" else "MODE: MANUAL"

        btnParamAuto.setOnClickListener {
            val wasAuto = config.shutter.isAuto
            config.shutter = config.shutter.copy(isAuto = !wasAuto)
            config.iso = config.iso.copy(isAuto = !wasAuto)
            btnParamAuto.text = if (config.shutter.isAuto) "MODE: AUTO" else "MODE: MANUAL"
            cameraEngine?.refreshStream()
        }

        // Slider 1: Shutter Speed (1/24 to 1/1000s)
        layoutSlider1.visibility = View.VISIBLE
        tvSlider1Label.text = "SHUTTER"
        val shutterSteps = intArrayOf(24, 30, 48, 50, 60, 100, 120, 250, 500, 1000)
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
                    btnParamAuto.text = "MODE: MANUAL"
                    cameraEngine?.refreshStream()
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // Slider 2: ISO (100 to 6400)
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
                    btnParamAuto.text = "MODE: MANUAL"
                    cameraEngine?.refreshStream()
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun setupWbPanel() {
        val config = cameraEngine?.config ?: return
        tvParamTitle.text = "WHITE BALANCE & TINT"
        btnParamAuto.text = if (config.whiteBalance.isAuto) "MODE: AWB" else "MODE: MANUAL"

        btnParamAuto.setOnClickListener {
            val wasAuto = config.whiteBalance.isAuto
            config.whiteBalance = config.whiteBalance.copy(isAuto = !wasAuto)
            btnParamAuto.text = if (config.whiteBalance.isAuto) "MODE: AWB" else "MODE: MANUAL"
            cameraEngine?.refreshStream()
        }

        // Slider 1: Kelvin (2500K to 8500K)
        layoutSlider1.visibility = View.VISIBLE
        tvSlider1Label.text = "KELVIN"
        seekBar1.max = 60 // 2500K to 8500K in steps of 100K
        seekBar1.progress = ((config.whiteBalance.kelvin - 2500) / 100).coerceIn(0, 60)
        tvSlider1Value.text = "${config.whiteBalance.kelvin}K"

        seekBar1.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val kelvin = 2500 + progress * 100
                tvSlider1Value.text = "${kelvin}K"
                if (fromUser) {
                    config.whiteBalance = config.whiteBalance.copy(kelvin = kelvin, isAuto = false)
                    btnParamAuto.text = "MODE: MANUAL"
                    cameraEngine?.refreshStream()
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        // Slider 2: Tint (-50 to +50)
        layoutSlider2.visibility = View.VISIBLE
        tvSlider2Label.text = "TINT"
        seekBar2.max = 100 // 0 to 100 maps to -50 to +50
        seekBar2.progress = config.whiteBalance.tint + 50
        tvSlider2Value.text = if (config.whiteBalance.tint >= 0) "+${config.whiteBalance.tint}" else "${config.whiteBalance.tint}"

        seekBar2.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val tint = progress - 50
                tvSlider2Value.text = if (tint >= 0) "+$tint" else "$tint"
                if (fromUser) {
                    config.whiteBalance = config.whiteBalance.copy(tint = tint, isAuto = false)
                    btnParamAuto.text = "MODE: MANUAL"
                    cameraEngine?.refreshStream()
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun setupFocusPanel() {
        val config = cameraEngine?.config ?: return
        tvParamTitle.text = "FOCUS CONTROL"
        btnParamAuto.text = if (config.focus.isAuto) "MODE: AF-C" else "MODE: MANUAL"

        btnParamAuto.setOnClickListener {
            val wasAuto = config.focus.isAuto
            config.focus = config.focus.copy(isAuto = !wasAuto)
            btnParamAuto.text = if (config.focus.isAuto) "MODE: AF-C" else "MODE: MANUAL"
            cameraEngine?.refreshStream()
        }

        // Slider 1: Focus Distance (0.0 dpt = Infinity to 10.0 dpt = Macro)
        layoutSlider1.visibility = View.VISIBLE
        layoutSlider2.visibility = View.GONE
        tvSlider1Label.text = "DISTANCE"
        seekBar1.max = 100 // 0.0 to 10.0
        seekBar1.progress = (config.focus.distanceDiopters * 10).toInt().coerceIn(0, 100)
        tvSlider1Value.text = if (config.focus.distanceDiopters <= 0.1f) "∞ (Inf)" else String.format(Locale.US, "%.1f dpt", config.focus.distanceDiopters)

        seekBar1.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val dist = progress / 10.0f
                tvSlider1Value.text = if (dist <= 0.1f) "∞ (Inf)" else String.format(Locale.US, "%.1f dpt", dist)
                if (fromUser) {
                    config.focus = FocusSetting(distanceDiopters = dist, isAuto = false)
                    btnParamAuto.text = "MODE: MANUAL"
                    cameraEngine?.refreshStream()
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun startRecording() {
        val config = cameraEngine?.config ?: return
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        
        val openLogDir = try {
            val pub = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
            val d = File(pub, "OpenLog")
            if (d.exists() || d.mkdirs()) d else (getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir)
        } catch (e: Exception) {
            getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir
        }
        val outputFile = File(openLogDir, "OPENLOG_${config.logProfile.name}_$timeStamp.mp4")

        try {
            val is10Bit = config.codecFormat == VideoCodecFormat.HEVC_10BIT
            val encoder = LogVideoEncoder(
                width = config.resolution.size.width,
                height = config.resolution.size.height,
                frameRate = config.frameRate.fps,
                bitRate = config.bitrateBps,
                is10BitRequested = is10Bit
            ).apply {
                prepareEncoder(outputFile)
                startDraining()
            }
            videoEncoder = encoder

            cameraEngine?.attachRecordSurface(encoder.inputSurface)

            isRecording = true
            recordingSeconds = 0
            tvRecTimer.setTextColor(ContextCompat.getColor(this, R.color.cinema_red))
            tvRecTimer.text = "REC 00:00:00"
            mainHandler.post(timerRunnable)

            btnRecord.text = "■ STOP"
            btnRecord.backgroundTintList = ContextCompat.getColorStateList(this, R.color.cinema_red_dark)
            Toast.makeText(this, "Recording ${config.logProfile.name} to Movies/OpenLog", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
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

        videoEncoder?.stopAndRelease()
        videoEncoder = null

        val openLogDir = try {
            val pub = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
            File(pub, "OpenLog")
        } catch (e: Exception) {
            getExternalFilesDir(Environment.DIRECTORY_MOVIES)
        }
        if (openLogDir != null && openLogDir.exists()) {
            MediaScannerConnection.scanFile(this, arrayOf(openLogDir.absolutePath), null, null)
        }

        Toast.makeText(this, "Video saved successfully to Movies/OpenLog!", Toast.LENGTH_LONG).show()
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
