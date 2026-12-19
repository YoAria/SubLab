# 🔊 SubLab — Real-Time 3D Subwoofer Excursion Simulator

![Android](https://img.shields.io/badge/Android-10--16%20(API%2029--36)-3DDC84?style=for-the-badge&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.1.20-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%20You-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white)
![OpenGL ES](https://img.shields.io/badge/OpenGL%20ES-3.0-5586A4?style=for-the-badge&logo=opengl&logoColor=white)
![License](https://img.shields.io/badge/License-GPL--3.0-D9A441?style=for-the-badge)

> 🤖 **100% Built with AI:** Every single line of code in **SubLab** was generated and engineered from scratch with AI assistance — zero third-party app code copied, cloned, or ported.

**SubLab** is a standalone native Android subwoofer excursion simulator and real-time sub-bass DSP engine built for **car audio enthusiasts**, **bassheads**, and **Android 16 hardware explorers**. It combines a procedural **OpenGL ES 3.0** 3D renderer, a **dual-band Linkwitz-Riley PCM audio/DSP pipeline**, **Android 16 PWLE haptic synthesis**, **Material You Dynamic Color**, **Predictive Back**, and **AOD Live Update notifications** 🎛️🔥

---

## ✨ Core Highlights

| Module | What It Delivers |
| :--- | :--- |
| **🧊 Procedural 3D OpenGL ES 3.0 Engine** | High-detail 3D subwoofer geometry with 360° touch orbit, double-tap camera reset, stacked magnets, 6-spoke die-cast basket, corrugated spider, and recessed mounting screw holes. |
| **👁️ 3 Real-Time Camera Modes** | **`REAL`** (matte-black studio 3D + CMOS rolling-shutter exposure blur), **`RAYOS X`** (Fresnel holographic cutaway revealing the heated copper voice coil & accordion spider), and **`FRENTE`** (top-down view). |
| **🎛️ Dual-Band LR4 Sub/Kick DSP** | Direct PCM decoding via `MediaExtractor` + `MediaCodec` (no `RECORD_AUDIO` permission prompt!), 4th-order Linkwitz-Riley crossover (`SUB: 11–52 Hz` / `KICK: 52–115 Hz`), dual-envelope transient kick detection, and 2048-point Hann-windowed Radix-2 FFT (~1.34 Hz/bin). |
| **📳 Android 16 PWLE Haptics** | Continuous wave-modulated LRA haptics combining `WaveformEnvelopeBuilder` / `BasicEnvelopeBuilder` with native `HapticGenerator` on the `AudioTrack` session (with hardware capability diagnostics in Settings). |
| **🎵 Audio Player, Tone Gen & Sweep** | Local file playback (`MP3`, `FLAC`, `WAV`, `M4A`) with real-time **Epicenter Bass Boost** & `0.5x–1.5x` speed control, 3 built-in rebassed demo tracks, `10–120 Hz` sine generator, and one-tap `EXCURSIÓN` sweep. |
| **🎨 Material You & Persistent State** | Defaults to **system Material You Dynamic Color** (with optional Constructor Gold and AMOLED themes), instant `SharedPreferences` persistence, Predictive Back gestures, and Android 16 `ProgressStyle` Live Update notifications on AOD. |

---

## 🔊 Included Subwoofer Lineup (`MODELOS`)

| Model Code | Size | RMS | Xmax | Fs | Character |
| :--- | :---: | :---: | :---: | :---: | :--- |
| `SVi-1230-HR` | 12" | 1500W | ±28.5 mm | 28 Hz | Daily SPL high-roll foam & copper spider |
| `MEGA-18 INFRA` | 18" | 6000W | ±52.0 mm | 17 Hz | Sub-20 Hz hair-trick monster |
| `TITAN-15 SPL` | 15" | 4000W | ±42.0 mm | 24 Hz | Competition 3-stack motor |
| `PHANTOM-12 NEO` | 12" | 2500W | ±35.0 mm | 26 Hz | Fast carbon-cone neodymium motor |
| `APEX-10 SQ` | 10" | 750W | ±16.5 mm | 34 Hz | Tight, controlled studio SQ |

---

## 🏗️ Architecture & Tech Stack

* **Language & UI:** Kotlin `2.1.20`, Jetpack Compose (BOM `2025.05.00`), Material 3 Dynamic Color
* **3D Pipeline:** OpenGL ES `3.0`, GLSL ES `3.00` Vertex & Fragment Shaders, separated static/internals/cone VAOs
* **Audio DSP:** `MediaExtractor`, `MediaCodec`, `AudioTrack`, 4th-order Biquad LR4 filters, Radix-2 FFT
* **System APIs:** Android 16 (`compileSdk = 36`, `targetSdk = 36`, `minSdk = 29`) PWLE Envelopes, `HapticGenerator`, `PredictiveBackHandler`, `NotificationCompat.ProgressStyle`
* **CI/CD:** GitHub Actions (`ubuntu-latest`, Temurin JDK 17, Gradle `8.14.2`, SHA-256 compatible `git clone`)

---

## 🚀 Build & Install (GitHub Actions — No Android Studio Required)

1. Fork or push this **Public** repository to GitHub (Public repos include free GitHub Actions minutes).
2. Open the **Actions** tab and wait for **Build SubLab Android APK** to finish with ✅.
3. Download **`SubLab-v2-Debug-APK`** from **Artifacts** and sideload it onto your Android device.

### Push Updates via Windows CMD
```cmd
git pull origin main
git add .
git commit -m "Update SubLab"
git push -u origin main
```

---

## 📜 Credits, Transparency & License

* **Authorship:** 100% original code created from scratch with AI assistance.
* **Third-Party Code:** None — built exclusively on official Android SDK, AndroidX, and Kotlin APIs.
* **License:** Released under the **GNU General Public License v3.0 (GPL-3.0)**. See [`LICENSE`](LICENSE) for the full text.
