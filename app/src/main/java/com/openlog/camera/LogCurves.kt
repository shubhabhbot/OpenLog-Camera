package com.openlog.camera

import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/**
 * Mathematical implementations of industry-standard Log curves and real-time LUT generators.
 * Reconstructed clean-room from camera sensor transfer function principles.
 */
object LogCurves {

    /**
     * Sony S-Log3 Optical-Electronic Transfer Function (OETF).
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
     * ARRI Alexa LogC3 (EI 800 nominal).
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
     * Blackmagic Design Film Gen 5 curve.
     */
    fun linearToBmdGen5(x: Float): Float {
        val linear = max(0.0f, x)
        val a = 0.087f
        val b = 14.5f
        val c = 0.052f
        return if (linear >= 0.005f) {
            (a * ln(b * linear + c) + 0.385f).coerceIn(0.0f, 1.0f)
        } else {
            (linear * 8.5f).coerceIn(0.0f, 1.0f)
        }
    }

    /**
     * Canon C-Log specification.
     */
    fun linearToCanonCLog(x: Float): Float {
        val linear = max(0.0f, x)
        return if (linear >= 0.014f) {
            (0.529136f * log10(10.1596f * linear + 1.0f) + 0.0730597f).coerceIn(0.0f, 1.0f)
        } else {
            (linear * 5.218f).coerceIn(0.0f, 1.0f)
        }
    }

    /**
     * Standard Rec.709 OETF.
     */
    fun linearToRec709(x: Float): Float {
        val linear = max(0.0f, x)
        return if (linear < 0.018f) {
            4.5f * linear
        } else {
            1.099f * linear.pow(0.45f) - 0.099f
        }
    }

    /**
     * Generates a 1D Lookup Table (LUT) with [tableSize] entries for instantaneous O(1) transformation.
     */
    fun generate1DLut(transferFunction: TransferFunction, tableSize: Int = 4096): FloatArray {
        val lut = FloatArray(tableSize)
        val step = 1.0f / (tableSize - 1)
        for (i in 0 until tableSize) {
            val linearInput = i * step
            lut[i] = when (transferFunction) {
                TransferFunction.SONY_SLOG3 -> linearToSLog3(linearInput)
                TransferFunction.ARRI_LOGC3 -> linearToLogC3(linearInput)
                TransferFunction.RED_LOG3G10 -> linearToLog3G10(linearInput)
                TransferFunction.APPLE_LOG -> linearToAppleLog(linearInput)
                TransferFunction.BMD_FILM_GEN5 -> linearToBmdGen5(linearInput)
                TransferFunction.CANON_CLOG -> linearToCanonCLog(linearInput)
                TransferFunction.REC709 -> linearToRec709(linearInput)
                TransferFunction.LINEAR -> linearInput.coerceIn(0.0f, 1.0f)
            }
        }
        return lut
    }
}
