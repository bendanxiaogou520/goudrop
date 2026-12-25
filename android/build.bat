@echo off
setlocal

cd /d "%~dp0"

echo === Build LiteDrop Android APK ===
if exist "%~dp0gradlew.bat" (
  call "%~dp0gradlew.bat" assembleRelease --no-daemon
) else (
  where gradle >nul 2>&1
  if errorlevel 1 (
    echo [FAIL] Gradle not found in PATH. Install Gradle 8.7+ or open android/ in Android Studio.
    exit /b 1
  )
  call gradle assembleRelease --no-daemon
)

if errorlevel 1 (
  echo [FAIL] Build failed.
  exit /b 1
)

echo [OK] Build succeeded: app\build\outputs\apk\release\
endlocal
