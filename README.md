# OpenLog Camera (Clean-Room Architecture)

A high-performance Android camera application architecture that records **direct 10-bit LOG video** from raw sensor streams, inspired by the reverse-engineering analysis of **MotionCam**.

---

## Reverse-Engineered Discoveries from MotionCam

Using **REA (`rea-agents`)** and headless decompilation on `MotionCam 9.0.4`, we mapped out the complete processing pipeline:

1. **Hardware ISP Bypass**:
   * Uses `Camera2` / NDK to request pure `ImageFormat.RAW_SENSOR` (10-bit / 12-bit / 14-bit Bayer frames).
   * Disables OEM noise reduction, edge enhancement, and tone-mapping (`NOISE_REDUCTION_MODE_OFF`, `EDGE_MODE_OFF`).

2. **Parallelized Transfer Function LUT (`transferFuncLut`)**:
   * Inspecting `libnative-camera-host.so` revealed symbol `video_frame_par_for_transferFuncLut_s0_i_i`.
   * Real-time LOG evaluation is accelerated by pre-baking the mathematical transfer curve into a **1D Look-Up Table (LUT)** with multi-threaded parallel execution (`tbb::parallel_for`).

3. **10-Bit Video Encoding**:
   * Configured via `NativeExportOptions` with `videoCodec: "video/hevc"`, `bitDepth: 10`, and `transferFunc` signaling.
   * Outputs 10-bit HEVC (`HEVCProfileMain10`) at high bitrates (e.g. 100 Mbps) to preserve sensor dynamic range.

---

## Clean-Room Implementation Components

* **`LogCurves.kt`**:
  * Exact mathematical transfer functions for **Sony S-Log3**, **ARRI LogC3**, **RED Log3G10**, and **Apple Log**.
  * Instantaneous O(1) 1D/2D LUT generator for GPU / CPU pipelines.
* **`Camera2RawPipeline.kt`**:
  * Camera2 raw streaming manager.
  * Manages manual Shutter Speed (`SENSOR_EXPOSURE_TIME`), ISO (`SENSOR_SENSITIVITY`), Manual Focus distance, and AWB locks.
  * Ring-buffer allocation to prevent frame dropping.
* **`LogVideoEncoder.kt`**:
  * Android `MediaCodec` and `MediaMuxer` pipeline.
  * Hardware accelerated **10-bit HEVC Main 10** profile with BT.2020 color signaling.
* **`log_color_transform.glsl`**:
  * Real-time OpenGL ES 3.0 shader that takes raw sensor texture, applies white balance and camera color matrix, and maps the linear sensor values through the LOG LUT directly into the encoder surface.

---

## How to Build in Android Studio

1. Open Android Studio.
2. Select **Open Existing Project** -> navigate to `D:\nerf everywhere\LogCameraApp`.
3. Ensure Android SDK 34+ and NDK are configured.
4. Connect an Android device that supports Camera2 `REQUEST_AVAILABLE_CAPABILITIES_RAW` (e.g. Pixel, Samsung Galaxy S-series, OnePlus).
5. Build and Run!
