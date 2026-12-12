@echo off
setlocal
for %%P in (pwsh.exe) do set "ps=%%~$PATH:P"
if not defined ps set "ps=%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe"
"%ps%" -NoLogo -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0verify_headset.ps1" %*
set "rc=%errorlevel%"
echo.
pause
exit /b %rc%
