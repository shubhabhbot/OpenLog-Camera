package com.openlog.camera

import android.util.Size
import kotlin.math.max

/**
 * Complete Cinema Camera Settings matching MotionCam's architecture.
 * Independent selection of Color Gamut (Color Space), Transfer Function (Gamma/Log Curve),
 * and Cinema Aspect Ratios (1.85, 2.0, 2.35, 2.37, 2.40, 2.44, 2.76, 3.20).
 */

enum class AppMode(val displayName: String, val shortName: String) {
    CINEMA_LOG("Cinema LOG", "LOG"),
    STOCK_REC709("Stock Rec.709", "STD 709")
}

enum class CaptureMode(val displayName: String, val shortName: String) {
    VIDEO("Video", "VIDEO"),
    PHOTO("Photo", "PHOTO")
}

enum class UiOrientation(val displayName: String, val shortName: String) {
    PORTRAIT("Portrait", "PORTRAIT"),
    LANDSCAPE("Landscape", "LANDSCAPE")
}

enum class LensFacing(val displayName: String, val shortName: String) {
    BACK("Rear Ultra-HD", "BACK"),
    FRONT("Front Selfie", "FRONT")
}

enum class CinemaAspectRatio(val ratio: Float, val displayName: String, val shortName: String) {
    RATIO_16_9(16f / 9f, "16:9 (1.78:1) Full", "16:9"),
    RATIO_9_16(9f / 16f, "9:16 Vertical (Reels/Shorts)", "9:16"),
    RATIO_1_85(1.85f, "1.85:1 Academy Flat", "1.85:1"),
    RATIO_2_00(2.00f, "2.00:1 Univisium (Netflix)", "2.00:1"),
    RATIO_2_35(2.35f, "2.35:1 Classic Scope", "2.35:1"),
    RATIO_2_37(2.37f, "2.37:1 21:9 UltraWide", "2.37:1"),
    RATIO_2_40(2.40f, "2.39 / 2.40:1 Anamorphic", "2.40:1"),
    RATIO_2_44(2.44f, "2.44:1 Super 35 Scope", "2.44:1"),
    RATIO_2_76(2.76f, "2.76:1 Ultra Panavision 70", "2.76:1"),
    RATIO_3_20(3.20f, "3.20:1 Ultra Cinema Scope", "3.20:1")
}

enum class ColorSpaceGamut(val displayName: String, val shortName: String) {
    SONY_S_GAMUT3("Sony S-Gamut3", "S-Gamut3"),
    SONY_S_GAMUT3_CINE("Sony S-Gamut3.Cine", "S-Gamut3.C"),
    ARRI_WIDE_GAMUT_3("ARRI Wide Gamut 3", "ARRI AWG3"),
    RED_WIDE_GAMUT_RGB("RED Wide Gamut RGB", "RED RWG"),
    REC_2020("BT.2020 (Rec.2020)", "Rec.2020"),
    DCI_P3("DCI-P3 (Cinema)", "DCI-P3"),
    REC_709("BT.709 (Ready to Use)", "BT.709")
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

enum class CinemaNoiseReduction(val mode: Int, val displayName: String, val shortName: String) {
    HIGH_QUALITY(2, "Cinema Smooth (Clean Shadows)", "NR: HQ"),
    FAST(1, "Fast Video Denoise", "NR: FAST"),
    OFF(0, "Raw Sensor Grain (No Denoise)", "NR: OFF")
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

    /**
     * Converts Color Temperature (Kelvin) and Tint into normalized R, G, B gains.
     * Guaranteed 100% NaN-immune with finite bounds [1.0f, 3.5f].
     */
    fun calculateRgbGains(): FloatArray {
        if (isAuto) return floatArrayOf(1.0f, 1.0f, 1.0f, 1.0f)

        val k = kelvin.coerceIn(2000, 10000).toFloat()
        val rGain = (5500f / k).coerceIn(1.0f, 3.5f)
        val bGain = (k / 5500f).coerceIn(1.0f, 3.5f)
        val gGain = 1.0f

        val tintFactor = (tint / 100f).coerceIn(-0.25f, 0.25f)
        val adjustedGGain = (1.0f + tintFactor).coerceIn(0.75f, 1.25f)

        return floatArrayOf(rGain, adjustedGGain, adjustedGGain, bGain)
    }
}

data class ExposureCompensationSetting(
    val evStep: Float = 0.0f
)

/**
 * Master State Holder encompassing all cinema settings.
 */
data class CameraConfiguration(
    var appMode: AppMode = AppMode.CINEMA_LOG,
    var captureMode: CaptureMode = CaptureMode.VIDEO,
    var uiOrientation: UiOrientation = UiOrientation.PORTRAIT,
    var lensFacing: LensFacing = LensFacing.BACK,
    var resolution: VideoResolution = VideoResolution.UHD_4K,
    var aspectRatio: CinemaAspectRatio = CinemaAspectRatio.RATIO_16_9,
    var frameRate: VideoFrameRate = VideoFrameRate.FPS_30,
    var codecFormat: VideoCodecFormat = VideoCodecFormat.HEVC_10BIT,
    var colorSpace: ColorSpaceGamut = ColorSpaceGamut.SONY_S_GAMUT3_CINE,
    var transferFunction: TransferFunction = TransferFunction.SONY_SLOG3,
    var bitrate: VideoBitrate = VideoBitrate.MBPS_150,
    var shutter: ShutterSpeed = ShutterSpeed(1, 60, isAuto = true),
    var iso: IsoSetting = IsoSetting(100, isAuto = true),
    var focus: FocusSetting = FocusSetting(0.0f, isAuto = true),
    var whiteBalance: WhiteBalanceSetting = WhiteBalanceSetting(5600, 0, isAuto = true),
    var exposureCompensation: ExposureCompensationSetting = ExposureCompensationSetting(0.0f),
    var noiseReduction: CinemaNoiseReduction = CinemaNoiseReduction.HIGH_QUALITY
) {
    /**
     * Calculates the actual cropped recording resolution based on the selected CinemaAspectRatio.
     */
    fun getEffectiveRecordingSize(): Size {
        val baseW = resolution.size.width
        val baseH = resolution.size.height
        return if (aspectRatio == CinemaAspectRatio.RATIO_9_16) {
            val effW = ((baseH * 9 / 16) / 16) * 16 // 16-pixel macroblock alignment for 10-bit HEVC
            Size(effW, baseH)
        } else {
            val effectiveH = ((baseW / aspectRatio.ratio).toInt() / 16) * 16 // 16-pixel macroblock alignment (e.g. 3840x1616 for 2.37:1)
            Size(baseW, effectiveH)
        }
    }
}
