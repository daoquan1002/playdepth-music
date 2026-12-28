<div align="center">

![PlayDepth Banner](https://raw.githubusercontent.com/daoquan1002/playdepth-music/refs/heads/main/promotion/banner.png)

# PlayDepth

**A modern, audiophile-grade music player for Android with direct USB DAC output, 64-bit DSP, and synced lyrics.**

[![Version](https://img.shields.io/badge/dynamic/json?url=https%3A%2F%2Fraw.githubusercontent.com%2Fdaoquan1002%2Fplaydepth-music%2Fmain%2Fversion.json&query=%24.version&label=version&prefix=v&style=flat-square&labelColor=13151A&color=2D6294)](https://github.com/daoquan1002/playdepth-music/releases/latest)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&labelColor=13151A&logo=android&logoColor=white)](https://developer.android.com/about/versions/oreo)
[![Languages](https://img.shields.io/badge/Locales-21-5E4595?style=flat-square&labelColor=13151A)](#requirements)
[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-1E6F95?style=flat-square&labelColor=13151A)](LICENSE)
[![Telegram](https://img.shields.io/badge/Telegram-@playdepth-26A5E4?style=flat-square&labelColor=13151A&logo=telegram&logoColor=white)](https://t.me/playdepth)

[Features](#features) · [Screenshots](#screenshots) · [Requirements](#requirements) · [Build](#build-from-source) · [Community & License](#community--license)

</div>

> **Project Scope:** PlayDepth is an open-source personal project shared for transparency and auditability. Please read [CONTRIBUTING.md](CONTRIBUTING.md) before opening an issue.

## Features

- **Bit-Perfect USB DAC Output** — Direct userspace UAC 1.0 / 2.0 / 3.0 playback bypassing Android resampling, with async clock sync, hardware volume control, and Native DSD / DoP / DSD-to-PCM.
- **64-bit Audiophile DSP** — Shared across USB DAC, headphones, speakers, and Bluetooth with per-device presets:
  - 10-band Graphic EQ & 10-band Parametric EQ (with AutoEq import/export)
  - BS2B Crossfeed, Compressor, Stereo Tools, and Surround Virtualizer
  - Built-in soft-limiter and TPDF dither
- **Wide Format Support** — FLAC, WAV (up to 32-bit float), AIFF/AIFC, ALAC, APE, DSF/DFF (DSD), MP3, AAC, Opus, and WMA.
- **Offline Library & WebDAV** — Fast hybrid local scanning, folders, favorites, drag-and-drop playlists, artwork caching, and direct WebDAV streaming with offline caching and encrypted credentials.
- **Synced Lyrics & Translation** — Supports embedded lyrics, LRC, TTML, and YAML (line & word-synced). Includes translation and romanization via free providers, BYOK, and offline ICU transliteration.
- **Modern Material 3 UI** — 100% Jetpack Compose for phones and tablets. Includes **Modern** and **Classic** Now Playing themes, **Wavy** and **Slider** seekbars, an audio-reactive fluid background, Material You colors, and custom wallpapers.
- **Backups & Diagnostics** — Encrypted portable backups, real-time USB DAC telemetry, and shareable debug logs.

## Screenshots

<table>
  <tr>
    <td width="50%"><img src="https://raw.githubusercontent.com/daoquan1002/playdepth-music/refs/heads/main/promotion/1.jpg" width="100%" alt="Library"/></td>
    <td width="50%"><img src="https://raw.githubusercontent.com/daoquan1002/playdepth-music/refs/heads/main/promotion/2.jpg" width="100%" alt="Now Playing"/></td>
  </tr>
  <tr>
    <td colspan="2"><img src="https://raw.githubusercontent.com/daoquan1002/playdepth-music/refs/heads/main/promotion/3.jpg" width="100%" alt="Tablet and Landscape"/></td>
  </tr>
</table>

## Requirements

- **OS:** Android 8.0+ (`arm64-v8a` and `armeabi-v7a`)
- **USB Audio:** Device with USB Host support for direct USB DAC output

<details>
<summary><strong>Supported Languages (21)</strong></summary>

English, Vietnamese, German, Spanish, French, Indonesian, Italian, Norwegian Bokmål, Polish, Portuguese, Romanian, Turkish, Russian, Ukrainian, Arabic, Persian, Hindi, Korean, Japanese, Simplified Chinese, Traditional Chinese.

</details>

## Build from Source

Requires **JDK 17**, **Android SDK 36**, **NDK `29.0.14206865`**, and **CMake `3.22.1`**.

```bash
git clone https://github.com/daoquan1002/playdepth-music.git
cd playdepth-music
./gradlew assembleDebug
```

## Community & License

- **Updates:** Follow the [Telegram Channel](https://t.me/playdepth) for releases and news.
- **Contributing:** See [CONTRIBUTING.md](CONTRIBUTING.md) for bug reports and DAC feedback.
- **Credits:** Built with [AndroidX Media3](https://github.com/androidx/media), [FFmpeg](https://ffmpeg.org/) (via [Jellyfin Media3](https://github.com/jellyfin/jellyfin-androidtv)), [LRCLIB](https://lrclib.net/), and [LyricsPlus](https://github.com/ibratabian17/LyricsPlus)
- **License:** Distributed under the **GNU General Public License v3.0 (GPL-3.0)**. See [LICENSE](LICENSE) for details.
