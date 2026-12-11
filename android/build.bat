@echo off
setlocal

set "JAVA_HOME=C:\android-toolchain\jdk\jdk-17.0.20.1+1"
set "ANDROID_HOME=C:\android-toolchain\sdk"
set "ANDROID_SDK_ROOT=C:\android-toolchain\sdk"
set "GRADLE_USER_HOME=C:\android-toolchain\gradle-home"
set "PATH=%JAVA_HOME%\bin;%PATH%"

cd /d "%~dp0"

echo === Build GouDrop APK ===
call C:\android-toolchain\gradle\gradle-8.7\bin\gradle.bat assembleRelease --offline --no-daemon

if errorlevel 1 (
  echo [FAIL] build failed
  exit /b 1
)

echo [OK] build success
endlocal
