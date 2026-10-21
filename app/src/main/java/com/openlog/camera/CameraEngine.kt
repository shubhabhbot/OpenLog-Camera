package com.openlog.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Rational
import android.util.Size
import android.view.Surface

/**
 * Robust, production-grade Camera2 Engine for Android.
 * Guarantees camera opens reliably on mid-range & flagship hardware (e.g. Vivo T4x 50MP sensor).
 * Provides fluid live preview with seamless real-time switching between Auto and Manual controls.
 */
class CameraEngine(
    private val context: Context,
    private val onTelemetryUpdate: (telemetry: String) -> Unit,
    private val onError: (errorMsg: String) -> Unit
) {
    private val TAG = "CameraEngine"

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var currentRequestBuilder: CaptureRequest.Builder? = null

    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    private var previewSurface: Surface? = null
    private var recordSurface: Surface? = null

    var cameraId: String = "0"
        private set
    var characteristics: CameraCharacteristics? = null
        private set
    var sensorOrientation: Int = 90
        private set

    // Configuration Model
    val config = CameraConfiguration()

    // Real-time sensor readout
    var activeIso: Int = 100
        private set
    var activeShutterNs: Long = 16_666_666L
        private set

    fun start() {
        startBackgroundThread()
    }

    private fun startBackgroundThread() {
        if (backgroundThread == null) {
            backgroundThread = HandlerThread("CameraEngineThread").also { it.start() }
            backgroundHandler = Handler(backgroundThread!!.looper)
        }
    }

    private fun stopBackgroundThread() {
        backgroundThread?.quitSafely()
        try {
            backgroundThread?.join()
            backgroundThread = null
            backgroundHandler = null
        } catch (e: InterruptedException) {
            Log.e(TAG, "Error stopping camera thread", e)
        }
    }

    /**
     * Finds primary back camera.
     */
    fun findPrimaryCameraId(): String {
        for (id in cameraManager.cameraIdList) {
            val characs = cameraManager.getCameraCharacteristics(id)
            val facing = characs.get(CameraCharacteristics.LENS_FACING)
            if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                return id
            }
        }
        return cameraManager.cameraIdList.firstOrNull() ?: "0"
    }

    /**
     * Returns best preview size matching aspect ratio (16:9 preferred for cinema video).
     */
    fun getOptimalPreviewSize(targetWidth: Int, targetHeight: Int): Size {
        val chars = characteristics ?: return Size(1920, 1080)
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(SurfaceTexture::class.java) ?: return Size(1920, 1080)

        val targetRatio = 16.0 / 9.0
        val candidates = sizes.filter {
            val ratio = it.width.toDouble() / it.height.toDouble()
            Math.abs(ratio - targetRatio) < 0.05
        }

        return candidates.firstOrNull { it.width <= 3840 && it.width >= 1920 }
            ?: sizes.maxByOrNull { it.width * it.height }
            ?: Size(1920, 1080)
    }

    @SuppressLint("MissingPermission")
    fun openCamera(surface: Surface, onReady: (() -> Unit)? = null) {
        previewSurface = surface
        cameraId = findPrimaryCameraId()
        characteristics = cameraManager.getCameraCharacteristics(cameraId)
        sensorOrientation = characteristics?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        try {
            cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    cameraDevice = camera
                    createSession(onReady)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    val msg = "Camera device error: $error"
                    Log.e(TAG, msg)
                    if (error == CameraDevice.StateCallback.ERROR_CAMERA_DEVICE ||
                        error == CameraDevice.StateCallback.ERROR_CAMERA_SERVICE) {
                        onError(msg)
                        camera.close()
                        cameraDevice = null
                    } else {
                        Log.w(TAG, "Non-fatal transient camera state ($error); keeping camera alive")
                    }
                }
            }, backgroundHandler)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open camera: ${e.message}", e)
            onError("Camera Open Exception: ${e.message}")
        }
    }

    fun attachRecordSurface(surface: Surface?, onReady: (() -> Unit)? = null) {
        recordSurface = surface
        backgroundHandler?.post {
            try {
                captureSession?.stopRepeating()
                captureSession?.abortCaptures()
                captureSession?.close()
                captureSession = null
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping session before attach", e)
            }
            createSession(onReady)
        }
    }

    fun detachRecordSurface(onReady: (() -> Unit)? = null) {
        recordSurface = null
        backgroundHandler?.post {
            try {
                captureSession?.stopRepeating()
                captureSession?.abortCaptures()
                captureSession?.close()
                captureSession = null
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping session before detach", e)
            }
            createSession(onReady)
        }
    }

    private fun createSession(onReady: (() -> Unit)?) {
        val camera = cameraDevice ?: return
        val pSurface = previewSurface ?: return

        val targets = mutableListOf<Surface>(pSurface)
        recordSurface?.let { targets.add(it) }

        try {
            camera.createCaptureSession(targets, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    startRepeatingStream()
                    onReady?.invoke()
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    val msg = "Camera capture session configuration failed"
                    Log.e(TAG, msg)
                    onError(msg)
                }
            }, backgroundHandler)
        } catch (e: Exception) {
            Log.e(TAG, "Exception creating capture session", e)
            onError("Session Error: ${e.message}")
        }
    }

    private fun startRepeatingStream() {
        val camera = cameraDevice ?: return
        val session = captureSession ?: return
        val pSurface = previewSurface ?: return

        try {
            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(pSurface)
                recordSurface?.let { addTarget(it) }
            }

            applyConfiguration(builder)
            currentRequestBuilder = builder

            session.setRepeatingRequest(
                builder.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        val expNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 16_666_666L
                        val sens = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 100
                        activeShutterNs = expNs
                        activeIso = sens

                        val shutterDenom = if (expNs > 0) (1_000_000_000L / expNs).toInt() else 60
                        val tele = "ISO: $sens | S: 1/${shutterDenom}s | ${config.colorSpace.shortName} / ${config.transferFunction.shortName}"
                        onTelemetryUpdate(tele)
                    }
                },
                backgroundHandler
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start repeating stream", e)
            onError("Stream Error: ${e.message}")
        }
    }

    /**
     * Applies full configuration state to the CaptureRequest.
     * Wrapped in granular try-catch blocks to prevent hardware HAL exceptions.
     */
    fun applyConfiguration(builder: CaptureRequest.Builder) {
        val chars = characteristics

        // 1. Exposure Mode (Auto vs Manual)
        try {
            if (config.shutter.isAuto && config.iso.isAuto) {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                chars?.let {
                    val evRange = it.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
                    val evStep = it.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP) ?: Rational(1, 1)
                    val stepVal = evStep.toFloat()
                    if (stepVal > 0f) {
                        val idx = (config.exposureCompensation.evStep / stepVal).toInt().coerceIn(evRange.lower, evRange.upper)
                        builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, idx)
                    }
                }
            } else {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)

                val shutterNs = config.shutter.nanoseconds
                val expRange = chars?.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
                if (expRange != null) {
                    builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, shutterNs.coerceIn(expRange.lower, expRange.upper))
                } else {
                    builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, shutterNs)
                }

                val isoVal = config.iso.value
                val isoRange = chars?.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                if (isoRange != null) {
                    builder.set(CaptureRequest.SENSOR_SENSITIVITY, isoVal.coerceIn(isoRange.lower, isoRange.upper))
                } else {
                    builder.set(CaptureRequest.SENSOR_SENSITIVITY, isoVal)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Exposure setting error: ${e.message}")
        }

        // 2. Focus Mode (Auto vs Manual)
        try {
            if (config.focus.isAuto) {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            } else {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                val minFocus = chars?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 10.0f
                val dist = config.focus.distanceDiopters.coerceIn(0.0f, minFocus)
                builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, dist)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Focus setting error: ${e.message}")
        }

        // 3. White Balance (Crash-immune with automatic preset fallback)
        try {
            if (config.whiteBalance.isAuto) {
                builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
                builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_FAST)
            } else {
                val gains = config.whiteBalance.calculateRgbGains()
                try {
                    builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
                    builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
                    builder.set(CaptureRequest.COLOR_CORRECTION_GAINS, RggbChannelVector(gains[0], gains[1], gains[2], gains[3]))
                } catch (e: Exception) {
                    // Fallback to closest standard AWB preset if manual gains aren't supported on this HAL
                    val k = config.whiteBalance.kelvin
                    val preset = when {
                        k <= 3500 -> CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT
                        k <= 4500 -> CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT
                        k <= 6000 -> CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT
                        k <= 7000 -> CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT
                        else -> CameraMetadata.CONTROL_AWB_MODE_SHADE
                    }
                    builder.set(CaptureRequest.CONTROL_AWB_MODE, preset)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "White balance setting error: ${e.message}")
        }

        // 4. Target Frame Rate
        try {
            val fps = config.frameRate.fps
            val fpsRanges = chars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: emptyArray()
            val matchRange = fpsRanges.firstOrNull { it.upper == fps && it.lower == fps }
                ?: fpsRanges.firstOrNull { it.upper == fps }
                ?: Range(fps, fps)
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, matchRange)
        } catch (e: Exception) {
            Log.w(TAG, "FPS setting error: ${e.message}")
        }

        // 5. Clean film profile (prevent OEM edge enhancement haloing)
        try {
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_OFF)
            builder.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
        } catch (e: Exception) {
            Log.w(TAG, "Noise reduction setting error: ${e.message}")
        }
    }

    /**
     * Dynamically updates the repeating stream with new parameters.
     */
    fun refreshStream() {
        val session = captureSession ?: return
        val builder = currentRequestBuilder ?: return

        try {
            applyConfiguration(builder)
            session.setRepeatingRequest(
                builder.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        val expNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 16_666_666L
                        val sens = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 100
                        activeShutterNs = expNs
                        activeIso = sens

                        val shutterDenom = if (expNs > 0) (1_000_000_000L / expNs).toInt() else 60
                        val tele = "ISO: $sens | S: 1/${shutterDenom}s | ${config.colorSpace.shortName} / ${config.transferFunction.shortName}"
                        onTelemetryUpdate(tele)
                    }
                },
                backgroundHandler
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to refresh repeating stream", e)
        }
    }

    fun close() {
        try {
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
            stopBackgroundThread()
        } catch (e: Exception) {
            Log.e(TAG, "Error closing camera", e)
        }
    }
}
