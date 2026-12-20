@echo off
echo Rintawa + Minecraft    rtwKit e4912ac    http://127.0.0.1:44719/
echo Stop with Ctrl+C.
powershell.exe -NoProfile -File "%~dp0start-dev.ps1" -WindowsSetup
if errorlevel 1 pause
