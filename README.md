![Next player banner](fastlane/metadata/android/en-US/images/featureGraphic.png)

# Next Player (Enhanced Edition - KennyPhan123 Fork)

[![GitHub release (latest SemVer)](https://img.shields.io/github/v/release/KennyPhan123/nextplayer.svg?logo=github&label=Latest%20Release&cacheSeconds=3600)](https://github.com/KennyPhan123/nextplayer/releases)
[![Latest Build Status](https://github.com/KennyPhan123/nextplayer/actions/workflows/nextplayer_latest_build.yaml/badge.svg)](https://github.com/KennyPhan123/nextplayer/actions/workflows/nextplayer_latest_build.yaml)
[![License: GPL-3.0](https://img.shields.io/badge/License-GPL%20v3-blue.svg)](LICENSE)

An advanced Android native video player written in Kotlin, based on [Next Player](https://github.com/anilbeesetti/nextplayer) by [Anil Beesetti](https://github.com/anilbeesetti).

The active edition lives in `nextplayer-latest/` and is synced with upstream **Next Player v0.22.0** (`Media3 1.12.0-rc01`, `NextLib 0.20.0`, `compileSdk 37`), combining upstream enhancements with Kodi-matched audio processing, SubSource subtitle integration, lossless 4K/HDR screenshot capture, frame stepping, subtitle positioning controls, independent axis zoom, and streaming filename resolution.

---

## Key Features and Enhancements

### 1. Kodi Audio Engine and Independent Volume Amplification
Ported from Kodi's `ActiveAE` (`CAELimiter`, `AudioSinkAE`, `GUIDialogAudioSettings`) as a Media3 `BaseAudioProcessor`:
- **Independent Volume Amplification (`0.0 dB` to `60.0 dB`, `1.0 dB` steps)**:
  - Completely separated from Android system volume (replaces the old chained `100–400%` volume swipe boost).
  - Swipe gestures and hardware volume keys strictly control `STREAM_MUSIC` (`0–100%`), preventing accidental max system volume when switching apps and allowing night-time / headphone dynamic range lifting at low device volume.
  - Uses Kodi's exact DRC formula (`drc = round(dB * 100)`, `amplify = pow(10, drc / 2000.0)`, up to `1000x` linear gain) and runs independently of Smart Audio.
  - Adjustable in-player inside the **Audio** sheet (with Reset) and in **Settings -> Audio**, synced two ways and validated in settings backups.
- **Exact Kodi `CAELimiter` Port**:
  - Ceiling set to `1.0f` matching `xbmc/cores/AudioEngine/Utils/AELimiter.cpp`.
  - Instant `0 ms` attack, `25 ms` hold counter, and `100 ms` exponential release (`pow(min(sample, 10000.0f), 1 / (0.1 * sampleRate))`).
  - Automatically resets limiter attenuation state when amplification is returned to `0.0 dB`.
- **Downmix: Center Mix Level (`-10 dB` to `+30 dB`, default `0 dB`)**:
  - Matches Kodi's center-channel adjustment formula to boost or attenuate dialogue relative to the mix.
  - Adjustable in-player inside the **Audio** sheet (with Reset) and in **Settings -> Audio**, synced two ways.
- **Smart Stereo Downmixing (5.1 / 7.1 -> 2.0) and Route Detection**:
  - Preserves unnormalized theatrical dialogue levels during stereo downmixing.
  - Real-time hardware route detection: cuts LFE (`0.0f`) on built-in phone speakers, adds `0.35f` LFE on stereo headphones/earbuds, and passes multichannel audio through to `Spatializer` / HDMI / eARC sinks.
  - Toggleable via **Settings -> Audio -> Smart audio & anti-clipping**.
- **PCM Byte-Order and Multichannel Fixes**:
  - Supports 16-bit, 24-bit, 32-bit, and float little-endian PCM inputs cleanly across buffer byte orders and avoids 5.1 `AudioTrack` `channelMask` crashes.

---

### 2. Upstream v0.22.0 Base and Dolby Vision Handling
- Synced `nextplayer-latest/` onto upstream **v0.22.0** (`9b668ab2`) with **Media3 `1.12.0-rc01`**, **NextLib `0.20.0`**, and `versionCode = 79`.
- Includes upstream **HW+ decoder mode**, **FFmpeg ASS/PGS subtitle rendering**, **draggable vertical subtitle repositioning**, **HDR badge and live tone-mapping toggle**, **live playback stats**, **adaptive More menu**, **settings export/import backup**, and PiP/WebDAV fixes.
- Uses **Media3 `1.12.0` native automatic Dolby Vision Profile 7 fallback** (replacing the earlier manual DV7 toggle in `nextplayer-latest/`).
- Room `MediaDatabase` updated to `v16` with idempotent migrations from fork `v15` and upstream `v13`/`v14`.
- The older root project also remains in the repo with its original manual DV7 fallback toggle.

---

### 3. SubSource API v1 Online Subtitle Search, Download, and Preview
- Native REST API v1 client using `X-API-Key` authentication, `q`/IMDb search, movie/season ranking, subtitle listing/sorting, zip extraction with path-traversal and size guards, RAR rejection, HTML entity decoding, and a bounded local cache.
- Smart filename parser extracting titles, years, TV `SxxExx` tags, IMDb IDs, and release token matching badges.
- **In-player Search SubSource Sheet**: Search directly while watching, configure the API key inline, filter results, inspect release match badges, and pick files from multi-file season packs.
- **Inline Timestamped Preview**: Optional eye-icon toggle on subtitle rows to preview opening cues with timestamps before downloading, including previews served as UTF-16LE-as-UTF-8 containing NUL bytes (`\u0000`).
- **Settings -> Subtitles -> Online subtitles (SubSource)**: Masked API key dialog with clipboard paste and default language picker (`subSourceApiKey` is stored locally only and excluded from backup exports/imports).
- Case-insensitive MIME extension matching for downloaded subtitles.

---

### 4. Original-Quality 4K / HDR Screenshots and Frame Navigation
- **Lossless Full-Resolution SDR PNG Capture**: Saves uncompressed-quality 8-bit RGB PNG frames at native resolution (including 4K HDR and Dolby Vision Profile 8 sources) with configurable **PNG compression (`0–9`, default `4`)**.
- **Row-by-Row HDR Tone-Mapping Pipeline**:
  - Streams 4K HDR tone-mapping row-by-row to eliminate OOM crashes on large Blu-ray Remux files.
  - PQ passthrough shader, dynamic peak detection, `maxRGB` BT.2390 with PQ-Mobius shoulder and high-FALL adaptation, C1-smooth gamut compression, tuned highlight desaturation for bright speculars/lasers, and Bayer 8x8 dithering to reduce banding.
- **Background Capture Queue**: Rapid consecutive captures queue in the background without blocking or pausing playback, backed by Bitmap caching and WebDAV `fileSize` caching.
- **Quiet Notifications**: Toast notifications are suppressed on successful captures so they never obscure subtitles; toasts are shown only when a capture fails.
- **Frame Navigation Overlay**: Step frame-by-frame with a warm `FrameExtractor` and adjust PNG compression directly from the sheet.

---

### 5. Subtitle Positioning, Pinning, and Embedded Style Controls
- **Pin Subtitle to Video Toggle**: Available directly inside the in-player **Subtitle** sheet and synced with **Settings -> Subtitles**.
- **Unpinned PGS/ASS Aspect Framing**: Keeps unpinned bitmap subtitles inside a `ContentScale.Fit` source-aspect frame so Crop, Stretch, and pinch-zoom never crop or distort them.
- **Vertical Position Slider with Reset (`subtitleBitmapOffsetY`)**: Adjust PGS/ASS bitmap subtitle height (for example, shifting subtitles out of 16:9 letterbox black bars) and sync with `subtitleOffsetY` for draggable text subtitles.
- **Embedded Styles Auto-Reload**: Toggling `applyEmbeddedStyles` reloads the current media item automatically so ASS subtitles switch cleanly between FFmpeg styled bitmaps and Media3 text.

---

### 6. Zoom, Pan, Double-Tap Lock, and Quick In-Player Sheets
- **Independent X / Y Zoom and Uniform Zoom Toggle**: Stretch horizontally/vertically independently with axis snapping and per-video DB persistence, or switch back to standard uniform zoom anytime.
- **In-Player Video Zoom Sheet**: Toggle **Independent X/Y zoom** and **Pan gesture** directly from the player zoom overlay, synced two ways with Settings.
- **One-Way Double-Tap to Lock**: Added **Lock controls** to **Settings -> Gestures -> Double tap gesture**. Double-tapping locks the player immediately; unlocking always requires pressing the dedicated unlock button.
- Fixed entering Picture-in-Picture (PiP) manually while paused.

---

### 7. Network Streaming Filename Resolution and Paste
- Extracts readable movie/episode filenames from stream URL query parameters (such as `filename=...`), HTTP redirect targets, and `Content-Disposition` headers (including signed CDN and Pixeldrain-style links), and persists resolved titles in watch history.
- Added WebDAV `fileSize` caching and `Content-Length` fallback.
- Added a **Paste** button beside **Open network stream** to paste and play stream URLs in one tap.

---

### 8. Automated CI/CD and GitHub Releases
- **`nextplayer_latest_build.yaml`**: Builds debug APKs (`universal`, `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`) and runs `testDebugUnitTest` + `ktlintCheck` on pushes and PRs touching `nextplayer-latest/**`.
- **`nextplayer_latest_release.yaml`**: Builds and verifies signed release APKs (`dev.anilbeesetti.nextplayer.latest.release`) and automatically publishes a GitHub Release with both APKs attached whenever a `v*-latest` tag is pushed.

---

## Downloads

Prebuilt APKs for `nextplayer-latest` are published in [Releases](https://github.com/KennyPhan123/nextplayer/releases) (and debug/release artifacts in [GitHub Actions](https://github.com/KennyPhan123/nextplayer/actions)):
- **`NextPlayer-latest-arm64-v8a.apk`**: Optimized for modern 64-bit ARM Android phones and tablets.
- **`NextPlayer-latest-universal.apk`**: Compatible with all supported architectures (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`).

Release builds use package ID `dev.anilbeesetti.nextplayer.latest.release` and are signed with the publicly available repository debug keystore so they install separately from upstream Next Player and debug builds.

---

## Supported Formats

- **Video**: H.264 AVC, H.265 HEVC (10-bit, HDR10, HDR10+, Dolby Vision fallback), VP8, VP9, AV1, MPEG-4, H.263
- **Audio**: TrueHD, Dolby Atmos, DTS-HD MA, DTS, AC-3, E-AC-3, FLAC, ALAC, Opus, Vorbis, AAC, PCM/WAVE
- **Subtitles**: PGS (Blu-ray bitmap), ASS/SSA (with embedded styling), SRT, VTT, DVB, TTML

---

## Building From Source

### Prerequisites
- JDK 17 (Temurin recommended)
- Android SDK (API 37 for `nextplayer-latest/`, API 35 for the root project)

### Build commands
```bash
# Build the active latest edition
cd nextplayer-latest
./gradlew assembleRelease-with-debug-signing

# Build the legacy root project
./gradlew assembleRelease-with-debug-signing
```

### Publishing a release
Push a tag matching `v<version>-latest` (for example `v0.22.0-latest`) to trigger `nextplayer_latest_release.yaml` and publish a GitHub Release automatically.

---

## Credits and Acknowledgements

- Original [Next Player](https://github.com/anilbeesetti/nextplayer) by [Anil Beesetti](https://github.com/anilbeesetti).
- [Team Kodi](https://kodi.tv/) for the `ActiveAE` and `CAELimiter` audio DSP design.
- [SubSource](https://subsource.net/) for the subtitle REST API v1.
- [ExoPlayer / AndroidX Media3](https://github.com/androidx/media) and [nextlib](https://github.com/anilbeesetti/nextlib).

---

## License

Next Player is licensed under the [GNU General Public License v3.0](LICENSE).
