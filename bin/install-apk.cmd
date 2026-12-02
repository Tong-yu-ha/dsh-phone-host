@echo off
setlocal
where adb >nul 2>nul
if errorlevel 1 (
  echo adb not found in PATH. Install Android platform-tools first.
  pause
  exit /b 1
)
adb devices
echo.
echo Installing DSH-Phone.apk ...
adb install -r "%~dp0..\dist\DSH-Phone.apk"
echo.
pause
