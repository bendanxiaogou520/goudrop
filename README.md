<div align="center">
  <img src="assets/logo.png" width="110" alt="LiteDrop Logo" />
  <h1><b>LiteDrop</b></h1>
  <p><b>Ultra-lightweight, zero-cloud, lossless PC ↔ Android file &amp; clipboard transfer</b></p>
  <p>Zero-dependency Node.js server · Windows floating drag-and-drop pill · 428 KB native Android app · Optional cross-subnet beacon</p>

  <p>
    <b>English</b> | <a href="./README.zh-CN.md">简体中文</a>
  </p>

  <p>
    <a href="https://github.com/bendanxiaogou520/lite-drop/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/bendanxiaogou520/lite-drop/ci.yml?branch=main&style=flat-square&logo=githubactions&logoColor=white&label=CI" alt="CI Status" /></a>
    <a href="https://github.com/bendanxiaogou520/lite-drop/releases/latest"><img src="https://img.shields.io/github/v/release/bendanxiaogou520/lite-drop?style=flat-square&logo=github&color=007AFF&label=Release" alt="Latest Release" /></a>
    <a href="https://github.com/bendanxiaogou520/lite-drop/stargazers"><img src="https://img.shields.io/github/stars/bendanxiaogou520/lite-drop?style=flat-square&logo=github&color=F5A623" alt="GitHub Stars" /></a>
    <a href="./LICENSE"><img src="https://img.shields.io/badge/License-MIT-34C759?style=flat-square" alt="MIT License" /></a>
    <img src="https://img.shields.io/badge/Platform-Windows%2010%2F11%20%26%20Android%208%2B-0A84FF?style=flat-square" alt="Platform" />
    <img src="https://img.shields.io/badge/Privacy-Zero%20Cloud-1C1C1E?style=flat-square" alt="Zero Cloud" />
  </p>
</div>

---

## Highlights (v1.1.0)

- **Floating Drag-and-Drop Pill (`PhoneStatusTray.exe`)**: Always-on-top translucent Windows desktop pill with live dual-status sync (LiteDrop LAN status + wireless/USB ADB status). Drag any file or multi-file selection straight onto the pill to beam it to your phone instantly—no browser window required.
- **Instant `Ctrl+V` Screenshot Push**: Copy or snip any screenshot on Windows, press `Ctrl+V` in the local console, and deliver the full-resolution PNG directly to your phone's gallery.
- **Recursive Folder Drag-and-Drop**: Drop entire nested folders onto the PC console to stream every file in order while preserving progress visibility.
- **Live Throughput & One-Click Cancel**: Per-task progress bars with real-time transfer speed (MB/s) and instant mid-flight abort (`XHR.abort()`).
- **Zero-Cloud, Bit-Exact Lossless Transfer**: Pure local-network HTTP streaming over port `53318`—no third-party servers, no sign-in, no image compression, and no bandwidth throttling.
- **Tiny 428 KB Native Android APK**: Built with raw Java + Android `MediaStore` + R8 shrinking and resource optimization. No bloated cross-platform runtimes.
- **Reliable Background Foreground Service**: Dedicated Android `LiteDropService` keeps transfers alive when switching apps or locking the screen, with full HTTP `Transfer-Encoding: chunked` streaming support and compliant Android storage (`Pictures/LiteDrop`, `Movies/LiteDrop`, `Download/LiteDrop` under localized album folders).
- **Share from Any Android App**: Tap **Share → LiteDrop** from your gallery, file manager, or browser to send straight to your PC—photos/videos land in `Pictures/phone/`, other files in `Downloads/`, and plain text goes straight to the Windows clipboard.

---

## Architecture & Discovery Flow

```mermaid
flowchart LR
  PH["Android App (HTTP/UDP :53318)"] <-->|"LAN UDP Broadcast + Direct HTTP"| PC["Windows PC Server (UI :19876 / Drop :53318)"]
  PILL["Desktop Floating Pill (PhoneStatusTray.exe)"] -->|"Drag-and-Drop / Dual Status"| PC
  PC -->|"Photos & Videos"| PIC["Pictures/phone/"]
  PC -->|"Other Files"| DL["Downloads/"]
  PC -->|"Plain Text"| CLIP["Windows Clipboard"]
  PH -->|"MediaStore Compliant"| MEDIA["Gallery Photos & Movies / Downloads"]
  PC -.->|"Optional: Publish LAN IPs"| BEACON["Optional Private GitHub Gist Beacon"]
  BEACON -.->|"Optional: Cross-Subnet Lookup"| PH
```

1. **Out-of-the-box LAN Discovery**: UDP broadcast on port `53318` + remembered recent IP probing + one-tap manual IP entry—works offline with zero external dependencies.
2. **Optional Cross-Subnet Cloud Beacon**: On restricted campus or corporate Wi-Fi where UDP broadcast is blocked, you can optionally connect a private GitHub Gist so both devices find each other automatically across subnets.

---

## Comparison

