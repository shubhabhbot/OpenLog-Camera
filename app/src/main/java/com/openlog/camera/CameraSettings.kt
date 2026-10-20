package com.openlog.camera

import android.util.Size
import kotlin.math.max
import kotlin.math.pow

/**
 * Complete Cinema Camera Settings matching MotionCam's architecture.
 * Independent selection of Color Gamut (Color Space) and Transfer Function (Gamma/Log Curve).
 */

enum class ColorSpaceGamut(val displayName: String, val shortName: String) {
    SONY_S_GAMUT3("Sony S-Gamut3", "S-Gamut3"),
    SONY_S_GAMUT3_CINE("Sony S-Gamut3.Cine", "S-Gamut3.C"),
    ARRI_WIDE_GAMUT_3("ARRI Wide Gamut 3", "ARRI AWG3"),
    RED_WIDE_GAMUT_RGB("RED Wide Gamut RGB", "RED RWG"),
    REC_2020("BT.2020 (Rec.2020)", "Rec.2020"),
    DCI_P3("DCI-P3 (Cinema)", "DCI-P3"),
    REC_709("Rec.709 (HD Broadcast)", "Rec.709")
}

enum class TransferFunction(val displayName: String, val shortName: String) {
    SONY_SLOG3("Sony S-Log3", "S-Log3"),
    ARRI_LOGC3("ARRI LogC3 (Alexa)", "LogC3"),
    RED_LOG3G10("RED Log3G10", "Log3G10"),
    APPLE_LOG("Apple Log (ProRes)", "Apple Log"),
    BMD_FILM_GEN5("Blackmagic Film Gen 5", "BMD Gen5"),
    CANON_CLOG("Canon C-Log", "C-Log"),
    REC709("Rec.709 Gamma", "Rec.709"),
    LINEAR("Linear (Raw Uncompressed)", "Linear")
}

enum class VideoResolution(val displayName: String, val shortName: String, val size: Size) {
    DCI_4K("4K DCI (4096x2160)", "4K DCI", Size(4096, 2160)),
    UHD_4K("4K UHD (3840x2160)", "4K UHD", Size(3840, 2160)),
    QHD_3_2K("3.2K (3200x1800)", "3.2K", Size(3200, 1800)),
    QHD_1440P("1440p QHD (2560x1440)", "1440p", Size(2560, 1440)),
    FHD_1080P("1080p FHD (1920x1080)", "1080p", Size(1920, 1080)),
    HD_720P("720p HD (1280x720)", "720p", Size(1280, 720))
}

enum class VideoFrameRate(val fps: Int, val displayName: String, val shortName: String) {
    FPS_24(24, "24 fps (Cinema)", "24 FPS"),
    FPS_25(25, "25 fps (PAL)", "25 FPS"),
    FPS_30(30, "30 fps (Standard)", "30 FPS"),
    FPS_48(48, "48 fps (Cinema HFR)", "48 FPS"),
    FPS_50(50, "50 fps (PAL HFR)", "50 FPS"),
    FPS_60(60, "60 fps (Smooth)", "60 FPS")
}

enum class VideoBitrate(val bps: Int, val displayName: String, val shortName: String) {
    MBPS_50(50_000_000, "50 Mbps (Efficient)", "50 Mbps"),
    MBPS_75(75_000_000, "75 Mbps (Standard)", "75 Mbps"),
    MBPS_100(100_000_000, "100 Mbps (High Quality)", "100 Mbps"),
    MBPS_150(150_000_000, "150 Mbps (Cinema Master)", "150 Mbps"),
    MBPS_200(200_000_000, "200 Mbps (Pro Intra)", "200 Mbps"),
    MBPS_300(300_000_000, "300 Mbps (Extreme)", "300 Mbps"),
    MBPS_400(400_000_000, "400 Mbps (Uncompressed Grade)", "400 Mbps")
}

enum class VideoCodecFormat(val mimeType: String, val bitDepth: Int, val displayName: String, val shortName: String) {
    HEVC_10BIT("video/hevc", 10, "10-bit HEVC (H.265 Main 10)", "10-BIT HEVC"),
    HEVC_8BIT("video/hevc", 8, "8-bit HEVC (H.265 Main)", "8-BIT HEVC"),
    AVC_8BIT("video/avc", 8, "8-bit AVC (H.264 High)", "8-BIT AVC")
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
    val distanceDiopters: Float = 0.0f,
    val isAuto: Boolean = true
) {
    val displayText: String
        get() = if (isAuto) "AF-C" else String.format("%.2f dpt", distanceDiopters)
}

data class WhiteBalanceSetting(
    val kelvin: Int = 5600,
    val tint: Int = 0,
    val isAuto: Boolean = true
) {
    val displayText: String
        get() = if (isAuto) "AWB" else "${kelvin}K"

    fun calculateRgbGains(): FloatArray {
        if (isAuto) return floatArrayOf(1.0f, 1.0f, 1.0f, 1.0f)

        val temp = (kelvin / 100.0).coerceIn(20.0, 100.0)
        var red: Double
        var green: Double
        var blue: Double

        if (temp <= 66.0) {
            red = 255.0
        } else {
            red = temp - 60.0
            red = 329.698727446 * (red.pow(-0.1332047592))
            red = red.coerceIn(0.0, 255.0)
        }

        if (temp <= 66.0) {
            green = temp
            green = 99.4708025861 * Math.log(green) - 161.1195681661
        } else {
            green = temp - 60.0
            green = 288.1221695283 * (green.pow(-0.0755148492))
        }
        green = green.coerceIn(0.0, 255.0)

        green += (tint * -0.5)
        green = green.coerceIn(10.0, 255.0)

        if (temp >= 66.0) {
            blue = 255.0
        } else if (temp <= 19.0) {
            blue = 0.0
        } else {
            blue = temp - 10.0
            blue = 138.5177312231 * Math.log(blue) - 305.0447927307
            blue = blue.coerceIn(0.0, 255.0)
        }

        val rGain = (255.0 / max(1.0, red)).toFloat() * 1.5f
        val gGain = 1.0f
        val bGain = (255.0 / max(1.0, blue)).toFloat() * 1.5f

        return floatArrayOf(rGain, gGain, gGain, bGain)
    }
}

data class ExposureCompensationSetting(
    val evStep: Float = 0.0f
)

/**
 * Master State Holder encompassing all cinema settings.
 */
data class CameraConfiguration(
    var resolution: VideoResolution = VideoResolution.UHD_4K,
    var frameRate: VideoFrameRate = VideoFrameRate.FPS_30,
    var codecFormat: VideoCodecFormat = VideoCodecFormat.HEVC_10BIT,
    var colorSpace: ColorSpaceGamut = ColorSpaceGamut.SONY_S_GAMUT3,
    var transferFunction: TransferFunction = TransferFunction.SONY_SLOG3,
    var bitrate: VideoBitrate = VideoBitrate.MBPS_100,
    var shutter: ShutterSpeed = ShutterSpeed(1, 60, isAuto = true),
    var iso: IsoSetting = IsoSetting(100, isAuto = true),
    var focus: FocusSetting = FocusSetting(0.0f, isAuto = true),
    var whiteBalance: WhiteBalanceSetting = WhiteBalanceSetting(5600, 0, isAuto = true),
    var exposureCompensation: ExposureCompensationSetting = ExposureCompensationSetting(0.0f)
)
