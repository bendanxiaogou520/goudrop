<div align="center">
  <img src="./assets/logo.svg" alt="goudrop logo" width="96" height="96" />
  <h1>goudrop</h1>
  <p><b>Lossless PC ↔ Android LAN &amp; cross-subnet file and clipboard transfer</b></p>
  <p>Zero-dependency Node.js server · Windows floating status pill · Apple iOS HIG Android app · Optional private Gist beacon</p>

  <p>
    <a href="https://github.com/bendanxiaogou520/goudrop/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/bendanxiaogou520/goudrop/ci.yml?style=flat-square&logo=githubactions&logoColor=white&label=CI" alt="CI Status" /></a>
    <a href="https://github.com/bendanxiaogou520/goudrop/stargazers"><img src="https://img.shields.io/github/stars/bendanxiaogou520/=flat-square&logo=github" alt="GitHub Stars" /></a>
    <a href="./LICENSE"><img src="https://img.shields.io/badge/License-MIT-007AFF?style=flat-square" alt="MIT License" /></a>
    <img src="https://img.shields.io/badge/Node.js-18%2B-339933?style=flat-square&logo=nodedotjs&logoColor=white" alt="Node.js 18+" />
    <img src="https://img.shields.io/badge/Android-SDK%2034-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android" />
    <img src="https://img.shields.io/badge/Windows-Tray%20Pill-0078D4?style=flat-square&logo=windows&logoColor=white" alt="Windows Tray" />
  </p>

  <p>English | <a href="./README.zh-CN.md">简体中文</a></p>
</div>

---

## Why `goudrop`?

| Scenario | Chat Apps / Cloud Drive | `goudrop` |
| :--- | :--- | :--- |
| **Send photos from phone to PC** | Compresses images, forces login, or waits for cloud upload | Zero-compression raw transfer directly into `Pictures\phone\` |
| **Share from any Android app** | Open app → pick file → wait | Tap **Share → GouDrop** straight from Gallery or any app |
| **Campus Wi-Fi (UDP blocked)** | LAN discovery fails across APs or subnets | 10-IP history memory + optional private GitHub Gist beacon |
| **PC status & quick actions** | Manually hunt for IP or reconnect wireless ADB | Windows system tray + draggable floating status pill (`PhoneStatusTray.cs`) |

## How Discovery & Transfer Work

```mermaid
flowchart LR
  PH["Android App (com.goudrop.transfer)<br/>HTTP/UDP :53318"] <-->|"LAN UDP + Direct HTTP"| PC["PC Server (pc/server.mjs)<br/>UI :19876 · Transfer :53318"]
  PC -->|"Photo/Video"| PIC["Pictures/phone/"]
  PC -->|"Other Files"| DL["Downloads/"]
  PC -->|"Text"| CLIP["System Clipboard"]
  PC -. "Optional cross-subnet IP" .-> GIST["Private GitHub Gist Beacon"]
  GIST -. "No-token raw read" .-> PH
```

## Quick Start

### 1. PC Server & Floating Tray (Windows)

Requires Node.js 18+:

```powershell
cd pc
$env:GOUDROP_TOKEN = "your-custom-token"   # Recommended on shared networks
node server.mjs
```

- Web console: `http://127.0.0.1:19876` (or run `launch.ps1` / double-click `launch.vbs` for silent background launch).
- Optional Windows floating pill (`PhoneStatusTray.exe`, compiles with built-in .NET Framework `csc.exe`):
  ```powershell
  C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe /target:winexe /out:pc\PhoneStatusTray.exe pc\PhoneStatusTray.cs
  ```

### 2. Android App (Keystore-Free Debug Build)

```bash
cd android
gradle assembleDebug
```

- `android/app/build.gradle` automatically falls back to debug signing when `keystore.properties` is absent — **no private signing keys are stored in this repository**.

## Security & Optional Cross-Subnet Beacon

- **Shared Token**: Default token is `goudrop-v1-change-me`. Set `GOUDROP_TOKEN` on PC and update `TOKEN` in `android/app/src/main/java/com/goudrop/transfer/GouDropServer.java` before using on public networks.
- **Optional Private Gist Beacon**: When campus Wi-Fi blocks UDP broadcast, create `pc/beacon-config.json` (`{"gistId": "<YOUR_PRIVATE_GIST_ID>"}`) with `gh` CLI signed in, and paste your Gist's raw URL into `BEACON_RAW_URL` in `GouDropServer.java`.

## FAQ

- **Why is there no prebuilt `.apk` in the repo?** To keep the repository 100% free of personal Gist URLs and signing keys — you can build a clean APK in seconds with `gradle assembleDebug`.
- **Where do received files go on Android?** Photos/videos are inserted directly into `MediaStore` (`Pictures/玽传`), and other files land in `Download/玽传`.

## Contributing & License

Issues and PRs are welcome — see [CONTRIBUTING.md](./CONTRIBUTING.md). Licensed under the [MIT License](./LICENSE).
