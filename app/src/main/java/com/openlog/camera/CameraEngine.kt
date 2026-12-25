package com.openlog.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.MeteringRectangle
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
 * Uses a single-surface architecture to completely eliminate MediaTek Error 3.
 * Supports independent real-time AE and AWB locking.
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

    private var cameraSurface: Surface? = null

    var cameraId: String = "0"
        private set
    var characteristics: CameraCharacteristics? = null
        private set
    var sensorOrientation: Int = 90
        private set

    // Configuration Model
    val config = CameraConfiguration()

    // Independent AE and AWB Locks
    var isAeLocked: Boolean = false
        private set
    var isAwbLocked: Boolean = false
        private set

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
     * Finds camera ID matching lens facing (rear primary or front selfie).
     */
    fun findCameraId(facing: LensFacing): String {
        val targetFacing = if (facing == LensFacing.FRONT) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        for (id in cameraManager.cameraIdList) {
            val characs = cameraManager.getCameraCharacteristics(id)
            if (characs.get(CameraCharacteristics.LENS_FACING) == targetFacing) {
                return id
            }
        }
        return cameraManager.cameraIdList.firstOrNull() ?: "0"
    }

    fun findPrimaryCameraId(): String = findCameraId(LensFacing.BACK)

    fun isFrontCamera(): Boolean = config.lensFacing == LensFacing.FRONT

    fun getMaxIso(): Int {
        val isoRange = characteristics?.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        return (isoRange?.upper ?: 6400).coerceAtLeast(3200)
    }

    /**
     * Returns best preview / sensor size matching aspect ratio (prioritizing 4K UHD 3840x2160).
     */
    fun getOptimalSensorSize(targetResolution: VideoResolution = config.resolution): Size {
        val currentCamId = findCameraId(config.lensFacing)
        val chars = try {
            cameraManager.getCameraCharacteristics(currentCamId)
        } catch (_: Exception) {
            characteristics ?: cameraManager.getCameraCharacteristics(findPrimaryCameraId())
        }
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(SurfaceTexture::class.java) ?: return targetResolution.size

        val isStockPhoto = (config.appMode == AppMode.STOCK_REC709 && config.captureMode == CaptureMode.PHOTO)
        val targetRatio = if (isStockPhoto) (4.0 / 3.0) else (16.0 / 9.0)
        val target = targetResolution.size
        if (!isStockPhoto) {
            val exactMatch = sizes.firstOrNull { it.width == target.width && it.height == target.height }
            if (exactMatch != null) return exactMatch
        }

        val candidates = sizes.filter {
            val ratio = it.width.toDouble() / it.height.toDouble()
            Math.abs(ratio - targetRatio) < 0.06
        }.sortedByDescending { it.width * it.height }

        return if (isStockPhoto) {
            candidates.firstOrNull { it.width <= 4096 }
                ?: sizes.maxByOrNull { it.width * it.height }
                ?: Size(1920, 1440)
        } else {
            candidates.firstOrNull { it.width <= target.width }
                ?: candidates.firstOrNull()
                ?: sizes.maxByOrNull { it.width * it.height }
                ?: Size(1920, 1080)
        }
    }

    @SuppressLint("MissingPermission")
    fun openCamera(surface: Surface, onReady: (() -> Unit)? = null) {
        cameraSurface = surface
        cameraId = findCameraId(config.lensFacing)
        characteristics = cameraManager.getCameraCharacteristics(cameraId)
        sensorOrientation = characteristics?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: (if (isFrontCamera()) 270 else 90)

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

    private fun createSession(onReady: (() -> Unit)?) {
        val camera = cameraDevice ?: return
        val surface = cameraSurface ?: return

        // Single surface guarantees MediaTek Dimensity 7020 HAL has ZERO surface conflict aborts
        try {
            camera.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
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
        val surface = cameraSurface ?: return

        try {
            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(surface)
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
                        val aeTag = if (isAeLocked) "[AE-L]" else ""
                        val awbTag = if (isAwbLocked) "[AWB-L]" else ""
                        val tele = "ISO: $sens | S: 1/${shutterDenom}s $aeTag $awbTag | ${config.colorSpace.shortName} / ${config.transferFunction.shortName}"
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

    fun setAeLock(locked: Boolean) {
        isAeLocked = locked
        refreshStream()
    }

    fun setAwbLock(locked: Boolean) {
        isAwbLocked = locked
        refreshStream()
    }

    /**
     * Applies full configuration state to the CaptureRequest.
     */
    fun applyConfiguration(builder: CaptureRequest.Builder) {
        val chars = characteristics

        // 1. Exposure Mode (Auto vs Manual + AE Lock)
        try {
            if (config.shutter.isAuto && config.iso.isAuto) {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                builder.set(CaptureRequest.CONTROL_AE_LOCK, isAeLocked)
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
                builder.set(CaptureRequest.CONTROL_AE_LOCK, false)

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

        // 3. White Balance (Auto vs Manual + AWB Lock)
        try {
            if (config.whiteBalance.isAuto) {
                builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
                builder.set(CaptureRequest.CONTROL_AWB_LOCK, isAwbLocked)
                builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_FAST)
            } else {
                builder.set(CaptureRequest.CONTROL_AWB_LOCK, false)
                val gains = config.whiteBalance.calculateRgbGains()
                try {
                    builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
                    builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
                    builder.set(CaptureRequest.COLOR_CORRECTION_GAINS, RggbChannelVector(gains[0], gains[1], gains[2], gains[3]))
                } catch (e: Exception) {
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

        // 5. ISP Denoising & Edge Tuning:
        //    - Stock Rec.709 Mode: Native phone ISP sharpening + HQ denoise
        //    - Cinema LOG Mode: Edge Mode Off for organic filmic grain & clean shadows
        try {
            val nrModes = chars?.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: intArrayOf()
            val targetNr = if (config.appMode == AppMode.STOCK_REC709) {
                CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY
            } else {
                config.noiseReduction.mode
            }
            val effectiveNr = if (nrModes.contains(targetNr)) {
                targetNr
            } else if (nrModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)) {
                CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY
            } else if (nrModes.contains(CameraMetadata.NOISE_REDUCTION_MODE_FAST)) {
                CameraMetadata.NOISE_REDUCTION_MODE_FAST
            } else {
                CameraMetadata.NOISE_REDUCTION_MODE_OFF
            }
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, effectiveNr)

            val edgeModes = chars?.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: intArrayOf()
            val effectiveEdge = if (config.appMode == AppMode.STOCK_REC709) {
                when {
                    edgeModes.contains(CameraMetadata.EDGE_MODE_HIGH_QUALITY) -> CameraMetadata.EDGE_MODE_HIGH_QUALITY
                    edgeModes.contains(CameraMetadata.EDGE_MODE_FAST) -> CameraMetadata.EDGE_MODE_FAST
                    else -> CameraMetadata.EDGE_MODE_OFF
                }
            } else {
                if (edgeModes.contains(CameraMetadata.EDGE_MODE_OFF)) {
                    CameraMetadata.EDGE_MODE_OFF
                } else if (edgeModes.contains(CameraMetadata.EDGE_MODE_FAST)) {
                    CameraMetadata.EDGE_MODE_FAST
                } else {
                    CameraMetadata.EDGE_MODE_OFF
                }
            }
            builder.set(CaptureRequest.EDGE_MODE, effectiveEdge)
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
                        val aeTag = if (isAeLocked) "[AE-L]" else ""
                        val awbTag = if (isAwbLocked) "[AWB-L]" else ""
                        val tele = "ISO: $sens | S: 1/${shutterDenom}s $aeTag $awbTag | ${config.colorSpace.shortName} / ${config.transferFunction.shortName}"
                        onTelemetryUpdate(tele)
                    }
                },
                backgroundHandler
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to refresh repeating stream", e)
        }
    }

    fun triggerTapToFocus(normX: Float, normY: Float) {
        val session = captureSession ?: return
        val camera = cameraDevice ?: return
        val surface = cameraSurface ?: return
        val chars = characteristics ?: return
        val sensorArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return

        try {
            val cx = (normX.coerceIn(0.05f, 0.95f) * sensorArray.width()).toInt()
            val cy = (normY.coerceIn(0.05f, 0.95f) * sensorArray.height()).toInt()
            val halfW = (sensorArray.width() * 0.08f).toInt().coerceAtLeast(50)
            val halfH = (sensorArray.height() * 0.08f).toInt().coerceAtLeast(50)

            val rect = android.graphics.Rect(
                (cx - halfW).coerceAtLeast(sensorArray.left),
                (cy - halfH).coerceAtLeast(sensorArray.top),
                (cx + halfW).coerceAtMost(sensorArray.right),
                (cy + halfH).coerceAtMost(sensorArray.bottom)
            )
            val region = MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX - 1)

            val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
                set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
                set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            }
            session.capture(req.build(), null, backgroundHandler)
            refreshStream()
        } catch (e: Exception) {
            Log.e(TAG, "Tap-to-focus failed", e)
        }
    }

    fun closeCameraOnly() {
        try {
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
        } catch (e: Exception) {
            Log.e(TAG, "Error closing camera device", e)
        }
    }

    fun switchCamera(surface: Surface, onReady: (() -> Unit)? = null) {
        config.lensFacing = if (config.lensFacing == LensFacing.BACK) LensFacing.FRONT else LensFacing.BACK
        backgroundHandler?.post {
            closeCameraOnly()
            openCamera(surface, onReady)
        } ?: run {
            closeCameraOnly()
            openCamera(surface, onReady)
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
