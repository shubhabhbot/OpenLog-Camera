package com.openlog.camera

import android.util.Size
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Complete Camera Settings Specification matching MotionCam's capabilities,
 * tailored for high-performance recording on devices like the Vivo T4x (50MP sensor).
 */

enum class VideoResolution(val displayName: String, val size: Size) {
    UHD_4K("4K UHD (3840x2160)", Size(3840, 2160)),
    FHD_1080P("1080p FHD (1920x1080)", Size(1920, 1080)),
    HD_720P("720p HD (1280x720)", Size(1280, 720))
}

enum class VideoFrameRate(val fps: Int, val displayName: String) {
    FPS_24(24, "24 fps (Cinema)"),
    FPS_25(25, "25 fps (PAL)"),
    FPS_30(30, "30 fps (Standard)"),
    FPS_48(48, "48 fps (HFR)"),
    FPS_60(60, "60 fps (Smooth)")
}

enum class VideoCodecFormat(val mimeType: String, val bitDepth: Int, val displayName: String) {
    HEVC_10BIT("video/hevc", 10, "10-bit HEVC (H.265 Main 10)"),
    HEVC_8BIT("video/hevc", 8, "8-bit HEVC (H.265 Main)"),
    AVC_8BIT("video/avc", 8, "8-bit AVC (H.264 High)")
}

data class ShutterSpeed(
    val numerator: Int = 1,
    val denominator: Int = 60,
    val isAuto: Boolean = true
) {
    val nanoseconds: Long
        get() = if (denominator > 0) (1_000_000_000L * numerator) / denominator else 16_666_666L

    val displayText: String
        get() = if (isAuto) "Auto" else "$numerator/${denominator}s"
}

data class IsoSetting(
    val value: Int = 100,
    val isAuto: Boolean = true
) {
    val displayText: String
        get() = if (isAuto) "Auto" else "ISO $value"
}

data class FocusSetting(
    val distanceDiopters: Float = 0.0f, // 0.0f = infinity, higher = closer (macro)
    val isAuto: Boolean = true
) {
    val displayText: String
        get() = if (isAuto) "AF-C" else String.format("%.2f dpt", distanceDiopters)
}

data class WhiteBalanceSetting(
    val kelvin: Int = 5600, // 2000K to 10000K
    val tint: Int = 0,       // -50 (Green) to +50 (Magenta)
    val isAuto: Boolean = true
) {
    val displayText: String
        get() = if (isAuto) "AWB" else "${kelvin}K"

    /**
     * Converts Color Temperature (Kelvin) and Tint into normalized R, G, B gains
     * for manual Camera2 COLOR_CORRECTION_GAINS.
     */
    fun calculateRgbGains(): FloatArray {
        if (isAuto) return floatArrayOf(1.0f, 1.0f, 1.0f, 1.0f) // r, g_even, g_odd, b

        val temp = (kelvin / 100.0).coerceIn(20.0, 100.0)
        var red: Double
        var green: Double
        var blue: Double

        // Estimate Red
        if (temp <= 66.0) {
            red = 255.0
        } else {
            red = temp - 60.0
            red = 329.698727446 * (red.pow(-0.1332047592))
            red = red.coerceIn(0.0, 255.0)
        }

        // Estimate Green
        if (temp <= 66.0) {
            green = temp
            green = 99.4708025861 * Math.log(green) - 161.1195681661
        } else {
            green = temp - 60.0
            green = 288.1221695283 * (green.pow(-0.0755148492))
        }
        green = green.coerceIn(0.0, 255.0)

        // Apply tint adjustment to green
        green += (tint * -0.5)
        green = green.coerceIn(10.0, 255.0)

        // Estimate Blue
        if (temp >= 66.0) {
            blue = 255.0
        } else if (temp <= 19.0) {
            blue = 0.0
        } else {
            blue = temp - 10.0
            blue = 138.5177312231 * Math.log(blue) - 305.0447927307
            blue = blue.coerceIn(0.0, 255.0)
        }

        // Normalize gains (relative to green)
        val rGain = (255.0 / max(1.0, red)).toFloat() * 1.5f
        val gGain = 1.0f
        val bGain = (255.0 / max(1.0, blue)).toFloat() * 1.5f

        return floatArrayOf(rGain, gGain, gGain, bGain)
    }
}

data class ExposureCompensationSetting(
    val evStep: Float = 0.0f // -3.0 to +3.0 in EV
)

/**
 * Master State Holder encompassing all user-selectable settings.
 */
data class CameraConfiguration(
    var resolution: VideoResolution = VideoResolution.UHD_4K,
    var frameRate: VideoFrameRate = VideoFrameRate.FPS_30,
    var codecFormat: VideoCodecFormat = VideoCodecFormat.HEVC_10BIT,
    var logProfile: LogProfile = LogProfile.SONY_SLOG3,
    var bitrateBps: Int = 100_000_000, // 100 Mbps
    var shutter: ShutterSpeed = ShutterSpeed(1, 60, isAuto = true),
    var iso: IsoSetting = IsoSetting(100, isAuto = true),
    var focus: FocusSetting = FocusSetting(0.0f, isAuto = true),
    var whiteBalance: WhiteBalanceSetting = WhiteBalanceSetting(5600, 0, isAuto = true),
    var exposureCompensation: ExposureCompensationSetting = ExposureCompensationSetting(0.0f)
)
