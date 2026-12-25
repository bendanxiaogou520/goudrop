<div align="center">
  <img src="assets/logo.png" width="110" alt="LiteDrop Logo" />
  <h1><b>轻传 (LiteDrop)</b></h1>
  <p><b>极简轻量、零云端、无损直传的 Windows ⇄ 安卓文件与剪贴板互传工具</b></p>
  <p>零依赖 Node.js 本地服务 · Windows 桌面悬浮拖放小胶囊 · 428 KB 原生安卓 App · 可选跨网段云信标</p>

  <p>
    <a href="./README.md">English</a> | <b>简体中文</b>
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

## 核心亮点 (v1.1.0)

- **桌面小胶囊拖放秒传（`PhoneStatusTray.exe`）**：常驻桌面的毛玻璃感可拖动悬浮胶囊，双状态实时联动（轻传局域网在线状态 + 无线/有线 ADB 投屏状态）。无需打开网页，直接把文件或多选文件拖到小胶囊上即可秒发手机。
- **`Ctrl+V` 截图无损直传**：电脑截完图无需另存为，在本地控制面板直接按 `Ctrl+V`，高清原图自动秒进手机相册。
- **拖拽整文件夹递归发送**：支持把整个多层目录直接拖进网页发送区，自动递归遍历并按序流式发送。
- **实时网速与中途一键取消**：每个传输任务独立展示进度条与实时网速（MB/s），大文件传错随时一键中止。
- **零云端、无压缩满速直传**：纯内网 `53318` 端口 HTTP 流式传输，不走任何第三方云端中转，不压缩画质、不限速、无需登录。
- **428 KB 极简安卓安装包**：纯原生 Java + Android `MediaStore` + R8 代码与资源混淆精简，无臃肿跨端运行时，秒装秒开。
- **后台常驻不断传与合规存储**：内置前台传输服务（`LiteDropService`），切后台或锁屏也能稳稳传完；完整支持 HTTP `Transfer-Encoding: chunked` 流式解码；按 Android 规范自动归档至 `Pictures/轻传`、`Movies/轻传` 与 `Download/轻传`。
- **任意 App 一步直发电脑**：在系统相册、文件管理器或微信内点 **「分享 → 轻传」** 即可免确认直达电脑——照片/视频自动归档进 `Pictures\phone\`，其他文件存入 `Downloads\`，纯文本直接写入电脑剪贴板。

---

## 局域网与跨网段架构流程

```mermaid
flowchart LR
  PH["安卓端 App (HTTP/UDP :53318)"] <-->|"局域网 UDP 广播 + 直连 HTTP"| PC["Windows 电脑端 (面板 :19876 / 互传 :53318)"]
  PILL["桌面悬浮小胶囊 (PhoneStatusTray.exe)"] -->|"拖放秒传 / 双状态联动"| PC
  PC -->|"照片 / 视频"| PIC["Pictures/phone/"]
  PC -->|"其他文件"| DL["Downloads/"]
  PC -->|"纯文本"| CLIP["系统剪贴板"]
  PH -->|"MediaStore 合规归档"| MEDIA["相册(Pictures/Movies) 与 Download/轻传"]
  PC -.->|"可选：同步本机局域网 IP"| BEACON["可选私有 GitHub Gist 云信标"]
  BEACON -.->|"可选：跨网段自动找回"| PH
```

1. **开箱即用纯局域网发现**：默认通过 UDP `53318` 广播 + 历史 IP 快速探测 + 手动输入 IP 完成连接，断网纯内网环境零依赖直连。
2. **可选跨网段云信标**：若校园网或企业网禁止跨 AP 的 UDP 广播，可按需配置自己的私有 GitHub Gist 信标实现换教学楼/跨网段自动找回。

---

## 横向对比

| 维度 | 轻传 (LiteDrop) | 微信 / QQ 文件助手 | LocalSend | AirDrop (隔空投送) |
| :--- | :---: | :---: | :---: | :---: |
| **Windows ⇄ 安卓原生体验** | 支持 | 支持 | 支持 | 不支持（仅苹果生态） |
| **零云端纯局域网直传** | 是 | 否（走云端中转） | 是 | 是 |
| **原图原视频无损传输** | 是 | 默认压缩画质 | 是 | 是 |
| **桌面悬浮胶囊拖放秒传** | 支持 | 不支持 | 不支持 | 不支持 |
| **`Ctrl+V` 贴图直发手机** | 支持 | 支持 | 有限支持 | 不支持 |
| **拖整个文件夹递归发送** | 支持 | 需打包压缩 | 支持 | 支持 |
| **实时网速与中途取消** | 支持 | 部分支持 | 支持 | 部分支持 |
| **免弹窗确认直接落盘** | 支持 | 需手动点下载 | 可选配置 | 每次需点接受 |
| **安卓安装包体积** | **428 KB** | 200+ MB | ~25 MB | 系统内置 |
| **可选跨网段 IP 云信标** | 支持 | 云端中转 | 手动填 IP | 不支持 |

---

## 快速上手

### 方式一：直接下载预编译安装包（推荐）

前往 [GitHub Releases](https://github.com/bendanxiaogou520/lite-drop/releases/latest) 下载最新版本成品：

1. **安卓手机**：安装 `LiteDrop-Android-v1.1.0.apk`，打开后按提示授予通知与存储权限，确保后台传输服务稳定运行。
2. **Windows 电脑**（需先安装 [Node.js 18+](https://nodejs.org/)）：
   - 解压 `LiteDrop-Windows-v1.1.0.zip` 到任意英文或中文目录。
   - 双击 `PhoneStatusTray.exe` 即可无窗口后台拉起服务并显示桌面小胶囊；或运行 `launch.vbs` / `launch.ps1` 直接打开本地控制面板 `http://127.0.0.1:19876`。
