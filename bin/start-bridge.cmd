@echo off
setlocal
title DSH Phone Bridge
where node >nul 2>nul
if errorlevel 1 (
  echo Node.js not found in PATH. Install Node.js 22+ first.
  pause
  exit /b 1
)
node "%~dp0..\lib\dsh-phone-bridge.mjs" %*
echo.
echo Bridge stopped.
pause
