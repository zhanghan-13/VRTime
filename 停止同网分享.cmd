@echo off
setlocal
cd /d "%~dp0"
python -B tools\share_lan.py --stop
if errorlevel 1 pause
