package com.openlog.camera

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Robust Video Encoder supporting 10-bit HEVC (Main 10) with automatic 8-bit fallback.
 * Encodes directly from Camera2 Surface or GPU SurfaceTexture.
 */
class LogVideoEncoder(
    private val width: Int = 3840,
    private val height: Int = 2160,
    private val frameRate: Int = 30,
    private val bitRate: Int = 100_000_000,
    private val is10BitRequested: Boolean = true
) {
    private val TAG = "LogVideoEncoder"

    private var mediaCodec: MediaCodec? = null
    private var mediaMuxer: MediaMuxer? = null
    private var trackIndex: Int = -1
    private var isMuxerStarted: Boolean = false
    private val bufferInfo = MediaCodec.BufferInfo()

    var inputSurface: Surface? = null
        private set

    private var drainThread: HandlerThread? = null
    private var drainHandler: Handler? = null
    private val isRecording = AtomicBoolean(false)

    fun prepareEncoder(outputFile: File, orientationHint: Int = 0) {
        var codec: MediaCodec? = null
        var is10BitSuccess = false

        if (is10BitRequested) {
            try {
                val format10 = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
                    setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                    setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_FULL)
                }
                codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
                codec.configure(format10, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                is10BitSuccess = true
                Log.i(TAG, "Hardware 10-bit HEVC encoder configured successfully")
            } catch (e: Exception) {
                Log.w(TAG, "10-bit HEVC not supported, falling back to 8-bit HEVC: ${e.message}")
                codec?.release()
                codec = null
            }
        }

        if (codec == null) {
            val format8 = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
            codec.configure(format8, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }

        inputSurface = codec.createInputSurface()
        codec.start()
        mediaCodec = codec

        outputFile.parentFile?.mkdirs()
        mediaMuxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply {
            if (orientationHint != 0) {
                setOrientationHint(orientationHint)
            }
        }
    }

    fun startDraining() {
        isRecording.set(true)
        drainThread = HandlerThread("EncoderDrainThread").also { it.start() }
        drainHandler = Handler(drainThread!!.looper)

        drainHandler?.post(object : Runnable {
            override fun run() {
                if (isRecording.get()) {
                    drainOnce(false)
                    drainHandler?.postDelayed(this, 10)
                }
            }
        })
    }

    private fun drainOnce(endOfStream: Boolean) {
        val codec = mediaCodec ?: return
        val muxer = mediaMuxer ?: return

        if (endOfStream) {
            try {
                codec.signalEndOfInputStream()
            } catch (e: Exception) {
                Log.e(TAG, "Error signaling EOS", e)
            }
        }

        while (true) {
            val status = codec.dequeueOutputBuffer(bufferInfo, 5000)
            when {
                status == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) break
                }
                status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!isMuxerStarted) {
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        isMuxerStarted = true
                    }
                }
                status >= 0 -> {
                    val encodedData: ByteBuffer? = codec.getOutputBuffer(status)
                    if (encodedData != null && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        if (bufferInfo.size != 0 && isMuxerStarted) {
                            encodedData.position(bufferInfo.offset)
                            encodedData.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(trackIndex, encodedData, bufferInfo)
                        }
                    }
                    codec.releaseOutputBuffer(status, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
            }
        }
    }

    fun stopAndRelease() {
        isRecording.set(false)
        drainThread?.quitSafely()
        try {
            drainThread?.join(500)
        } catch (e: Exception) {
            Log.e(TAG, "Error waiting for drain thread", e)
        }

        drainOnce(true)

        try {
            mediaCodec?.stop()
            mediaCodec?.release()
            mediaCodec = null
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping codec", e)
        }

        try {
            if (isMuxerStarted) {
                mediaMuxer?.stop()
            }
            mediaMuxer?.release()
            mediaMuxer = null
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing muxer", e)
        }
        isMuxerStarted = false
    }
}
