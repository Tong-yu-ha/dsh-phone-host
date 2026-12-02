@echo off
setlocal
title DSH Phone Bridge - LAN Mode (port 8790)
where node >nul 2>nul
if errorlevel 1 (
  echo Node.js not found in PATH. Install Node.js 22+ first.
  pause
  exit /b 1
)
echo LAN mode: binds 0.0.0.0:8790, PIN required. Tailscale bridge (8788) can keep running.
node "%~dp0..\lib\dsh-phone-bridge.mjs" --lan --port 8790 %*
echo.
echo LAN bridge stopped.
pause
