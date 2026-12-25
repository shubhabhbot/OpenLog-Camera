# OpenLog Camera

**Pro 10-bit Cinema LOG & Manual Camera for Android**

[![Release](https://img.shields.io/github/v/release/shubhabhbot/OpenLog-Camera?style=flat-square&color=f59e0b)](https://github.com/shubhabhbot/OpenLog-Camera/releases/latest)
[![Platform](https://img.shields.io/badge/Android-8.0%2B%20(API%2026%2B)-3ddc84?style=flat-square)](https://github.com/shubhabhbot/OpenLog-Camera/releases/latest)
[![Architecture](https://img.shields.io/badge/ABI-arm64--v8a-blue?style=flat-square)](https://github.com/shubhabhbot/OpenLog-Camera/releases/latest)

OpenLog Camera is a clean-room Android Camera2 + OpenGL ES 3.0 zero-copy GPU camera app built for creators who want flat **10-bit Cinema LOG** footage alongside ready-to-use **BT.709** video and full manual exposure, white balance, and focus controls.

---

## Download

Grab the latest signed APK from [**Releases**](https://github.com/shubhabhbot/OpenLog-Camera/releases/latest):

- **`OpenLog-Camera-v2.2.2-release.apk`** — Android 8.0+ (`arm64-v8a`)

---

## Key Features

- **10-Bit Cinema LOG & Standard Modes**
  - **LOG Curves:** Sony S-Log3, Apple Log, ARRI LogC3, RED Log3G10, Blackmagic Film Gen5, Canon C-Log, Linear
  - **Color Gamuts:** S-Gamut3, S-Gamut3.Cine, ARRI Wide Gamut, RED WideGamutRGB, Apple Wide Gamut, BT.2020, **BT.709 (Ready-to-Use)**
  - **Viewfinder Assist:** Toggle `VIEW: LOG` / `VIEW: 709` live monitoring without affecting recorded footage
- **Zero-Copy GPU Pipeline (`ZeroCopyGpuPipeline`)**
  - Single Camera2 stream routed directly into an OpenGL ES 3.0 `SurfaceTexture` and dual-rendered to display + `MediaCodec` encoder surface
  - Supports **4K DCI / 4K UHD / 1440p / 1080p / 720p**, aspect matte guides (`16:9`, `2.39:1`, `1.85:1`, `4:3`), up to **150 Mbps**, **10-bit HEVC (Main 10)**, **8-bit HEVC**, and **H.264/AVC**
- **Pro Manual Controls**
  - Continuous logarithmic sliders for **ISO** (`10` to device max) and **Shutter Speed** (`1/10s` to `1/8000s`)
  - Manual **White Balance** Kelvin + Tint, **Manual Focus**, **AE-L**, and **AWB-L**
- **Orientation & Recording Lock**
  - Full Portrait & Landscape UI with **`🔒 REC LOCK`** (automatically locks screen orientation during active recording and restores rotation on stop)
- **Photo & Video**
  - Switch seamlessly between **VIDEO** and **PHOTO** capture plus front/rear camera flip

---

## Build from Source

1. Open `LogCameraApp` in **Android Studio** (JDK 17, Android SDK 34).
2. Connect an `arm64-v8a` Android device (API 26+) or run:
   ```bash
   ./gradlew assembleDebug
   ```
3. For signed release builds, provide `keystore.properties` and your `.jks` keystore in `LogCameraApp/`.
