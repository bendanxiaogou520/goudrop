# Contributing to LiteDrop

Thank you for your interest in contributing to **LiteDrop**!

## Development Workflow

1. Fork this repository and create a branch from `main` (e.g., `feat/my-improvement` or `fix/issue-123`).
2. Keep pull requests focused and concise.
3. If you edit `android/web/index.html`, always keep `android/app/src/main/assets/index.html` byte-for-byte identical (or run Gradle `copyWebAsset`).
4. Run local verification before opening a PR:
   - **PC server syntax**: `node --check pc/server.mjs`
   - **Floating tray build (Windows)**:
     ```powershell
     C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe /nologo /warnaserror+ /target:winexe /optimize+ /r:System.Windows.Forms.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll /out:$env:TEMP\PhoneStatusTray.exe pc\PhoneStatusTray.cs
     ```
   - **Android build**: `cd android && gradle assembleRelease` (falls back to debug signing automatically without `keystore.properties`).

## Privacy & Security Rules

Never commit:
- Private signing keystores (`*.jks`, `keystore.properties`)
- Personal Gist IDs, tokens, LAN IPs, or absolute user home paths
- Runtime state or build artifacts (`beacon-config.json`, `history.json`, `last-*.json`, `tray-settings.json`, `*.apk`, `*.exe`)

## Pull Request Checklist

- [ ] Changes pass all CI checks in `.github/workflows/ci.yml`
- [ ] No personal paths, credentials, or untracked binaries added
- [ ] Both `README.md` and `README.zh-CN.md` updated if user-facing behavior changed
