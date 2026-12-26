<div align="center">

# Vane

A minimal, glassy Android music player.

[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-black.svg?style=flat-square)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android-black.svg?style=flat-square)](#installation)
[![Status](https://img.shields.io/badge/Status-Active-black.svg?style=flat-square)](#)

[Installation](#installation) • [Features](#features) • [Build from Source](#build-from-source) • [License & Credits](#license--credits)

</div>

---

## About

**Vane** is a modified fork of [AETHER](https://github.com/GHOSTxASR/AETHER) (based on v3.2, branched on 26 December 2026).

**Changes from upstream AETHER 3.2:**
- Renamed to **Vane** with a new application ID
- Updated placeholder app icon
- Built-in self-updater disabled

---

## Features

- Minimal, clean playback interface
- Lightweight and focused on core audio playback
- No built-in auto-updater (manual updates via GitHub Releases)

---

## Installation

You don't need to build anything to use Vane—just grab the APK directly from GitHub:

### On Android (Mobile Browser)
1. **Scroll down** on this repository page until you see the **Releases** section (below the file list and README).
2. Tap on the **latest release** of **Vane** (it will have a `Latest` badge next to it).
3. Scroll to **Assets** and tap the `.apk` file to download it.
4. Once downloaded, tap the file notification (or find it in your **Downloads** folder) to open it.
5. If prompted, allow **Install unknown apps** for your browser or file manager, then tap **Install**.

> **Direct shortcut:** You can also jump straight to the **[Releases page](../../releases)** without scrolling.

> **Note:** Because the built-in self-updater is disabled, check the **Releases** section occasionally to download newer versions.

---

## Build from Source

If you want to compile the app yourself:

### Requirements
- **JDK 17** or newer
- **Android SDK** (API 37)
- A connected Android device with USB debugging enabled (or an emulator)

### Steps
```bash
git clone <your-repo-url>
cd Vane
./gradlew :app:installDebug
