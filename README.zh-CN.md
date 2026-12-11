<div align="center">
  <img src="./assets/logo.svg" alt="goudrop logo" width="96" height="96" />
  <h1>goudrop（玽传）</h1>
  <p><b>电脑 ⇄ 安卓双端无损局域网与跨网段互传工具</b></p>
  <p>零依赖 Node.js 服务端 · Windows 桌面悬浮状态胶囊 · Apple iOS HIG 安卓 App · 可选私有 Gist 云信标</p>

  <p>
    <a href="https://github.com/bendanxiaogou520/goudrop/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/bendanxiaogou520/goudrop/ci.yml?style=flat-square&logo=githubactions&logoColor=white&label=CI" alt="CI Status" /></a>
    <a href="https://github.com/bendanxiaogou520/goudrop/stargazers"><img src="https://img.shields.io/github/stars/bendanxiaogou520/=flat-square&logo=github" alt="GitHub Stars" /></a>
    <a href="./LICENSE"><img src="https://img.shields.io/badge/License-MIT-007AFF?style=flat-square" alt="MIT License" /></a>
    <img src="https://img.shields.io/badge/Node.js-18%2B-339933?style=flat-square&logo=nodedotjs&logoColor=white" alt="Node.js 18+" />
    <img src="https://img.shields.io/badge/Android-SDK%2034-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android" />
    <img src="https://img.shields.io/badge/Windows-Tray%20Pill-0078D4?style=flat-square&logo=windows&logoColor=white" alt="Windows Tray" />
  </p>

  <p><a href="./README.md">English</a> | 简体中文</p>
</div>

---

## 为什么做 `goudrop`？

| 使用场景 | 微信 / 网盘 / 数据线 | `goudrop（玽传）` |
| :--- | :--- | :--- |
| **手机发原图/视频到电脑** | 微信压缩画质、网盘限速、数据线插拔麻烦 | 免确认直收原图/视频自动归档进 `Pictures\phone\` |
| **相册 / 其他 App 直接发** | 必须先切回传输软件再翻找文件 | 在系统相册点 **「分享 → 玽传」** 一步直发电脑 |
| **校园网禁广播 / 跨网段** | 换个教学楼或连热点就找不到电脑 | 10 条历史 IP 记忆 + 可选私有 GitHub Gist 云信标自动找回 |
| **电脑端状态一眼可见** | 每次都要查无线 ADB 是否在线 | 原生托盘 + 桌面可拖动灵动胶囊（`PhoneStatusTray.cs`） |

## 架构与跨网段发现流程

```mermaid
flowchart LR
  PH["安卓端 (com.goudrop.transfer)<br/>HTTP/UDP :53318"] <-->|"局域网 UDP + 直连 HTTP"| PC["电脑端 (pc/server.mjs)<br/>面板 :19876 · 互传 :53318"]
  PC -->|"照片 / 视频"| PIC["Pictures/phone/"]
  PC -->|"其他文件"| DL["Downloads/"]
  PC -->|"纯文本"| CLIP["系统剪贴板"]
  PC -. "可选同步内网 IP" .-> GIST["私有 GitHub Gist 云信标"]
  GIST -. "免密钥读取最新地址" .-> PH
```

## 快速上手

### 1. 启动电脑端与悬浮状态胶囊

要求 Node.js 18+：

```powershell
cd pc
$env:GOUDROP_TOKEN = "your-custom-token"   # 公共网络下建议修改默认口令
node server.mjs
```

- 浏览器打开 `http://127.0.0.1:19876`（也可运行 `launch.ps1` 或双击 `launch.vbs` 无窗口后台自启）。
- 编译可选桌面灵动胶囊 `PhoneStatusTray.exe`（使用 Windows 自带 .NET `csc.exe`）：
  ```powershell
  C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe /target:winexe /out:pc\PhoneStatusTray.exe pc\PhoneStatusTray.cs
  ```

### 2. 编译安卓端（无私钥直接 Debug 编译）

```bash
cd android
gradle assembleDebug
```

- `android/app/build.gradle` 在没有 `keystore.properties` 时会自动回退 Debug 签名，**本仓库不含任何个人签名密钥**。

## 安全与可选云信标说明

- **修改共享口令**：默认口令为 `goudrop-v1-change-me`，在共享网络使用前请通过 `GOUDROP_TOKEN` 环境变量和 `GouDropServer.java` 中的 `TOKEN` 常量同步修改。
- **可选私有 Gist 云信标**：若校园网禁用 UDP 广播，可在 `pc/` 下新建 `beacon-config.json`（`{"gistId": "<你的私有GistID>"}`）并登录 `gh` CLI，再把 Gist Raw 地址填入 `GouDropServer.java` 的 `BEACON_RAW_URL`。

## 常见问题

- **为什么仓库里没直接放预编译 APK？** 为保证仓库完全脱敏（不含个人 Gist 地址和签名证书），源码克隆后用 `gradle assembleDebug` 即可干净编译。
- **手机端收到的照片和文件存在哪？** 照片/视频自动写入系统相册（`Pictures/玽传`），其他文件存入 `Download/玽传`。

## 参与贡献与许可证

欢迎提 Issue 或 PR，参见 [CONTRIBUTING.md](./CONTRIBUTING.md)。基于 [MIT License](./LICENSE) 开源。
