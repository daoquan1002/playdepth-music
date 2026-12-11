![banner](https://raw.githubusercontent.com/daoquan1002/playdepth-music/refs/heads/main/promotion/banner.png)

# PlayDepth

An audiophile-grade offline music player for Android, built with Jetpack Compose, Material 3, AndroidX Media3, FFmpeg, and a custom userspace USB DAC driver.

> **Project Scope:** PlayDepth is a personal open-source project published for transparency and auditability—allowing users to inspect local file handling, permissions, and USB audio routing, or build directly from source. Please review [CONTRIBUTING.md](CONTRIBUTING.md) before opening an issue.

## Key Features

- **Bit-Perfect USB DAC Output:** Direct userspace USB Audio Class (UAC 1.0 / 2.0 / 3.0) bypassing Android's `AudioFlinger` resampling. Supports asynchronous feedback clock sync, UAC hardware volume control, and Native DSD / DoP / DSD-to-PCM.
- **Broad Format Support:** FLAC, WAV (up to 32-bit float), AIFF/AIFC, DSF/DFF (DSD), ALAC, APE, WMA, MP3, AAC, and Opus.
- **Smart Offline Library:** Hybrid MediaStore and direct filesystem scanner, playlist/favorites management, deduplicated artwork caching, synced/static lyrics (online & offline), and detailed audio spec inspection.
- **Adaptive Material 3 UI:** 100% Jetpack Compose interface tailored for phones and tablets, featuring **Classic** and **Modern** edge-to-edge Now Playing themes.
- **Built-in Diagnostics:** Real-time USB DAC telemetry and a ring-buffered debug logger with shareable reports for hardware troubleshooting.

## Screenshots

<table>
  <tr>
    <td width="50%"><img src="https://raw.githubusercontent.com/daoquan1002/playdepth-music/refs/heads/main/promotion/1.jpg" width="100%" alt="Screenshot 1"/></td>
    <td width="50%"><img src="https://raw.githubusercontent.com/daoquan1002/playdepth-music/refs/heads/main/promotion/2.jpg" width="100%" alt="Screenshot 2"/></td>
  </tr>
  <tr>
    <td colspan="2"><img src="https://raw.githubusercontent.com/daoquan1002/playdepth-music/refs/heads/main/promotion/3.jpg" width="100%" alt="Screenshot 3"/></td>
  </tr>
</table>

## Compatibility & Requirements

- **OS:** Android 8.0+ (`arm64-v8a` and `armeabi-v7a`)
- **Tested Devices:** POCO M4 Pro 5G, Redmi Note 3 Pro, vivo Y21
- **Tested USB DACs:** FiiO KA11, FiiO KA3

## Community & License

- **Updates:** Follow the [Telegram Channel](https://t.me/playdepth) for release notes and announcements.
- **License:** Distributed under the **GNU General Public License v3.0 (GPL-3.0)**. See [LICENSE](LICENSE) for details.
