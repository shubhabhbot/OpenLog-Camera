package com.openlog.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface

/**
 * Camera2 RAW streaming pipeline inspired by MotionCam's clean architecture.
 * Streams RAW_SENSOR (10-bit / 12-bit / 14-bit Bayer) directly from hardware.
 */
class Camera2RawPipeline(
    private val context: Context,
    private val cameraManager: CameraManager,
    private val onRawFrameAvailable: (imageReader: ImageReader) -> Unit
) {
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var rawImageReader: ImageReader? = null
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    // Manual camera parameters (mirrors NativeCameraStartupSettings)
    var iso: Int = 100
    var exposureTimeNs: Long = 1000000000L / 60L // 1/60s default
    var focusDistance: Float = 0.0f             // 0.0f = infinity
    var isAwbLocked: Boolean = false
    var isAeLocked: Boolean = false

    fun startBackgroundThread() {
        backgroundThread = HandlerThread("CameraBackgroundThread").also { it.start() }
        backgroundHandler = Handler(backgroundThread!!.looper)
    }

    fun stopBackgroundThread() {
        backgroundThread?.quitSafely()
        try {
            backgroundThread?.join()
            backgroundThread = null
            backgroundHandler = null
        } catch (e: InterruptedException) {
            e.printStackTrace()
        }
    }

    /**
     * Finds the primary camera supporting RAW sensor output.
     */
    fun findRawCapableCameraId(): String? {
        for (cameraId in cameraManager.cameraIdList) {
            val characteristics = cameraManager.getCameraCharacteristics(cameraId)
            val capabilities = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            val hasRaw = capabilities?.contains(
                CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW
            ) == true

            val facing = characteristics.get(CameraCharacteristics.LENS_FACING)
            if (hasRaw && facing == CameraCharacteristics.LENS_FACING_BACK) {
                return cameraId
            }
        }
        return null
    }

    /**
     * Gets maximum RAW stream size for the selected camera.
     */
    fun getRawStreamSize(cameraId: String): Size {
        val characteristics = cameraManager.getCameraCharacteristics(cameraId)
        val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val rawSizes = map?.getOutputSizes(ImageFormat.RAW_SENSOR) ?: emptyArray()
        return rawSizes.maxByOrNull { it.width * it.height } ?: Size(3840, 2160)
    }

    @SuppressLint("MissingPermission")
    fun openCamera(cameraId: String, previewSurface: Surface) {
        val rawSize = getRawStreamSize(cameraId)
        rawImageReader = ImageReader.newInstance(
            rawSize.width,
            rawSize.height,
            ImageFormat.RAW_SENSOR,
            5 // Internal ring buffer size to avoid frame drop
        ).apply {
            setOnImageAvailableListener({ reader ->
                onRawFrameAvailable(reader)
            }, backgroundHandler)
        }

        cameraManager.openCamera(cameraId, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                cameraDevice = camera
                startRawCaptureSession(previewSurface)
            }

            override fun onDisconnected(camera: CameraDevice) {
                camera.close()
                cameraDevice = null
            }

            override fun onError(camera: CameraDevice, error: Int) {
                camera.close()
                cameraDevice = null
            }
        }, backgroundHandler)
    }

    private fun startRawCaptureSession(previewSurface: Surface) {
        val camera = cameraDevice ?: return
        val rawSurface = rawImageReader?.surface ?: return

        camera.createCaptureSession(
            listOf(previewSurface, rawSurface),
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    val requestBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                        addTarget(previewSurface)
                        addTarget(rawSurface)

                        // Manual Sensor Controls
                        set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                        set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                        set(CaptureRequest.SENSOR_SENSITIVITY, iso)
                        set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureTimeNs)
                        set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                        set(CaptureRequest.LENS_FOCUS_DISTANCE, focusDistance)

                        // Disable OEM processing/noise reduction for pure raw frames
                        set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_OFF)
                        set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
                        set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_OFF)
                    }

                    session.setRepeatingRequest(requestBuilder.build(), null, backgroundHandler)
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {}
            },
            backgroundHandler
        )
    }

    fun close() {
        captureSession?.close()
        captureSession = null
        cameraDevice?.close()
        cameraDevice = null
        rawImageReader?.close()
        rawImageReader = null
        stopBackgroundThread()
    }
}
