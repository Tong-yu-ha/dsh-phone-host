@echo off
setlocal
title Allow DSH Phone Bridge through Windows Firewall

net session >nul 2>&1
if errorlevel 1 (
  echo Requesting administrator rights...
  powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
  exit /b
)

netsh advfirewall firewall delete rule name="DSH Phone Bridge TCP 8788" >nul 2>&1
netsh advfirewall firewall delete rule name="DSH Phone Bridge UDP 8788" >nul 2>&1
netsh advfirewall firewall delete rule name="DSH Phone Bridge TCP 8790" >nul 2>&1
netsh advfirewall firewall delete rule name="DSH Phone Bridge UDP 8790" >nul 2>&1
netsh advfirewall firewall add rule name="DSH Phone Bridge TCP 8788" dir=in action=allow protocol=TCP localport=8788
netsh advfirewall firewall add rule name="DSH Phone Bridge UDP 8788" dir=in action=allow protocol=UDP localport=8788
netsh advfirewall firewall add rule name="DSH Phone Bridge TCP 8790" dir=in action=allow protocol=TCP localport=8790
netsh advfirewall firewall add rule name="DSH Phone Bridge UDP 8790" dir=in action=allow protocol=UDP localport=8790
echo.
echo Firewall rules added for TCP/UDP 8788 (Tailscale) and 8790 (LAN mode).
pause
