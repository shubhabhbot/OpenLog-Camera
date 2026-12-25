package com.openlog.camera

import android.annotation.SuppressLint
import android.media.*
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Robust Cinema Video & Audio Encoder.
 * - Video: Hardware 10-Bit HEVC (Main 10) with automatic 8-bit fallback, encoding directly from GPU Surface.
 * - Audio: High-Fidelity 48kHz Stereo AAC studio recording from CAMCORDER / MIC.
 * - MediaMuxer: Synchronized multi-track MP4 muxing with pre-roll buffering (zero dropped samples/sync drift).
 */
class LogVideoEncoder(
    private val width: Int = 3840,
    private val height: Int = 2160,
    private val frameRate: Int = 30,
    private val bitRate: Int = 100_000_000,
    private val is10BitRequested: Boolean = true,
    private val isAudioEnabled: Boolean = true,
    private val mimeType: String = MediaFormat.MIMETYPE_VIDEO_HEVC
) {
    private val TAG = "LogVideoEncoder"

    // Video Components
    private var videoCodec: MediaCodec? = null
    var inputSurface: Surface? = null
        private set
    private var videoDrainThread: HandlerThread? = null
    private var videoDrainHandler: Handler? = null
    private val videoBufferInfo = MediaCodec.BufferInfo()
    private var videoTrackIndex = -1
    var is10BitActive: Boolean = false
        private set

    // Audio Components
    private var audioCodec: MediaCodec? = null
    private var audioRecord: AudioRecord? = null
    private var audioThread: Thread? = null
    private val audioBufferInfo = MediaCodec.BufferInfo()
    private var audioTrackIndex = -1

    // Muxer & Thread Safety
    private var mediaMuxer: MediaMuxer? = null
    private var isMuxerStarted = false
    private val muxerLock = Object()
    private val isRecording = AtomicBoolean(false)

    // Timestamp Normalization (Ensures video and audio always start at 00:00:00)
    private var firstVideoPtsUs = -1L
    private var firstAudioPtsUs = -1L
    private var lastVideoPtsUs = -1L
    private var lastAudioPtsUs = -1L

    // Pre-start sample cache to prevent frame/audio dropping before both tracks are registered
    private data class CachedSample(val track: Int, val data: ByteBuffer, val info: MediaCodec.BufferInfo)
    private val pendingSamples = ArrayList<CachedSample>()

    fun prepareEncoder(outputFile: File, orientationHint: Int = 0) {
        firstVideoPtsUs = -1L
        firstAudioPtsUs = -1L
        lastVideoPtsUs = -1L
        lastAudioPtsUs = -1L
        pendingSamples.clear()

        // 1. Prepare Video Encoder
        var vCodec: MediaCodec? = null
        is10BitActive = false
        if (mimeType == MediaFormat.MIMETYPE_VIDEO_AVC) {
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val vCaps = codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities
            val clampedBitrate = vCaps.bitrateRange.clamp(bitRate.coerceAtMost(50_000_000))
            val avcFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, clampedBitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            codec.configure(avcFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            vCodec = codec
            is10BitActive = false
        }
        if (vCodec == null && is10BitRequested) {
            try {
                val format10 = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
                    setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51)
                    setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                    setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                    setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                }

                // Query Android codec list for an encoder natively supporting 10-bit format
                val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                val encoderName = codecList.findEncoderForFormat(format10)
                vCodec = if (encoderName != null) {
                    Log.i(TAG, "Selected hardware 10-bit encoder: $encoderName")
                    MediaCodec.createByCodecName(encoderName)
                } else {
                    MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
                }

                vCodec.configure(format10, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                is10BitActive = true
                Log.i(TAG, "Hardware 10-bit HEVC encoder configured successfully ($width x $height)")
            } catch (e: Exception) {
                Log.w(TAG, "10-bit HEVC configuration with BT.2020 Limited failed, attempting fallback profile: ${e.message}")
                vCodec?.release()
                vCodec = null
                try {
                    // Alternative 10-bit without explicit color tags if SoC rejected metadata
                    val format10Alt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                        setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10)
                    }
                    val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                    val encoderNameAlt = codecList.findEncoderForFormat(format10Alt)
                    vCodec = if (encoderNameAlt != null) {
                        MediaCodec.createByCodecName(encoderNameAlt)
                    } else {
                        MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
                    }
                    vCodec.configure(format10Alt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    is10BitActive = true
                    Log.i(TAG, "Hardware 10-bit HEVC encoder configured with generic profile successfully")
                } catch (e2: Exception) {
                    Log.w(TAG, "10-bit HEVC fallback to 8-bit HEVC: ${e2.message}")
                    vCodec?.release()
                    vCodec = null
                    is10BitActive = false
                }
            }
        }

        if (vCodec == null) {
            try {
                val format8 = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain)
                    setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                    setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                }
                val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
                codec.configure(format8, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                vCodec = codec
                is10BitActive = false
            } catch (e3: Exception) {
                Log.w(TAG, "8-bit HEVC with BT.2020 failed, trying plain HEVC/AVC: ${e3.message}")
                vCodec?.release()
                vCodec = null
                try {
                    val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC)
                    val vCaps = codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC).videoCapabilities
                    val clampedBitrate = vCaps.bitrateRange.clamp(bitRate)
                    val plainHevc = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, width, height).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, clampedBitrate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    }
                    codec.configure(plainHevc, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    vCodec = codec
                    is10BitActive = false
                } catch (e4: Exception) {
                    Log.w(TAG, "Plain HEVC failed, falling back to AVC/H.264: ${e4.message}")
                    vCodec?.release()
                    vCodec = null
                    val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                    val vCaps = codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities
                    val clampedBitrate = vCaps.bitrateRange.clamp(bitRate.coerceAtMost(50_000_000))
                    val avcFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, clampedBitrate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    }
                    codec.configure(avcFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    vCodec = codec
                    is10BitActive = false
                }
            }
        }

        val finalCodec = vCodec ?: throw IllegalStateException("No video encoder available")
        inputSurface = finalCodec.createInputSurface()
        finalCodec.start()
        videoCodec = finalCodec

        // 2. Prepare Audio Encoder & Microphone
        if (isAudioEnabled) {
            setupAudioPipeline()
        }

        // 3. Prepare MP4 Muxer
        outputFile.parentFile?.mkdirs()
        mediaMuxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply {
            if (orientationHint != 0) {
                setOrientationHint(orientationHint)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun setupAudioPipeline() {
        try {
            // High-fidelity Studio AAC 48kHz Stereo @ 256kbps
            val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48000, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 256_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val aCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            aCodec.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            aCodec.start()
            audioCodec = aCodec

            // AudioRecord with CAMCORDER source (tuned for directional video recording)
            val minBufSize = AudioRecord.getMinBufferSize(
                48000,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            val bufSize = (minBufSize * 4).coerceAtLeast(16384)
            val sources = intArrayOf(MediaRecorder.AudioSource.CAMCORDER, MediaRecorder.AudioSource.MIC)
            for (src in sources) {
                try {
                    val record = AudioRecord(
                        src,
                        48000,
                        AudioFormat.CHANNEL_IN_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufSize
                    )
                    if (record.state == AudioRecord.STATE_INITIALIZED) {
                        audioRecord = record
                        Log.i(TAG, "AudioRecord initialized with source $src, 48kHz Stereo")
                        break
                    }
                    record.release()
                } catch (e: Exception) {
                    Log.w(TAG, "Audio source $src init notice: ${e.message}")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Audio pipeline setup error", e)
            audioCodec?.release()
            audioCodec = null
            audioRecord?.release()
            audioRecord = null
        }
    }

    fun startDraining() {
        isRecording.set(true)

        // 1. Video Drain Thread
        videoDrainThread = HandlerThread("VideoDrainThread").also { it.start() }
        videoDrainHandler = Handler(videoDrainThread!!.looper)
        videoDrainHandler?.post(object : Runnable {
            override fun run() {
                if (isRecording.get()) {
                    drainVideoOnce(false)
                    videoDrainHandler?.postDelayed(this, 10)
                }
            }
        })

        // 2. Audio Capture & Drain Thread
        val aRecord = audioRecord
        val aCodec = audioCodec
        if (aRecord != null && aCodec != null) {
            audioThread = Thread({
                try {
                    aRecord.startRecording()
                    val pcmBuffer = ByteArray(8192)
                    var audioTimeUs = 0L
                    val bytesPerSec = 48000L * 2 * 2 // 48kHz * 2 channels * 2 bytes = 192,000 B/s

                    while (isRecording.get()) {
                        val bytesRead = aRecord.read(pcmBuffer, 0, pcmBuffer.size)
                        if (bytesRead > 0) {
                            val inIndex = aCodec.dequeueInputBuffer(10_000)
                            if (inIndex >= 0) {
                                val inputBuf = aCodec.getInputBuffer(inIndex)
                                inputBuf?.clear()
                                inputBuf?.put(pcmBuffer, 0, bytesRead)
                                aCodec.queueInputBuffer(inIndex, 0, bytesRead, audioTimeUs, 0)
                                val durationUs = (bytesRead.toLong() * 1_000_000L) / bytesPerSec
                                audioTimeUs += durationUs
                            }
                            drainAudioOnce(false)
                        }
                    }

                    // Send EOS to audio codec
                    val eosIndex = aCodec.dequeueInputBuffer(10_000)
                    if (eosIndex >= 0) {
                        aCodec.queueInputBuffer(eosIndex, 0, 0, audioTimeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    }
                    drainAudioOnce(true)

                    try {
                        aRecord.stop()
                    } catch (e: Exception) {
                        Log.e(TAG, "Error stopping audioRecord", e)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Audio capture thread error", e)
                }
            }, "AudioCaptureThread").also { it.start() }
        }
    }

    private fun drainVideoOnce(endOfStream: Boolean) {
        val codec = videoCodec ?: return
        if (endOfStream) {
            try {
                codec.signalEndOfInputStream()
            } catch (e: Exception) {
                Log.e(TAG, "Error signaling video EOS", e)
            }
        }

        try {
            while (true) {
                if (!isRecording.get() && !endOfStream) break
                val status = codec.dequeueOutputBuffer(videoBufferInfo, 5000)
                when {
                    status == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!endOfStream) break
                    }
                    status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        synchronized(muxerLock) {
                            if (videoTrackIndex < 0) {
                                videoTrackIndex = mediaMuxer?.addTrack(codec.outputFormat) ?: -1
                                Log.i(TAG, "Video track registered: $videoTrackIndex")
                                checkStartMuxer()
                            }
                        }
                    }
                    status >= 0 -> {
                        val encodedData = codec.getOutputBuffer(status)
                        if (encodedData != null && (videoBufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            if (videoBufferInfo.size != 0) {
                                encodedData.position(videoBufferInfo.offset)
                                encodedData.limit(videoBufferInfo.offset + videoBufferInfo.size)
                                writeSample(videoTrackIndex, encodedData, videoBufferInfo)
                            }
                        }
                        codec.releaseOutputBuffer(status, false)
                        if ((videoBufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            break
                        }
                    }
                }
            }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Video codec not in executing state during drain: ${e.message}")
        }
    }

    private fun drainAudioOnce(endOfStream: Boolean) {
        val codec = audioCodec ?: return

        while (true) {
            val status = codec.dequeueOutputBuffer(audioBufferInfo, 5000)
            when {
                status == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) break
                }
                status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(muxerLock) {
                        if (audioTrackIndex < 0) {
                            audioTrackIndex = mediaMuxer?.addTrack(codec.outputFormat) ?: -1
                            Log.i(TAG, "Audio track registered: $audioTrackIndex")
                            checkStartMuxer()
                        }
                    }
                }
                status >= 0 -> {
                    val encodedData = codec.getOutputBuffer(status)
                    if (encodedData != null && (audioBufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        if (audioBufferInfo.size != 0) {
                            encodedData.position(audioBufferInfo.offset)
                            encodedData.limit(audioBufferInfo.offset + audioBufferInfo.size)
                            writeSample(audioTrackIndex, encodedData, audioBufferInfo)
                        }
                    }
                    codec.releaseOutputBuffer(status, false)
                    if ((audioBufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
            }
        }
    }

    private fun checkStartMuxer() {
        val muxer = mediaMuxer ?: return
        if (isMuxerStarted) return

        val hasAudio = (audioCodec != null && audioRecord != null)
        val canStart = if (hasAudio) {
            videoTrackIndex >= 0 && audioTrackIndex >= 0
        } else {
            videoTrackIndex >= 0
        }

        if (canStart) {
            muxer.start()
            isMuxerStarted = true
            Log.i(TAG, "MediaMuxer started (videoTrack=$videoTrackIndex, audioTrack=$audioTrackIndex)")

            // Flush pre-roll samples safely
            for (s in pendingSamples) {
                muxer.writeSampleData(s.track, s.data, s.info)
            }
            pendingSamples.clear()
        }
    }

    private fun writeSample(track: Int, data: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(muxerLock) {
            val isVideo = (track == videoTrackIndex)
            val isAudio = (track == audioTrackIndex)

            // Normalize presentation timestamps so both tracks start strictly at 00:00:00
            val normalizedPts: Long = if (isVideo) {
                if (firstVideoPtsUs < 0) {
                    firstVideoPtsUs = info.presentationTimeUs
                }
                val delta = (info.presentationTimeUs - firstVideoPtsUs).coerceAtLeast(0L)
                val pts = if (lastVideoPtsUs >= 0 && delta <= lastVideoPtsUs) {
                    lastVideoPtsUs + 1000L // Strictly monotonic video timestamps
                } else {
                    delta
                }
                lastVideoPtsUs = pts
                pts
            } else if (isAudio) {
                if (firstAudioPtsUs < 0) {
                    firstAudioPtsUs = info.presentationTimeUs
                }
                val delta = (info.presentationTimeUs - firstAudioPtsUs).coerceAtLeast(0L)
                val pts = if (lastAudioPtsUs >= 0 && delta <= lastAudioPtsUs) {
                    lastAudioPtsUs + 500L // Strictly monotonic audio timestamps
                } else {
                    delta
                }
                lastAudioPtsUs = pts
                pts
            } else {
                info.presentationTimeUs
            }

            info.presentationTimeUs = normalizedPts

            val muxer = mediaMuxer
            if (muxer != null && isMuxerStarted && track >= 0) {
                muxer.writeSampleData(track, data, info)
            } else if (track >= 0) {
                // Buffer pre-roll samples until both tracks are added
                val copyData = ByteBuffer.allocateDirect(info.size)
                copyData.put(data)
                copyData.flip()
                val copyInfo = MediaCodec.BufferInfo().apply {
                    set(0, info.size, info.presentationTimeUs, info.flags)
                }
                pendingSamples.add(CachedSample(track, copyData, copyInfo))
            }
        }
    }

    fun stopAndRelease() {
        isRecording.set(false)

        // 1. Drain remaining video
        videoDrainHandler?.removeCallbacksAndMessages(null)
        videoDrainThread?.quitSafely()
        try {
            videoDrainThread?.join(1500)
        } catch (e: Exception) {
            Log.e(TAG, "Error waiting for video drain thread", e)
        }
        drainVideoOnce(true)

        // 2. Wait for audio thread
        try {
            audioThread?.join(500)
        } catch (e: Exception) {
            Log.e(TAG, "Error waiting for audio thread", e)
        }

        // 3. Stop codecs
        try {
            videoCodec?.stop()
            videoCodec?.release()
            videoCodec = null
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing video codec", e)
        }

        try {
            audioCodec?.stop()
            audioCodec?.release()
            audioCodec = null
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing audio codec", e)
        }

        try {
            audioRecord?.release()
            audioRecord = null
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing audio record", e)
        }

        // 4. Stop muxer
        synchronized(muxerLock) {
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
}
