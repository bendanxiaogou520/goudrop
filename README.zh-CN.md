# goudrop（玽传）

[English](./README.md) | 简体中文

> 手机 ⇄ 电脑双端无损互传工具：零登录、不走第三方云盘、局域网 `53318` 自动发现 + 可选私有 Gist 云信标跨网段找回电脑。
> **GouDrop** — Lossless PC ↔ Android LAN & cross-subnet file/clipboard transfer (Zero-dependency Node.js server + Windows tray widget + Apple iOS HIG Android app).

## 功能特性

- **电脑端全自动免确认接收**：照片/视频自动归档至 `Pictures\phone\`，其他文件存至 `Downloads\`，纯文字自动写入系统剪贴板。
- **安卓端原生体验**：Apple iOS HIG 浅/深色自适应界面，支持 App 内选图/发文件/发文字、系统「分享 → 玽传」直发电脑，收到的照片自动入系统相册（`Pictures/玽传`）。
- **Windows 灵动状态小胶囊（`PhoneStatusTray.cs`）**：原生 C# 系统托盘 + 桌面可拖动小胶囊，实时显示无线 ADB 连接状态与快捷打开控制面板。
- **可选私有 Gist 云信标**：校园网禁用 UDP 广播或跨网段时，可按需配置自己的 GitHub 私有 Gist 实现跨网段发现。
- **无私钥即可编译**：Android 工程 `app/build.gradle` 在未配置 `keystore.properties` 时自动回退 Debug 签名，克隆源码即可直接构建。

## 目录结构

```text
goudrop/
├── pc/
│   ├── server.mjs           # 零依赖 Node.js 服务（UI 127.0.0.1:19876 + 互传 0.0.0.0:53318 + UDP 发现）
│   ├── index.html           # 电脑端 Apple 风控制面板
│   ├── PhoneStatusTray.cs   # Windows 原生托盘与桌面悬浮状态胶囊源码
│   ├── launch.ps1           # 后台检测并拉起服务
│   └── launch.vbs           # 无窗口静默启动入口
├── android/                 # Android 工程源码（包名 com.goudrop.transfer）
│   ├── app/src/main/
│   ├── build.gradle
│   └── build.bat
├── .gitignore
├── LICENSE
└── README.md
```

## 快速开始

### 1. 启动电脑端

要求 Node.js 18+：

```powershell
cd pc
# 可选：自定义配对口令（建议生产环境修改默认值）
$env:GOUDROP_TOKEN = "your-custom-token"
node server.mjs
```

或运行 `launch.ps1` / 双击 `launch.vbs` 无窗口静默启动，浏览器访问 `http://127.0.0.1:19876` 即可看到控制面板。

如需编译桌面悬浮状态胶囊 `PhoneStatusTray.exe`（Windows 自带 .NET Framework `csc.exe`，无需额外 IDE）：

```powershell
C:\Windows\Microsoft.NET\Framework644.0.30319\csc.exe /target:winexe /out:pc\PhoneStatusTray.exe pc\PhoneStatusTray.cs
```

### 2. 编译安卓端

```bash
cd android
gradle assembleDebug
```

若使用本地离线工具链，可按 `android/build.bat` 约定设置 `JAVA_HOME`、`ANDROID_HOME` 与 Gradle 路径；未提供 `keystore.properties` 时会自动使用 Debug 签名打包，**本仓库不包含任何个人签名密钥**。

### 3. 安全与可选云信标说明

- 默认共享校验口令为 `goudrop-v1-change-me`，公开网络使用前请务必在电脑端设置 `GOUDROP_TOKEN` 环境变量，并同步修改 `GouDropServer.java` 中的 `TOKEN` 常量。
- 如需跨网段云信标发现：电脑端同目录创建 `beacon-config.json`（`{"gistId": "<你的私有GistID>"}`）并登录 `gh` CLI；安卓端在 `GouDropServer.java` 的 `BEACON_RAW_URL` 填入该 Gist 的 Raw 地址后重新编译。

## 许可证

[MIT License](./LICENSE)
