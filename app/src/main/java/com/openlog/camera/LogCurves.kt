package com.openlog.camera

import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/**
 * Mathematical implementations of industry standard Log curves and real-time LUT generators.
 * Reconstructed clean-room from camera sensor transfer function principles.
 */
enum class LogProfile {
    SONY_SLOG3,
    ARRI_LOGC3,
    RED_LOG3G10,
    APPLE_LOG,
    REC709_LINEAR
}

object LogCurves {

    /**
     * Sony S-Log3 Optical-Electronic Transfer Function (OETF).
     * Maps normalized linear sensor irradiance x in [0.0, 1.0+] to normalized S-Log3 signal.
     */
    fun linearToSLog3(x: Float): Float {
        val linear = max(0.0f, x)
        return if (linear >= 0.01125000f) {
            (420.0f + log10((linear + 0.01f) / (0.18f + 0.01f)) * 261.5f) / 1023.0f
        } else {
            (linear * (171.2102946929f / 0.01125000f) + 95.0f) / 1023.0f
        }
    }

    /**
     * ARRI Alexa LogC (EI 800 nominal).
     */
    fun linearToLogC3(x: Float): Float {
        val cut = 0.010591f
        val a = 5.555556f
        val b = 0.052272f
        val c = 0.247190f
        val d = 0.385537f
        val e = 5.367655f
        val f = 0.092809f

        val linear = max(0.0f, x)
        return if (linear > cut) {
            c * log10(a * linear + b) + d
        } else {
            e * linear + f
        }
    }

    /**
     * RED Log3G10 formula.
     */
    fun linearToLog3G10(x: Float): Float {
        val a = 0.224282f
        val b = 155.975327f
        val c = 0.01f
        val g = 3.0f

        val linear = max(0.0f, x)
        return if (linear >= 0.0f) {
            a * log10(b * (linear + c) + 1.0f).pow(1.0f / g)
        } else {
            -a * log10(-b * (linear - c) + 1.0f).pow(1.0f / g)
        }
    }

    /**
     * Apple Log (iPhone 15 Pro / iOS 17 specification).
     */
    fun linearToAppleLog(x: Float): Float {
        val c = 0.009f
        val linear = max(0.0f, x)
        return if (linear >= c) {
            (ln(linear + 0.015f) - ln(0.015f)) / (ln(1.0f + 0.015f) - ln(0.015f))
        } else {
            (linear / c) * ((ln(c + 0.015f) - ln(0.015f)) / (ln(1.0f + 0.015f) - ln(0.015f)))
        }
    }

    /**
     * Generates a 1D Lookup Table (LUT) with [tableSize] entries for instantaneous O(1) transformation.
     * MotionCam uses pre-baked LUTs (`transferFuncLut`) to achieve real-time frame rates.
     */
    fun generate1DLut(profile: LogProfile, tableSize: Int = 4096): FloatArray {
        val lut = FloatArray(tableSize)
        val step = 1.0f / (tableSize - 1)
        for (i in 0 until tableSize) {
            val linearInput = i * step
            lut[i] = when (profile) {
                LogProfile.SONY_SLOG3 -> linearToSLog3(linearInput)
                LogProfile.ARRI_LOGC3 -> linearToLogC3(linearInput)
                LogProfile.RED_LOG3G10 -> linearToLog3G10(linearInput)
                LogProfile.APPLE_LOG -> linearToAppleLog(linearInput)
                LogProfile.REC709_LINEAR -> linearInput.coerceIn(0.0f, 1.0f)
            }
        }
        return lut
    }
}
