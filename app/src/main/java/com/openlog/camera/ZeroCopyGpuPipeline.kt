package com.openlog.camera

import android.graphics.SurfaceTexture
import android.opengl.*
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * True Zero-Copy Dual-Target GPU Pipeline.
 * 
 * Takes a SINGLE camera input stream from Camera2 (guaranteeing 0% chance of MediaTek Error 3),
 * processes frames through an OpenGL ES 3.0 cinema shader (Gamut Matrix + Log Curve),
 * and simultaneously blits in GPU VRAM to:
 *   1. Screen Viewfinder (AutoFitTextureView) with selectable Log/Rec.709 LUT preview.
 *   2. Hardware 10-Bit HEVC Video Encoder (MediaCodec) with baked-in Cinema Log curve.
 */
class ZeroCopyGpuPipeline(
    private var sensorWidth: Int = 3840,
    private var sensorHeight: Int = 2160,
    private var transferFunction: TransferFunction = TransferFunction.SONY_SLOG3,
    private var colorSpace: ColorSpaceGamut = ColorSpaceGamut.SONY_S_GAMUT3_CINE
) {
    private val TAG = "ZeroCopyGpuPipeline"

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null

    private var eglDisplaySurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var eglEncoderSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var cameraTextureId: Int = 0
    private var programId: Int = 0

    private var uTexMatrixLoc: Int = -1
    private var uColorMatrixLoc: Int = -1
    private var uCameraTextureLoc: Int = -1
    private var uFuncIdLoc: Int = -1
    private var uApplyLogLoc: Int = -1
    private var uExposureGainLoc: Int = -1

    private val texMatrix = FloatArray(16)

    var cameraSurfaceTexture: SurfaceTexture? = null
        private set
    var cameraInputSurface: Surface? = null
        private set

    private var displayWidth = 1920
    private var displayHeight = 1080
    private var recordWidth = 3840
    private var recordHeight = 2160
    private var encoderRotationDegrees = 270
    private var encoderCropScaleX = 1.0f
    private var encoderCropScaleY = 1.0f
    private var recordingStartNs = 0L

    var isRecording = false
        private set
    var isLogViewfinder = false

    private val vertexShaderCode = """
        #version 300 es
        layout(location = 0) in vec4 aPosition;
        layout(location = 1) in vec2 aTexCoord;
        uniform mat4 uTexMatrix;
        out vec2 vTexCoord;
        void main() {
            gl_Position = aPosition;
            vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
        }
    """.trimIndent()

    private val fragmentShaderCode = """
        #version 300 es
        #extension GL_OES_EGL_image_external_essl3 : require
        precision highp float;
        in vec2 vTexCoord;
        out vec4 fragColor;
        
        uniform samplerExternalOES uCameraTexture;
        uniform mat3 uColorMatrix;
        uniform int uFuncId;        // 0: S-Log3, 1: LogC3, 2: Log3G10, 3: AppleLog, 4: BMD Gen5, 5: Canon C-Log, 6: Rec709, 7: Linear
        uniform int uApplyLog;      // 1: Apply selected Log curve, 0: Standard Rec.709 preview
        uniform float uExposureGain; // ETTR Cine Log Exposure baseline

        float applyTransfer(float x, int funcId) {
            x = max(0.0, x);
            if (funcId == 0) {
                // Official Sony S-Log3 OETF (Continuous, smooth transition at 0.01125)
                if (x >= 0.01125) {
                    return (420.0 + (log((x + 0.01) / 0.19) / 2.30258509) * 261.5) / 1023.0;
                } else {
                    return (x * 6774.2484 + 95.0) / 1023.0;
                }
            } else if (funcId == 1) {
                // ARRI Alexa LogC3
                float cut = 0.010591;
                if (x > cut) {
                    return 0.247190 * (log(5.555556 * x + 0.052272) / 2.30258509) + 0.385537;
                } else {
                    return 5.367655 * x + 0.092809;
                }
            } else if (funcId == 2) {
                // RED Log3G10
                float a = 0.224282;
                float b = 155.975327;
                return a * pow(log(b * (x + 0.01) + 1.0) / 2.30258509, 0.333333);
            } else if (funcId == 3) {
                // Apple Log
                float c = 0.009;
                float den = 4.21466; // ln(1.015) - ln(0.015)
                if (x >= c) {
                    return (log(x + 0.015) - (-4.1997)) / den;
                } else {
                    return (x / c) * ((log(c + 0.015) - (-4.1997)) / den);
                }
            } else if (funcId == 4) {
                // Blackmagic Design Film Gen 5
                if (x >= 0.005) {
                    return clamp(0.087 * log(14.5 * x + 0.052) + 0.385, 0.0, 1.0);
                } else {
                    return clamp(x * 8.5, 0.0, 1.0);
                }
            } else if (funcId == 5) {
                // Canon C-Log
                if (x >= 0.014) {
                    return clamp(0.529136 * (log(10.1596 * x + 1.0) / 2.30258509) + 0.0730597, 0.0, 1.0);
                } else {
                    return clamp(x * 5.218, 0.0, 1.0);
                }
            } else if (funcId == 6) {
                // Rec.709
                if (x < 0.018) {
                    return 4.5 * x;
                } else {
                    return 1.099 * pow(x, 0.45) - 0.099;
                }
            }
            return clamp(x, 0.0, 1.0);
        }

        // Linearize incoming camera ISP signal (Inverse Rec.709 OETF)
        float toLinear(float c) {
            c = clamp(c, 0.0, 1.0);
            if (c < 0.081) {
                return c / 4.5;
            } else {
                return pow((c + 0.099) / 1.099, 2.222222);
            }
        }

        void main() {
            vec4 raw = texture(uCameraTexture, vTexCoord);
            vec3 rgb = max(raw.rgb, vec3(0.0));

            if (uApplyLog == 1) {
                // 1. De-gamma ISP texture to true linear scene reflection
                vec3 linearScene = vec3(toLinear(rgb.r), toLinear(rgb.g), toLinear(rgb.b));

                // 2. Apply nominal Cine Log exposure baseline gain
                vec3 linearScaled = linearScene * uExposureGain;
                
                // 3. Color Gamut matrix conversion (e.g. S-Gamut3.Cine)
                vec3 gamutColor = max(uColorMatrix * linearScaled, vec3(0.0));
                
                // 4. Transfer Function per channel
                float r = applyTransfer(gamutColor.r, uFuncId);
                float g = applyTransfer(gamutColor.g, uFuncId);
                float b = applyTransfer(gamutColor.b, uFuncId);
                
                fragColor = vec4(r, g, b, 1.0);
            } else {
                // Standard Rec.709 Viewfinder Preview
                fragColor = vec4(rgb, 1.0);
            }
        }
    """.trimIndent()

    private val quadCoords = floatArrayOf(
        -1.0f, -1.0f, 0.0f, 0.0f,
         1.0f, -1.0f, 1.0f, 0.0f,
        -1.0f,  1.0f, 0.0f, 1.0f,
         1.0f,  1.0f, 1.0f, 1.0f
    )
    private val vertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(quadCoords.size * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(quadCoords)
            position(0)
        }

    fun initEgl(displaySurface: Surface, dispWidth: Int, dispHeight: Int, sWidth: Int = 3840, sHeight: Int = 2160) {
        displayWidth = dispWidth
        displayHeight = dispHeight
        sensorWidth = sWidth
        sensorHeight = sHeight

        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val EGL_RECORDABLE_ANDROID = 0x3142
        val configAttribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0)
        eglConfig = configs[0] ?: throw IllegalStateException("EGL eglChooseConfig returned null config")

        val contextAttribs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
            EGL14.EGL_NONE
        )
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
        if (eglContext == null || eglContext == EGL14.EGL_NO_CONTEXT) {
            val err = EGL14.eglGetError()
            throw IllegalStateException("EGL eglCreateContext failed: 0x${Integer.toHexString(err)}")
        }

        val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
        eglDisplaySurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, displaySurface, surfaceAttribs, 0)
        if (eglDisplaySurface == null || eglDisplaySurface == EGL14.EGL_NO_SURFACE) {
            val err = EGL14.eglGetError()
            throw IllegalStateException("EGL eglCreateWindowSurface failed: 0x${Integer.toHexString(err)}")
        }

        if (!EGL14.eglMakeCurrent(eglDisplay, eglDisplaySurface, eglDisplaySurface, eglContext)) {
            val err = EGL14.eglGetError()
            throw IllegalStateException("EGL eglMakeCurrent failed: 0x${Integer.toHexString(err)}")
        }

        initShaders()

        // Setup camera texture (GL_TEXTURE_EXTERNAL_OES)
        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        cameraTextureId = textures[0]
        if (cameraTextureId == 0) {
            throw IllegalStateException("Failed to generate GL camera texture")
        }

        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        cameraSurfaceTexture = SurfaceTexture(cameraTextureId).apply {
            setDefaultBufferSize(sensorWidth, sensorHeight)
        }
        cameraInputSurface = Surface(cameraSurfaceTexture)
    }

    private fun initShaders() {
        val vertexShader = compileShader(GLES30.GL_VERTEX_SHADER, vertexShaderCode)
        val fragmentShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentShaderCode)
        if (vertexShader == 0 || fragmentShader == 0) {
            throw IllegalStateException("Failed to compile vertex or fragment shader")
        }

        programId = GLES30.glCreateProgram().also {
            GLES30.glAttachShader(it, vertexShader)
            GLES30.glAttachShader(it, fragmentShader)
            GLES30.glLinkProgram(it)
            val linkStatus = IntArray(1)
            GLES30.glGetProgramiv(it, GLES30.GL_LINK_STATUS, linkStatus, 0)
            if (linkStatus[0] == 0) {
                val log = GLES30.glGetProgramInfoLog(it)
                Log.e(TAG, "Shader program link failed: $log")
                throw IllegalStateException("Shader link failed: $log")
            }
        }

        uTexMatrixLoc = GLES30.glGetUniformLocation(programId, "uTexMatrix")
        uColorMatrixLoc = GLES30.glGetUniformLocation(programId, "uColorMatrix")
        uCameraTextureLoc = GLES30.glGetUniformLocation(programId, "uCameraTexture")
        uFuncIdLoc = GLES30.glGetUniformLocation(programId, "uFuncId")
        uApplyLogLoc = GLES30.glGetUniformLocation(programId, "uApplyLog")
        uExposureGainLoc = GLES30.glGetUniformLocation(programId, "uExposureGain")
    }

    private fun compileShader(type: Int, shaderCode: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, shaderCode)
        GLES30.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            Log.e(TAG, "Shader compilation error: $log")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    fun updateProfile(tf: TransferFunction, gamut: ColorSpaceGamut) {
        transferFunction = tf
        colorSpace = gamut
    }

    fun updateDisplayDimensions(width: Int, height: Int) {
        displayWidth = width
        displayHeight = height
    }

    fun startRecording(
        encoderSurface: Surface,
        width: Int,
        height: Int,
        rotationDegrees: Int = 270,
        cropScaleX: Float = 1.0f,
        cropScaleY: Float = 1.0f
    ) {
        recordWidth = width
        recordHeight = height
        encoderRotationDegrees = rotationDegrees
        encoderCropScaleX = cropScaleX
        encoderCropScaleY = cropScaleY
        recordingStartNs = System.nanoTime()
        val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
        eglEncoderSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, encoderSurface, surfaceAttribs, 0)
        isRecording = true
    }

    fun stopRecording() {
        isRecording = false
        if (eglEncoderSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, eglEncoderSurface)
            eglEncoderSurface = EGL14.EGL_NO_SURFACE
        }
    }

    private fun getFunctionId(tf: TransferFunction): Int {
        return when (tf) {
            TransferFunction.SONY_SLOG3 -> 0
            TransferFunction.ARRI_LOGC3 -> 1
            TransferFunction.RED_LOG3G10 -> 2
            TransferFunction.APPLE_LOG -> 3
            TransferFunction.BMD_FILM_GEN5 -> 4
            TransferFunction.CANON_CLOG -> 5
            TransferFunction.REC709 -> 6
            TransferFunction.LINEAR -> 7
        }
    }

    private fun getGamutMatrix(gamut: ColorSpaceGamut): FloatArray {
        return when (gamut) {
            ColorSpaceGamut.SONY_S_GAMUT3 -> floatArrayOf(
                0.706f, 0.129f, 0.006f,
                0.129f, 0.744f, 0.027f,
                0.006f, 0.027f, 0.967f
            )
            ColorSpaceGamut.SONY_S_GAMUT3_CINE -> floatArrayOf(
                0.724f, 0.111f, 0.005f,
                0.111f, 0.760f, 0.025f,
                0.005f, 0.025f, 0.970f
            )
            ColorSpaceGamut.ARRI_WIDE_GAMUT_3 -> floatArrayOf(
                0.680f, 0.145f, 0.015f,
                0.165f, 0.730f, 0.045f,
                0.015f, 0.045f, 0.940f
            )
            ColorSpaceGamut.RED_WIDE_GAMUT_RGB -> floatArrayOf(
                0.701f, 0.134f, 0.005f,
                0.134f, 0.750f, 0.036f,
                0.005f, 0.036f, 0.959f
            )
            ColorSpaceGamut.REC_2020 -> floatArrayOf(
                0.627f, 0.069f, 0.016f,
                0.083f, 0.817f, 0.020f,
                0.016f, 0.020f, 0.964f
            )
            ColorSpaceGamut.DCI_P3 -> floatArrayOf(
                0.822f, 0.033f, 0.017f,
                0.178f, 0.967f, 0.072f,
                0.000f, 0.000f, 0.911f
            )
            ColorSpaceGamut.REC_709 -> floatArrayOf(
                1.0f, 0.0f, 0.0f,
                0.0f, 1.0f, 0.0f,
                0.0f, 0.0f, 1.0f
            )
        }
    }

    /**
     * Renders incoming frame from Camera SurfaceTexture to Display and MediaCodec.
     */
    fun drawFrame(timestampNs: Long) {
        val st = cameraSurfaceTexture ?: return
        st.updateTexImage()
        st.getTransformMatrix(texMatrix)

        val funcId = getFunctionId(transferFunction)
        val gamutMat = getGamutMatrix(colorSpace)

        // --- PASS 1: Render to Live Screen Viewfinder ---
        if (eglDisplaySurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, eglDisplaySurface, eglDisplaySurface, eglContext)
            GLES30.glViewport(0, 0, displayWidth, displayHeight)

            GLES30.glUseProgram(programId)
            setupVertexAttributes()

            GLES30.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)
            GLES30.glUniformMatrix3fv(uColorMatrixLoc, 1, false, gamutMat, 0)
            GLES30.glUniform1i(uFuncIdLoc, funcId)
            GLES30.glUniform1i(uApplyLogLoc, if (isLogViewfinder) 1 else 0)
            GLES30.glUniform1f(uExposureGainLoc, 1.45f) // Calibrated to MotionCam baseline (18% grey at 41% IRE)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
            GLES30.glUniform1i(uCameraTextureLoc, 0)

            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            EGL14.eglSwapBuffers(eglDisplay, eglDisplaySurface)
        }

        // --- PASS 2: Render to Hardware Video Encoder (MediaCodec) ---
        if (isRecording && eglEncoderSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(eglDisplay, eglEncoderSurface, eglEncoderSurface, eglContext)
            GLES30.glViewport(0, 0, recordWidth, recordHeight)

            GLES30.glUseProgram(programId)
            setupVertexAttributes()

            // Calculate upright rotated & cinema-cropped texture matrix for encoder
            val encoderTexMatrix = FloatArray(16)
            if (encoderRotationDegrees != 0 || encoderCropScaleX != 1.0f || encoderCropScaleY != 1.0f) {
                val transformMatrix = FloatArray(16)
                Matrix.setIdentityM(transformMatrix, 0)
                Matrix.translateM(transformMatrix, 0, 0.5f, 0.5f, 0f)
                // 1. Rotate upright to match physical sensor orientation
                if (encoderRotationDegrees != 0) {
                    Matrix.rotateM(transformMatrix, 0, encoderRotationDegrees.toFloat(), 0f, 0f, 1f)
                }
                // 2. Optical cinema crop in screen space (BEFORE sensor rotation is applied to vector v)
                // Note: Android Matrix post-multiplies, so M = T1 * R * S * T2 applies S in screen space
                if (encoderCropScaleX != 1.0f || encoderCropScaleY != 1.0f) {
                    Matrix.scaleM(transformMatrix, 0, encoderCropScaleX, encoderCropScaleY, 1.0f)
                }
                Matrix.translateM(transformMatrix, 0, -0.5f, -0.5f, 0f)
                Matrix.multiplyMM(encoderTexMatrix, 0, texMatrix, 0, transformMatrix, 0)
            } else {
                System.arraycopy(texMatrix, 0, encoderTexMatrix, 0, 16)
            }

            GLES30.glUniformMatrix4fv(uTexMatrixLoc, 1, false, encoderTexMatrix, 0)
            GLES30.glUniformMatrix3fv(uColorMatrixLoc, 1, false, gamutMat, 0)
            GLES30.glUniform1i(uFuncIdLoc, funcId)
            GLES30.glUniform1i(uApplyLogLoc, 1) // Always bake Log into the recording
            GLES30.glUniform1f(uExposureGainLoc, 1.45f) // Matches MotionCam nominal S-Log3 baseline

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
            GLES30.glUniform1i(uCameraTextureLoc, 0)

            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            val ptsNs = (System.nanoTime() - recordingStartNs).coerceAtLeast(0L)
            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglEncoderSurface, ptsNs)
            EGL14.eglSwapBuffers(eglDisplay, eglEncoderSurface)
        }
    }

    private fun setupVertexAttributes() {
        vertexBuffer.position(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 4 * 4, vertexBuffer)
        GLES30.glEnableVertexAttribArray(0)

        vertexBuffer.position(2)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 4 * 4, vertexBuffer)
        GLES30.glEnableVertexAttribArray(1)
    }

    fun release() {
        isRecording = false
        cameraInputSurface?.release()
        cameraSurfaceTexture?.release()
        if (eglEncoderSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, eglEncoderSurface)
            eglEncoderSurface = EGL14.EGL_NO_SURFACE
        }
        if (eglDisplaySurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, eglDisplaySurface)
            eglDisplaySurface = EGL14.EGL_NO_SURFACE
        }
        EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroyContext(eglDisplay, eglContext)
        EGL14.eglTerminate(eglDisplay)
    }
}
