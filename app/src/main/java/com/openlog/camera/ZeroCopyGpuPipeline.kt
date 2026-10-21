package com.openlog.camera

import android.graphics.SurfaceTexture
import android.opengl.*
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * High-performance Zero-Copy GPU Pipeline.
 * Connects Camera2 sensor stream directly to MediaCodec encoder surface in GPU VRAM.
 * Applies Color Gamut 3x3 Matrix and 4096-entry 1D Transfer Function (Log Curve) in real-time.
 */
class ZeroCopyGpuPipeline(
    private val width: Int = 3840,
    private val height: Int = 2160,
    private var transferFunction: TransferFunction = TransferFunction.SONY_SLOG3,
    private var colorSpace: ColorSpaceGamut = ColorSpaceGamut.SONY_S_GAMUT3
) {
    private val TAG = "ZeroCopyGpuPipeline"

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE

    private var cameraTextureId: Int = 0
    private var lutTextureId: Int = 0
    private var programId: Int = 0

    private var uTexMatrixLoc: Int = -1
    private var uColorMatrixLoc: Int = -1
    private var uCameraTextureLoc: Int = -1
    private var uLogLutTextureLoc: Int = -1

    private val texMatrix = FloatArray(16)

    var cameraSurfaceTexture: SurfaceTexture? = null
        private set
    var cameraInputSurface: Surface? = null
        private set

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
        uniform sampler2D uLogLutTexture;
        uniform mat3 uColorMatrix;

        void main() {
            vec4 rawColor = texture(uCameraTexture, vTexCoord);
            vec3 linearColor = rawColor.rgb;
            
            // 1. Color Gamut Matrix Transformation
            vec3 gamutColor = uColorMatrix * linearColor;
            
            // 2. Transfer Function 1D LUT lookup (Maps linear light to Cine Log)
            float r = texture(uLogLutTexture, vec2(clamp(gamutColor.r, 0.0, 1.0), 0.5)).r;
            float g = texture(uLogLutTexture, vec2(clamp(gamutColor.g, 0.0, 1.0), 0.5)).r;
            float b = texture(uLogLutTexture, vec2(clamp(gamutColor.b, 0.0, 1.0), 0.5)).r;
            
            fragColor = vec4(r, g, b, 1.0);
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

    fun initEgl(encoderSurface: Surface) {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val configAttribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0)

        val contextAttribs = intArrayOf(
            EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
            EGL14.EGL_NONE
        )
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, contextAttribs, 0)

        val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], encoderSurface, surfaceAttribs, 0)
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

        initShaders()

        // Setup textures
        val textures = IntArray(2)
        GLES30.glGenTextures(2, textures, 0)
        cameraTextureId = textures[0]
        lutTextureId = textures[1]

        // Camera input texture (GL_TEXTURE_EXTERNAL_OES)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

        cameraSurfaceTexture = SurfaceTexture(cameraTextureId).apply {
            setDefaultBufferSize(width, height)
        }
        cameraInputSurface = Surface(cameraSurfaceTexture)

        // Upload initial 1D LUT into GPU memory
        uploadLogLut(transferFunction)
    }

    private fun initShaders() {
        val vertexShader = compileShader(GLES30.GL_VERTEX_SHADER, vertexShaderCode)
        val fragmentShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentShaderCode)

        programId = GLES30.glCreateProgram().also {
            GLES30.glAttachShader(it, vertexShader)
            GLES30.glAttachShader(it, fragmentShader)
            GLES30.glLinkProgram(it)
        }

        uTexMatrixLoc = GLES30.glGetUniformLocation(programId, "uTexMatrix")
        uColorMatrixLoc = GLES30.glGetUniformLocation(programId, "uColorMatrix")
        uCameraTextureLoc = GLES30.glGetUniformLocation(programId, "uCameraTexture")
        uLogLutTextureLoc = GLES30.glGetUniformLocation(programId, "uLogLutTexture")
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
        uploadLogLut(tf)
    }

    private fun uploadLogLut(tf: TransferFunction) {
        val lutData = LogCurves.generate1DLut(tf, 4096)
        val byteBuf = ByteBuffer.allocateDirect(lutData.size * 4).order(ByteOrder.nativeOrder())
        val floatBuf = byteBuf.asFloatBuffer()
        floatBuf.put(lutData).position(0)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lutTextureId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R32F,
            4096, 1, 0,
            GLES30.GL_RED, GLES30.GL_FLOAT, floatBuf
        )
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
     * Renders a frame directly from Camera Surface to Encoder Surface with Log Transfer & Gamut.
     */
    fun drawFrame(timestampNs: Long) {
        val st = cameraSurfaceTexture ?: return
        st.updateTexImage()
        st.getTransformMatrix(texMatrix)

        GLES30.glUseProgram(programId)
        GLES30.glViewport(0, 0, width, height)

        // Set attributes
        vertexBuffer.position(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 4 * 4, vertexBuffer)
        GLES30.glEnableVertexAttribArray(0)

        vertexBuffer.position(2)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 4 * 4, vertexBuffer)
        GLES30.glEnableVertexAttribArray(1)

        // Set uniforms
        GLES30.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)
        GLES30.glUniformMatrix3fv(uColorMatrixLoc, 1, false, getGamutMatrix(colorSpace), 0)

        // Bind camera external texture to unit 0
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
        GLES30.glUniform1i(uCameraTextureLoc, 0)

        // Bind 1D Log LUT texture to unit 1
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lutTextureId)
        GLES30.glUniform1i(uLogLutTextureLoc, 1)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        // Present to MediaCodec input surface
        EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, timestampNs)
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    fun release() {
        cameraInputSurface?.release()
        cameraSurfaceTexture?.release()
        EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(eglDisplay, eglSurface)
        EGL14.eglDestroyContext(eglDisplay, eglContext)
        EGL14.eglTerminate(eglDisplay)
    }
}
