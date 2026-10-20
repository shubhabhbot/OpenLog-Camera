package com.openlog.camera

import android.hardware.camera2.*
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.RggbChannelVector
import android.os.Handler
import android.util.Range
import android.util.Rational

/**
 * Manages runtime camera controls, applying user settings directly to Camera2 CaptureRequests.
 * Supports seamless switching between Auto and Manual for Shutter, ISO, Focus, White Balance, and EV.
 */
class CameraStateManager(
    private val characteristics: CameraCharacteristics,
    private val backgroundHandler: Handler
) {
    var config: CameraConfiguration = CameraConfiguration()
        private set

    /**
     * Updates capture request builder with current configuration settings.
     */
    fun applySettingsToBuilder(builder: CaptureRequest.Builder) {
        // 1. Exposure (Shutter Speed & ISO)
        if (config.shutter.isAuto && config.iso.isAuto) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            // Apply Exposure Compensation (EV) in Auto AE mode
            val evRange = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
            val evStepRational = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP) ?: Rational(1, 1)
            val stepVal = evStepRational.toFloat()
            if (stepVal > 0f) {
                val index = (config.exposureCompensation.evStep / stepVal).toInt().coerceIn(evRange.lower, evRange.upper)
                builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, index)
            }
        } else {
            // Manual Exposure Mode
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            
            // Manual Shutter Speed
            val shutterNs = config.shutter.nanoseconds
            val exposureRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            if (exposureRange != null) {
                builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, shutterNs.coerceIn(exposureRange.lower, exposureRange.upper))
            } else {
                builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, shutterNs)
            }

            // Manual ISO Sensitivity
            val isoVal = config.iso.value
            val isoRange = characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            if (isoRange != null) {
                builder.set(CaptureRequest.SENSOR_SENSITIVITY, isoVal.coerceIn(isoRange.lower, isoRange.upper))
            } else {
                builder.set(CaptureRequest.SENSOR_SENSITIVITY, isoVal)
            }
        }

        // 2. Focus
        if (config.focus.isAuto) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        } else {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            val minFocusDistance = characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 10.0f
            val distance = config.focus.distanceDiopters.coerceIn(0.0f, minFocusDistance)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, distance)
        }

        // 3. White Balance (Temperature & Tint)
        if (config.whiteBalance.isAuto) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_FAST)
        } else {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)

            val gains = config.whiteBalance.calculateRgbGains()
            val rggbVector = RggbChannelVector(gains[0], gains[1], gains[2], gains[3])
            builder.set(CaptureRequest.COLOR_CORRECTION_GAINS, rggbVector)
        }

        // 4. Target Frame Rate Range
        val fps = config.frameRate.fps
        builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(fps, fps))

        // 5. Sensor Raw Purity (bypassing artificial sharpening & NR)
        builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_OFF)
        builder.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
        builder.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_OFF)
    }

    /**
     * Dynamically updates settings and pushes a refreshed repeating request to the live session.
     */
    fun updateLiveSettings(
        session: CameraCaptureSession,
        builder: CaptureRequest.Builder,
        updateBlock: CameraConfiguration.() -> Unit
    ) {
        config.updateBlock()
        applySettingsToBuilder(builder)
        try {
            session.setRepeatingRequest(builder.build(), null, backgroundHandler)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
