@echo off
setlocal
cd /d "%~dp0"
python -B tools\share_lan.py
if errorlevel 1 pause
