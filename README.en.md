<div align="center">

<img src="app/src/main/res/drawable-xxxhdpi/tv_banner.png" width="520" alt="Douying (myDV) Banner">

# Douying (myDV)

**A clean, native Douyin client for Android TV & smart projectors**

Lightweight (~3.8 MB) · Guest Instant Feed · Hardware-Safe Decoding · LAN QR Pairing · AI-Tuned Custom Builds

[简体中文](README.md) · **English**

<p>
  <a href="https://github.com/yangyu2004/myDV/releases/latest">
    <img alt="Download APK" src="https://img.shields.io/badge/Download%20APK-34a853?style=for-the-badge&logo=android&logoColor=white">
  </a>
  <a href="#installation">
    <img alt="Quick Install" src="https://img.shields.io/badge/Quick%20Install-1f6feb?style=for-the-badge&logo=gnubash&logoColor=white">
  </a>
  <a href="docs/AI_INSTALL_GUIDE.md">
    <img alt="AI Custom Build" src="https://img.shields.io/badge/AI%20Custom%20Build-f59e0b?style=for-the-badge&logo=sparkles&logoColor=white">
  </a>
</p>

<p>
  <a href="https://github.com/yangyu2004/myDV/releases/latest">
    <img alt="Latest Release" src="https://img.shields.io/github/v/release/yangyu2004/myDV?style=flat-square&label=Release&color=2997ff">
  </a>
  <img alt="Android TV 6.0+" src="https://img.shields.io/badge/Android%20TV-6.0%2B%20(API%2023)-3ddc84?style=flat-square&logo=android&logoColor=white">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-2.1.20-7f52ff?style=flat-square&logo=kotlin&logoColor=white">
  <img alt="Jetpack Compose" src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285f4?style=flat-square&logo=jetpackcompose&logoColor=white">
  <img alt="Media3" src="https://img.shields.io/badge/Media3-ExoPlayer%201.6-ff6f00?style=flat-square">
  <img alt="APK Size" src="https://img.shields.io/badge/APK%20Size-~3.8%20MB-555555?style=flat-square">
</p>

