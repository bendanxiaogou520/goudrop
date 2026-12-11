# goudrop

English | [简体中文](./README.zh-CN.md)

> Lossless PC ↔ Android LAN & cross-subnet file and clipboard transfer tool — zero accounts, no cloud drive middleman, automatic `53318` discovery, plus optional private GitHub Gist beacon for campus/NAT networks.

## Features

- **Zero-Confirmation Auto-Receive (PC)**: Photos and videos automatically route to `Pictures\phone\`, other files to `Downloads\`, and plain text directly to your system clipboard.
- **Native Android App (Apple iOS HIG)**: Adaptive Light/Dark UI supporting in-app media/file/text picking, Android system **Share → GouDrop** direct send, and automatic `MediaStore` album insertion (`Pictures/玽传`).
- **Windows Floating Status Pill (`PhoneStatusTray.cs`)**: Dependency-free C# system tray + draggable desktop status pill showing live wireless ADB connection status and quick launch to the web console.
- **Optional Private Gist Beacon**: When UDP broadcast is blocked (e.g. campus Wi-Fi or cross-subnet), configure your own private GitHub Gist so the Android app can locate your PC's latest LAN IP automatically.
- **Keystore-Free Debug Builds**: `android/app/build.gradle` automatically falls back to debug signing when `keystore.properties` is absent — clone and build right away.

## Directory Structure

```text
goudrop/
├── pc/
│   ├── server.mjs           # Zero-dependency Node.js server (UI 127.0.0.1:19876 + Transfer 0.0.0.0:53318 + UDP)
│   ├── index.html           # Apple-style desktop web console
│   ├── PhoneStatusTray.cs   # Windows native tray & draggable status pill source
│   ├── launch.ps1           # Background server launcher
│   └── launch.vbs           # Windowless silent launcher
├── android/                 # Android project (package: com.goudrop.transfer)
│   ├── app/src/main/
│   ├── build.gradle
│   └── build.bat
├── .gitignore
├── LICENSE
├── README.md
└── README.zh-CN.md
```

## Quick Start

### 1. Start the PC Server

Requires Node.js 18+:

```powershell
cd pc
# Optional: set a custom shared token (recommended outside trusted home LANs)
$env:GOUDROP_TOKEN = "your-custom-token"
node server.mjs
```

Or run `launch.ps1` / double-click `launch.vbs` for silent background startup, then open `http://127.0.0.1:19876` in your browser.

To compile the optional Windows tray & floating pill (`PhoneStatusTray.exe`) using the built-in .NET Framework `csc.exe`:

```powershell
C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe /target:winexe /out:pc\PhoneStatusTray.exe pc\PhoneStatusTray.cs
```

### 2. Build the Android App

```bash
cd android
gradle assembleDebug
```

If using a local offline toolchain, adjust `JAVA_HOME`, `ANDROID_HOME`, and Gradle paths in `android/build.bat`. No private signing keys are included in this repository.

### 3. Security & Optional Cloud Beacon

- Default shared token is `goudrop-v1-change-me`. Change `GOUDROP_TOKEN` on PC and `TOKEN` in `android/app/src/main/java/com/goudrop/transfer/GouDropServer.java` before using on shared networks.
- For cross-subnet discovery via private Gist: create `pc/beacon-config.json` (`{"gistId": "<YOUR_PRIVATE_GIST_ID>"}`) with `gh` CLI signed in, and paste that Gist's raw JSON URL into `BEACON_RAW_URL` in `GouDropServer.java`.

## License

[MIT License](./LICENSE)
