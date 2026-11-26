@echo off
cd /d "%~dp0"
rem Folder of adb.exe when it is not on PATH (change to match your PC)
set "ADB_DIR=C:\UserPrograms\platform-tools-latest-windows\platform-tools"
if exist "%ADB_DIR%\adb.exe" set "PATH=%ADB_DIR%;%PATH%"
python server.py %*
pause
