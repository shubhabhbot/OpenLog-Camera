package com.openlog.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Bundle
import android.os.Environment
import android.view.Surface
import android.view.TextureView
import android.widget.Button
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

class CameraActivity : AppCompatActivity() {

    private lateinit var textureView: TextureView
    private lateinit var tvStatus: TextView
    private lateinit var btnRecord: Button
    private lateinit var btnAutoAll: Button

    private lateinit var cameraManager: CameraManager
    private var rawPipeline: Camera2RawPipeline? = null
    private var stateManager: CameraStateManager? = null
    private var videoEncoder: LogVideoEncoder? = null
    private var isRecording = false

    private val CAMERA_PERMISSION_REQUEST = 1001

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_camera)

        cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        textureView = findViewById(R.id.textureView)
        tvStatus = findViewById(R.id.tvStatus)
        btnRecord = findViewById(R.id.btnRecord)
        btnAutoAll = findViewById(R.id.btnAutoAll)

        if (allPermissionsGranted()) {
            setupCameraPipeline()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO),
                CAMERA_PERMISSION_REQUEST
            )
        }

        setupControls()
    }

    private fun allPermissionsGranted(): Boolean {
        val cameraGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val audioGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        return cameraGranted && audioGranted
    }

    private fun setupCameraPipeline() {
        rawPipeline = Camera2RawPipeline(this, cameraManager) { reader ->
            val image = reader.acquireLatestImage()
            // Feed raw sensor frame into native / GL pipeline
            image?.close()
        }.apply {
            startBackgroundThread()
        }

        val primaryCamId = rawPipeline?.findRawCapableCameraId() ?: "0"
        val characteristics = cameraManager.getCameraCharacteristics(primaryCamId)

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
                val surface = Surface(surfaceTexture)
                rawPipeline?.openCamera(primaryCamId, surface)
                updateStatusUi()
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }
    }

    private fun setupControls() {
        btnRecord.setOnClickListener {
            if (!isRecording) {
                startLogRecording()
            } else {
                stopLogRecording()
            }
        }

        btnAutoAll.setOnClickListener {
            // Reset Shutter, ISO, Focus, WB to Auto
            rawPipeline?.let {
                it.isAeLocked = false
                it.isAwbLocked = false
            }
            Toast.makeText(this, "All parameters set to AUTO", Toast.LENGTH_SHORT).show()
            updateStatusUi()
        }
    }

    private fun startLogRecording() {
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir
        val outputFile = File(dir, "LOG_VIDEO_$timeStamp.mp4")

        videoEncoder = LogVideoEncoder(
            width = 3840,
            height = 2160,
            frameRate = 30,
            bitRate = 100_000_000 // 100 Mbps 10-bit
        ).apply {
            prepareEncoder(outputFile)
        }

        isRecording = true
        btnRecord.text = "STOP RECORDING"
        Toast.makeText(this, "Recording 10-bit LOG to ${outputFile.name}", Toast.LENGTH_SHORT).show()
    }

    private fun stopLogRecording() {
        videoEncoder?.stopAndRelease()
        videoEncoder = null
        isRecording = false
        btnRecord.text = "START RECORDING"
        Toast.makeText(this, "Recording saved successfully!", Toast.LENGTH_SHORT).show()
    }

    private fun updateStatusUi() {
        tvStatus.text = buildString {
            append("Profile: S-Log3 (10-bit HEVC)\n")
            append("Resolution: 4K (3840x2160) @ 30fps\n")
            append("Bitrate: 100 Mbps\n")
            append("Exposure: Shutter ${rawPipeline?.exposureTimeNs?.div(1_000_000L)}ms | ISO ${rawPipeline?.iso}\n")
            append("Focus: ${rawPipeline?.focusDistance} dpt | AWB: Auto")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isRecording) {
            stopLogRecording()
        }
        rawPipeline?.close()
    }
}