[Features](#features) · [Installation](#installation) · [Remote Controls](#remote-control-shortcuts) · [Sign-In & Privacy](#sign-in--privacy) · [AI-Assisted Builds](#ai-hardware-audit--custom-builds) · [Build from Source](#build-from-source)

</div>

---

## Why Douying (myDV)

Most big-screen short-video apps are bloated, ad-heavy, awkward to navigate with a D-pad, and prone to decoder freezes or OOM crashes on budget 1–2 GB smart projectors and TV boxes.

**Douying (myDV)** is a clean-slate native rewrite built with **Kotlin, Jetpack Compose, and AndroidX Media3**. Shipping at roughly **3.8 MB**, it focuses on three things: **instant distraction-free playback, rock-solid hardware decoding on modest TV SoCs, and effortless remote-first navigation**:

- **Watch immediately without logging in**: Launches directly into a full-screen guest recommendation feed with persistent guest state and local watch-history deduplication so cold starts stop looping the same opening clips.
- **Engineered for real TV hardware**: Custom decoding guards, memory-tiered caching, and lock-free preloading tuned specifically for Android TV boxes and projectors.
- **Clean & transparent**: Standard multi-module Kotlin/Gradle codebase, zero third-party telemetry or relay servers, and parameterized Gradle builds tailored per device.

---

## Features

### 1. TV-Tuned Playback & Decoding Engine
- **H.264 Hardware-First (`H264_FIRST`)**: Defaults to the most reliable H.264 hardware stream while seamlessly falling back to HEVC when H.264 is unavailable—preventing hangs and CPU software-decode frame drops caused by exotic HEVC profiles (e.g. `hvc1.1.6.L186`) on TV/projector SoCs. Six selectable strategies are built in: `H264_FIRST`, `SMART`, `HARDWARE_FIRST`, `SOFTWARE_FIRST`, `FORCE_H264`, and `FORCE_HEVC`.
- **Oversize Stream Protection & Auto-Recovery**: `SafeVideoRenderersFactory` intercepts non-standard streams that exceed a hardware decoder's `VideoCapabilities` (such as `1922×1080` on `1920×1088` OMX codecs) to avoid hardware flush deadlocks, paired with automatic ExoPlayer recovery if a playback session wedges.
- **Fast-Switch Preloading & Lock-Free Cache**: Integrates Media3 `PreloadMediaSource` for adjacent videos (configurable `1 / 3 / 5 / 10` items), segment-aware HLS preloading, and lock-contention-free `SimpleCache` handling for near-instant channel/video switching.
- **Adaptive Low-RAM Tiering**: Automatically scales video disk cache, ExoPlayer memory buffers, and Coil image cache limits based on device RAM and heap ceiling so 1–2 GB projectors stay responsive during long sessions.

### 2. Dual Browse Modes & Living-Room UX
- **Direct Feed Mode (Default)**: Opens straight into full-screen continuous playback with Up/Down switching—ideal for low-RAM projectors and effortless couch surfing.
- **Multi-Column Grid Mode**: Switch in one click from the drawer or settings to browse multi-column cover grids on higher-spec TVs.
- **Four Core Sections**:
  - **Recommended**: Guest or signed-in feeds, watched-item deduplication, and an optional filter to hide portrait videos.
  - **Search**: Trending topics, live suggestions, 15 built-in category shortcuts, and persistent local search history.
  - **Live**: Followed livestreams with HLS/FLV stream & quality ranking plus automatic stall recovery.
  - **Library**: Personal published, liked, collected, following, and watch history tabs, plus creator profile browsing.
- **Rich Player Controls**:
  - **7 playback speeds** (`0.5×` / `0.75×` / `1.0×` / `1.25×` / `1.5×` / `2.0×` / `3.0×`) and quality selector (`Auto` / `480P` / `720P` / `1080P`).
  - **Scrolling Danmaku Overlay**: Configurable toggle, opacity, screen area fraction, font size, and scroll speed.
  - **Live Corner Clock Pill**: Translucent `HH:mm` clock (`Asia/Shanghai`) for both VOD and Live screens, toggleable in Settings.
  - **Theme Modes**: System, Light, and Dark themes.

### 3. Frictionless Sign-In & Local Security
- **Guest Mode Out of the Box**: Browse recommendations, search, trending topics, and public creator profiles with zero login required.
- **LAN QR Pairing**: Spins up an ephemeral local HTTP pairing server on the TV; scan from your phone on the same Wi-Fi to push cookies in one tap. The server shuts down immediately once dismissed, backgrounded, or expired.
- **WebView QR & Manual Import**: Also supports built-in WebView QR sign-in or direct cookie paste.
- **Encrypted at Rest**: Account credentials are encrypted locally via **Android Keystore**—direct client-to-origin requests only, with no third-party relay server.

---

## Installation

### Requirements
- **Android 6.0+** (`minSdk 23`, `targetSdk 35`)
- Compatible with Android TV devices, mainstream Chinese smart TVs (Xiaomi, TCL, Coocaa, Hisense, etc.), and smart projectors

### Install Prebuilt APK (Recommended)

1. Download the latest `myDV-v*.apk` from the [Releases page](https://github.com/yangyu2004/myDV/releases/latest).
2. Install onto your TV or projector using either method:
   - **USB Drive**: Copy the APK to a USB drive and open it via your TV's file manager.
   - **Wireless ADB** (same LAN, with network debugging enabled in Developer Options):
     ```bash
     adb connect <TV_OR_PROJECTOR_IP>:5555
     adb -s <TV_OR_PROJECTOR_IP>:5555 install -r myDV-v2.5.1.apk
     ```

> **Tip**: Keep the `-r` flag when upgrading to preserve your saved login session and playback preferences.

---

## Remote Control Shortcuts

| Context | Key | Action |
| :--- | :--- | :--- |
| **Player** | `Up` / `Down` / `CH ±` | Switch to previous / next video (or switch live channels) |
| **Player** | `Left` / `Right` (short press) | Step seek backward / forward with live Seek HUD preview |
| **Player** | `Left` / `Right` (long press) | Accelerated continuous scrubbing; release to commit seek |
| **Player** | `OK / Enter` (short press) | Play / Pause |
| **Player** | `OK / Enter` (long press) or `Menu / Settings / H` | Toggle video details & playback menu |
| **Home / Lists** | `Menu` / `Settings` / `H` | Toggle side navigation drawer (sections, browse mode, sign-in, settings) |
| **Global** | `Back` | Dismiss dialog / exit player; double-press Back on root to avoid accidental exit |

---

## Sign-In & Privacy

Press **Menu** on the home screen to open the side drawer and select **Sign in to Douyin**, then choose:

1. **LAN Phone QR Pairing (Recommended)**: Scan the TV QR code from a phone on the same Wi-Fi to submit your cookie; the temporary local server closes automatically afterward.
2. **Built-in WebView QR Login**: Scan the official web QR code directly on screen.
3. **Manual Cookie Input**: Paste a cookie string directly if preferred.

**Privacy & Account Safety**:
- **Read-only big-screen viewing**: Interactive write actions (like, collect, follow) are intentionally disabled in the player to avoid triggering platform risk controls.
- Saved cookies are stored exclusively on-device and encrypted with **Android Keystore**.
- Signing out immediately clears both in-memory state and persisted credentials.
- No ad SDKs, no analytics trackers, and no external proxy/relay backend.

---

## AI Hardware Audit & Custom Builds

Every key default—app label, browse mode, decoder strategy, video quality, preload count, player clock, and disk/memory/image cache budgets—can be injected at compile time via `-Pmydv.*` Gradle properties (or matching `MYDV_*` environment variables) **without touching a single line of Kotlin or XML**.

We also provide an AI-ready workflow in [**docs/AI_INSTALL_GUIDE.md**](docs/AI_INSTALL_GUIDE.md) (Chinese guide with ready-to-paste Agent prompt): hand the prompt to Claude Code, Codex, or Antigravity to audit your TV/projector over read-only ADB (`meminfo`, `/data` free space, `media_codecs*.xml` frame rates) and compile a tailored APK automatically.

**Example custom build for an entry-level 2 GB projector:**

```bash
./gradlew :app:assembleRelease --no-daemon \
  -Pmydv.appLabel="Douying" \
  -Pmydv.defaultBrowseMode="DIRECT_FEED" \
  -Pmydv.defaultDecoderStrategy="H264_FIRST" \
  -Pmydv.defaultPreloadCount=3 \
  -Pmydv.defaultShowPlayerClock=true \
  -Pmydv.diskCacheOverrideMb=192 \
  -Pmydv.targetBufferOverrideMb=10 \
  -Pmydv.imageCacheOverrideMb=64
```

See the full parameter table in [docs/AI_INSTALL_GUIDE.md](docs/AI_INSTALL_GUIDE.md).

---

## Build from Source

### Prerequisites
- **JDK 17**
- **Android SDK Platform 35** & **Build Tools 35.0.0**
- Bundled **Gradle Wrapper 8.11.1** (no global Gradle installation needed)

### Build & Test Commands

1. Clone the repository and set `ANDROID_HOME` (or add `sdk.dir=/path/to/android/sdk` in `local.properties`):
   ```bash
   git clone https://github.com/yangyu2004/myDV.git
   cd myDV
   ```
2. Run unit tests, Android Lint, and build the Debug APK:
   ```bash
   ./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
   ```
3. Build a signed Release APK (via `-Pmydv.keystore.*` or `MYDV_KEYSTORE_*`):
   ```bash
   ./gradlew :app:assembleRelease \
     -Pmydv.keystore.file=/path/to/release.jks \
     -Pmydv.keystore.password=*** \
     -Pmydv.keystore.alias=*** \
     -Pmydv.keystore.keyPassword=***
   ```
   > For local testing only, `-Pmydv.allowDebugSignedRelease=true` allows signing release builds with the debug keystore (do not distribute publicly).

### Project Architecture & Stack

| Module / Layer | Responsibilities |
| :--- | :--- |
| `:core` (Pure JVM) | `auth` (cookie validation, guest bootstrap, LAN pairing server), `network` (request signing & off-main DTO decoding), `domain` (video, live, danmaku, pagination, decoder/URL selection), `data` (repositories) |
| `:app` (Android TV) | `feature` (Compose TV UI: Recommended, Search, Live, Library, Player, Settings, Danmaku), `playback` (Media3 cache, preloader, `SafeVideoRenderersFactory`, `DeviceMemoryPolicy`), `auth` (Android Keystore store) |
| Tech Stack | Kotlin `2.1.20` · Jetpack Compose BOM `2025.04.01` · Media3 ExoPlayer `1.6.1` · OkHttp `4.12.0` · Ktor CIO `3.1.2` · Coil `2.7.0` · ZXing `3.5.3` |

<details>
<summary>Engineering & verification documentation index (docs/)</summary>

- [docs/AI_INSTALL_GUIDE.md](docs/AI_INSTALL_GUIDE.md) — AI hardware audit checklist, build parameters, and Agent prompt
- [docs/MIGRATION.md](docs/MIGRATION.md) & [docs/LEGACY_FEATURE_INVENTORY.md](docs/LEGACY_FEATURE_INVENTORY.md) — Rebuild architecture & feature parity inventory
- [docs/HLS_PRELOADING.md](docs/HLS_PRELOADING.md) & [docs/LIVE_RECOVERY_AND_CACHE.md](docs/LIVE_RECOVERY_AND_CACHE.md) — Segment-aware HLS preloading, cache eviction & live recovery
- [docs/AUDIO_VIDEO_VERIFICATION.md](docs/AUDIO_VIDEO_VERIFICATION.md) & [docs/MEDIA_RUNTIME_VERIFICATION.md](docs/MEDIA_RUNTIME_VERIFICATION.md) — A/V decoding & playback verification
- [docs/DANMAKU_MIGRATION.md](docs/DANMAKU_MIGRATION.md) & [docs/DANMAKU_DENSITY_VERIFICATION.md](docs/DANMAKU_DENSITY_VERIFICATION.md) — Danmaku overlay & high-density performance notes
- [docs/LOGIN_MIGRATION.md](docs/LOGIN_MIGRATION.md) & [docs/SESSION_LIFECYCLE.md](docs/SESSION_LIFECYCLE.md) — Pairing security & session lifecycle
- [docs/REMOTE_INPUT_MIGRATION.md](docs/REMOTE_INPUT_MIGRATION.md) & [docs/FORMAL_PROCESS_RESTORATION.md](docs/FORMAL_PROCESS_RESTORATION.md) — Remote controls & process restoration verification

</details>

---

## Credits & Disclaimer

- **Credits**: Inspired by the upstream [mytv-android/myDV](https://github.com/mytv-android/myDV) project, re-architected and extended with a modern Kotlin, Jetpack Compose, and Media3 stack.
- **Disclaimer**: This project is created strictly for personal study, Android TV UI engineering, and media playback research. It is not affiliated with, endorsed by, or connected to Douyin or ByteDance. Please comply with applicable terms of service and local laws.

---

<div align="center">
  <sub>If <b>Douying (myDV)</b> makes watching on your TV or projector smoother, consider leaving a ⭐ <b>Star</b>!</sub>
</div>
