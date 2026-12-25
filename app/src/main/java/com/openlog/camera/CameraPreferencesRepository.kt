package com.openlog.camera

import android.content.Context
import android.content.SharedPreferences
import android.util.Log

/**
 * Robust persistence layer for OpenLog Cinema Camera.
 * Saves and restores all user configurations across app launches.
 */
class CameraPreferencesRepository(context: Context) {
    private val TAG = "CameraPreferences"
    private val prefs: SharedPreferences = context.getSharedPreferences("openlog_camera_prefs", Context.MODE_PRIVATE)

    fun saveConfiguration(config: CameraConfiguration, isLogViewfinder: Boolean) {
        try {
            prefs.edit().apply {
                putString("KEY_APP_MODE", config.appMode.name)
                putString("KEY_CAPTURE_MODE", config.captureMode.name)
                putString("KEY_UI_ORIENTATION", config.uiOrientation.name)
                putString("KEY_RESOLUTION", config.resolution.name)
                putString("KEY_ASPECT_RATIO", config.aspectRatio.name)
                putString("KEY_FRAME_RATE", config.frameRate.name)
                putString("KEY_CODEC_FORMAT", config.codecFormat.name)
                putString("KEY_COLOR_SPACE", config.colorSpace.name)
                putString("KEY_TRANSFER_FUNC", config.transferFunction.name)
                putString("KEY_BITRATE", config.bitrate.name)
                putString("KEY_NOISE_REDUCTION", config.noiseReduction.name)

                // Shutter
                putBoolean("KEY_SHUTTER_AUTO", config.shutter.isAuto)
                putInt("KEY_SHUTTER_NUM", config.shutter.numerator)
                putInt("KEY_SHUTTER_DEN", config.shutter.denominator)

                // ISO
                putBoolean("KEY_ISO_AUTO", config.iso.isAuto)
                putInt("KEY_ISO_VAL", config.iso.value)

                // White Balance
                putBoolean("KEY_WB_AUTO", config.whiteBalance.isAuto)
                putInt("KEY_WB_KELVIN", config.whiteBalance.kelvin)
                putInt("KEY_WB_TINT", config.whiteBalance.tint)

                // Focus
                putBoolean("KEY_FOCUS_AUTO", config.focus.isAuto)
                putFloat("KEY_FOCUS_DIST", config.focus.distanceDiopters)

                // EV & Viewfinder
                putFloat("KEY_EV_STEP", config.exposureCompensation.evStep)
                putBoolean("KEY_VIEWFINDER_LOG", isLogViewfinder)

                apply()
            }
            Log.d(TAG, "Camera configuration persisted successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to persist camera configuration", e)
        }
    }

    fun loadConfiguration(target: CameraConfiguration): Boolean {
        if (!prefs.contains("KEY_RESOLUTION")) {
            return false
        }

        try {
            // Always default opening in Portrait and Rear Camera; restore Cinema LOG vs Stock 709 mode
            target.appMode = AppMode.CINEMA_LOG
            prefs.getString("KEY_APP_MODE", null)?.let {
                try { target.appMode = AppMode.valueOf(it) } catch (_: Exception) {}
            }
            target.uiOrientation = UiOrientation.PORTRAIT
            target.lensFacing = LensFacing.BACK

            prefs.getString("KEY_CAPTURE_MODE", null)?.let {
                try { target.captureMode = CaptureMode.valueOf(it) } catch (_: Exception) {}
            }
            prefs.getString("KEY_RESOLUTION", null)?.let {
                try { target.resolution = VideoResolution.valueOf(it) } catch (_: Exception) {}
            }
            prefs.getString("KEY_ASPECT_RATIO", null)?.let {
                try { target.aspectRatio = CinemaAspectRatio.valueOf(it) } catch (_: Exception) {}
            }
            prefs.getString("KEY_FRAME_RATE", null)?.let {
                try { target.frameRate = VideoFrameRate.valueOf(it) } catch (_: Exception) {}
            }
            prefs.getString("KEY_CODEC_FORMAT", null)?.let {
                try { target.codecFormat = VideoCodecFormat.valueOf(it) } catch (_: Exception) {}
            }
            prefs.getString("KEY_COLOR_SPACE", null)?.let {
                try { target.colorSpace = ColorSpaceGamut.valueOf(it) } catch (_: Exception) {}
            }
            prefs.getString("KEY_TRANSFER_FUNC", null)?.let {
                try { target.transferFunction = TransferFunction.valueOf(it) } catch (_: Exception) {}
            }
            prefs.getString("KEY_BITRATE", null)?.let {
                try { target.bitrate = VideoBitrate.valueOf(it) } catch (_: Exception) {}
            }
            prefs.getString("KEY_NOISE_REDUCTION", null)?.let {
                try { target.noiseReduction = CinemaNoiseReduction.valueOf(it) } catch (_: Exception) {}
            }

            val shutterAuto = prefs.getBoolean("KEY_SHUTTER_AUTO", true)
            val shutterNum = prefs.getInt("KEY_SHUTTER_NUM", 1)
            val shutterDen = prefs.getInt("KEY_SHUTTER_DEN", 60)
            target.shutter = ShutterSpeed(shutterNum, shutterDen, shutterAuto)

            val isoAuto = prefs.getBoolean("KEY_ISO_AUTO", true)
            val isoVal = prefs.getInt("KEY_ISO_VAL", 100)
            target.iso = IsoSetting(isoVal, isoAuto)

            val wbAuto = prefs.getBoolean("KEY_WB_AUTO", true)
            val wbK = prefs.getInt("KEY_WB_KELVIN", 5600)
            val wbTint = prefs.getInt("KEY_WB_TINT", 0)
            target.whiteBalance = WhiteBalanceSetting(wbK, wbTint, wbAuto)

            val focusAuto = prefs.getBoolean("KEY_FOCUS_AUTO", true)
            val focusDist = prefs.getFloat("KEY_FOCUS_DIST", 0f)
            target.focus = FocusSetting(focusDist, focusAuto)

            val ev = prefs.getFloat("KEY_EV_STEP", 0f)
            target.exposureCompensation = ExposureCompensationSetting(ev)

            Log.i(TAG, "Restored persisted configuration: ${target.resolution.shortName}, ${target.aspectRatio.shortName}, ${target.codecFormat.shortName}")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Error loading persisted camera configuration", e)
            return false
        }
    }

    fun isLogViewfinder(): Boolean = prefs.getBoolean("KEY_VIEWFINDER_LOG", true)
}