| Feature | LiteDrop | Chat Apps (WeChat / Telegram) | LocalSend | AirDrop |
| :--- | :---: | :---: | :---: | :---: |
| **Windows ↔ Android native workflow** | Yes | Yes | Yes | No (Apple only) |
| **Zero cloud / 100% local LAN** | Yes | No | Yes | Yes |
| **Lossless original photos & videos** | Yes | Compressed by default | Yes | Yes |
| **Desktop floating drag-and-drop pill** | Yes | No | No | No |
| **`Ctrl+V` clipboard image push** | Yes | Yes | Limited | No |
| **Recursive folder drag-and-drop** | Yes | Zipped / limited | Yes | Yes |
| **Real-time speed & mid-transfer cancel** | Yes | Partial | Yes | Partial |
| **Zero-confirmation auto-receive** | Yes | Manual download | Optional | Prompt required |
| **Android APK footprint** | **428 KB** | 200+ MB | ~25 MB | Built-in |
| **Optional cross-subnet IP beacon** | Yes | Cloud relay | Manual IP | No |

---

## Quick Start

### Option A: Prebuilt Release Packages (Recommended)

Download the latest release assets from [GitHub Releases](https://github.com/bendanxiaogou520/lite-drop/releases/latest):

1. **Android**: Install `LiteDrop-Android-v1.1.0.apk`, launch the app, and grant storage/notification permissions so the background transfer service stays active.
2. **Windows** (requires [Node.js 18+](https://nodejs.org/)):
   - Extract `LiteDrop-Windows-v1.1.0.zip` to any folder.
   - Double-click `PhoneStatusTray.exe` to start the floating pill and background server silently, **or** run `launch.vbs` / `launch.ps1` to open the web console at `http://127.0.0.1:19876`.
3. Connect both devices to the same Wi-Fi or mobile hotspot. Within seconds the pill turns green—drop files onto the pill, press `Ctrl+V` in the console, or tap **Share → LiteDrop** on Android.

### Option B: Run PC Server Directly from Source

```powershell
git clone https://github.com/bendanxiaogou520/lite-drop.git
cd lite-drop/pc
node server.mjs
```

Then open `http://127.0.0.1:19876` in your browser (or launch silently via `powershell -ExecutionPolicy Bypass -File .\launch.ps1`).

---

## Configuration

### 1. Custom Shared Token (`LITEDROP_TOKEN`)

By default, LiteDrop uses the LAN token `litedrop-lan-v1` so both apps pair out of the box on private networks. On shared or public Wi-Fi, set your own token:

- **PC (Windows PowerShell)**:
  ```powershell
  $env:LITEDROP_TOKEN = "your-secret-token"
  node pc/server.mjs
  ```
- **Android**: Update `TOKEN` in [`android/app/src/main/java/com/litedrop/app/LiteDropServer.java`](./android/app/src/main/java/com/litedrop/app/LiteDropServer.java) to match before building.

### 2. Optional Cross-Subnet Cloud Beacon

Out of the box, the cloud beacon is **disabled** (`BEACON_RAW_URL = ""` and no Gist configured) so LiteDrop makes zero outbound internet requests.

If your campus or office Wi-Fi blocks UDP broadcasts across access points:
1. Create a secret GitHub Gist containing a file named `litedrop-pc-beacon.json` (initial content `{}`).
2. Sign in with [GitHub CLI (`gh`)](https://cli.github.com/) on Windows, and enable beacon publishing via either:
   - Environment variable:
     ```powershell
     $env:LITEDROP_BEACON_GIST_ID = "<your-gist-id>"
     node pc/server.mjs
     ```
   - Or create `pc/beacon-config.json` (git-ignored):
     ```json
     { "gistId": "<your-gist-id>" }
     ```
3. Set `BEACON_RAW_URL` in [`LiteDropServer.java`](./android/app/src/main/java/com/litedrop/app/LiteDropServer.java) to your Gist's raw URL (`https://gist.githubusercontent.com/<user>/<gist-id>/raw/litedrop-pc-beacon.json`) and rebuild the APK.

---

## Build from Source

### Windows Floating Pill (`PhoneStatusTray.exe`)

No Visual Studio required—compile with the built-in Windows .NET Framework 4.x compiler:

```powershell
C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe `
  /nologo /warnaserror+ /target:winexe /optimize+ `
  /r:System.Windows.Forms.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll `
  /out:pc\PhoneStatusTray.exe pc\PhoneStatusTray.cs
```

### Android APK

Requires JDK 17, Android SDK (API 34), and Gradle 8.7+ (or open `android/` directly in Android Studio):

```powershell
cd android
gradle assembleRelease
```

> **Keystore-free builds**: If `android/keystore.properties` is not present, `android/app/build.gradle` automatically falls back to debug signing so anyone can build and install locally without private signing keys.

---

## Contributing & License

Contributions, bug reports, and feature ideas are welcome! Please read [CONTRIBUTING.md](./CONTRIBUTING.md) before opening a Pull Request.

Released under the [MIT License](./LICENSE).