3. 手机和电脑连入同一 Wi-Fi 或手机热点，等待几秒胶囊变绿即可互传：直接把文件拖到小胶囊、在面板按 `Ctrl+V` 发截图、或在手机相册点 **「分享 → 轻传」**。

### 方式二：从源码直接启动电脑端

```powershell
git clone https://github.com/bendanxiaogou520/lite-drop.git
cd lite-drop/pc
node server.mjs
```

随后浏览器访问 `http://127.0.0.1:19876`（也可运行 `powershell -ExecutionPolicy Bypass -File .\launch.ps1` 后台静默启动）。

---

## 进阶配置

### 1. 自定义局域网口令（`LITEDROP_TOKEN`）

为保证开箱即用，默认口令为 `litedrop-lan-v1`。若在宿舍公网、图书馆或公共 Wi-Fi 下使用，强烈建议两端同步修改为自定义口令：

- **电脑端（PowerShell 环境变量）**：
  ```powershell
  $env:LITEDROP_TOKEN = "your-secret-token"
  node pc/server.mjs
  ```
- **安卓端**：修改 [`android/app/src/main/java/com/litedrop/app/LiteDropServer.java`](./android/app/src/main/java/com/litedrop/app/LiteDropServer.java) 中的 `TOKEN` 常量并重新编译。

### 2. 可选跨网段私有 Gist 云信标

默认情况下云信标**完全关闭**（`BEACON_RAW_URL = ""` 且未配置 Gist ID），应用不会发起任何公网请求。

如遇校园网屏蔽 UDP 广播导致跨网段搜不到电脑，可按需开启：
1. 在自己的 GitHub 账号下新建一个私密 Gist（Secret Gist），内含文件 `litedrop-pc-beacon.json`（初始内容填 `{}`）。
2. 在 Windows 安装并登录 [GitHub CLI (`gh`)](https://cli.github.com/)，然后通过以下任一方式开启电脑端上报：
   - 设置环境变量：
     ```powershell
     $env:LITEDROP_BEACON_GIST_ID = "<你的GistID>"
     node pc/server.mjs
     ```
   - 或在 `pc/` 目录新建本地配置文件 `beacon-config.json`（已被 `.gitignore` 忽略）：
     ```json
     { "gistId": "<你的GistID>" }
     ```
3. 将该 Gist 的 Raw 地址（`https://gist.githubusercontent.com/<用户名>/<GistID>/raw/litedrop-pc-beacon.json`）填入 [`LiteDropServer.java`](./android/app/src/main/java/com/litedrop/app/LiteDropServer.java) 的 `BEACON_RAW_URL` 并重新编译 APK。

---

## 自编译指南

### 编译 Windows 桌面小胶囊（`PhoneStatusTray.exe`）

无需安装 Visual Studio，直接使用 Windows 系统自带 .NET Framework 4.x 编译器即可：

```powershell
C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe `
  /nologo /warnaserror+ /target:winexe /optimize+ `
  /r:System.Windows.Forms.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll `
  /out:pc\PhoneStatusTray.exe pc\PhoneStatusTray.cs
```

### 编译安卓 APK

环境要求：JDK 17、Android SDK (API 34)、Gradle 8.7+（或直接用 Android Studio 打开 `android/` 目录）：

```powershell
cd android
gradle assembleRelease
```

> **无私钥直接编译**：当 `android/keystore.properties` 不存在时，`android/app/build.gradle` 会自动回退为 Debug 签名，本仓库不包含任何私人签名证书，任何人克隆后均可一键编译安装。

---

## 参与贡献与开源协议

欢迎提交 Issue 或 Pull Request，详情请参阅 [CONTRIBUTING.md](./CONTRIBUTING.md)。

本项目基于 [MIT License](./LICENSE) 开源。
