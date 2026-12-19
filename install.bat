@echo off
chcp 65001 >nul
setlocal EnableDelayedExpansion
cd /d "%~dp0"

set "APK=%~dp0dist\DD-DarkestLauncher.apk"

if /i "%~1"=="--no-build" goto :find_adb

echo ============================================
echo   打包最新 APK
echo ============================================
set "PY=py"
where py >nul 2>nul || set "PY=python"
%PY% "%~dp0tools\pack.py"
if errorlevel 1 (
    echo.
    echo [失败] 打包失败，请检查上面的报错。
    pause
    exit /b 1
)

:find_adb
if not exist "%APK%" (
    echo [失败] 找不到 APK：%APK%
    echo 请先运行本脚本不带参数打包，或检查 dist 目录。
    pause
    exit /b 1
)

set "ADB="
where adb >nul 2>nul && set "ADB=adb"
if not defined ADB if defined ANDROID_HOME if exist "%ANDROID_HOME%\platform-tools\adb.exe" set "ADB=%ANDROID_HOME%\platform-tools\adb.exe"
if not defined ADB if defined ANDROID_SDK_ROOT if exist "%ANDROID_SDK_ROOT%\platform-tools\adb.exe" set "ADB=%ANDROID_SDK_ROOT%\platform-tools\adb.exe"
if not defined ADB if exist "D:\Android\SDK\platform-tools\adb.exe" set "ADB=D:\Android\SDK\platform-tools\adb.exe"
if not defined ADB if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if not defined ADB (
    echo [失败] 找不到 adb，请把 platform-tools 加入 PATH。
    pause
    exit /b 1
)

:wait_device
set "SERIAL="
set "COUNT=0"
for /f "skip=1 tokens=1,2" %%a in ('"%ADB%" devices') do (
    if "%%b"=="device" (
        set "SERIAL=%%a"
        set /a COUNT+=1
    )
)
if "!COUNT!"=="0" (
    echo 未检测到已连接并授权的手机。
    echo 请连接手机、开启 USB 调试并允许本机调试，然后按任意键重试（Ctrl+C 退出）...
    pause >nul
    goto :wait_device
)
if !COUNT! GTR 1 (
    echo 检测到多台设备：
    "%ADB%" devices
    set /p "SERIAL=请输入要安装的设备序列号: "
    if "!SERIAL!"=="" goto :wait_device
)

echo.
echo ============================================
echo   安装 APK 到 !SERIAL!
echo ============================================
"%ADB%" -s "!SERIAL!" install -r "%APK%"
if errorlevel 1 (
    echo.
    echo [失败] 安装失败。
    pause
    exit /b 1
)
echo.
echo [完成] 安装成功！
pause
exit /b 0
