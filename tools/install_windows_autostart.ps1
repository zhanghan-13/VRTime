<#
.SYNOPSIS
Registers VRTime Server + SteamVR Live Auto-Sync Watcher to start silently on Windows login
(zero console window) so PCVR streaming sessions sync automatically to Meta Quest & PICO over Wi-Fi.
#>
param(
    [switch]$Uninstall
)

$TaskName = "VRTimeAutoSyncServer"
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$ServerScript = Join-Path $RepoRoot "server\vrtime_server.py"

if ($Uninstall) {
    Unregister-ScheduledTask -TaskName $TaskName -Confirm:$false -ErrorAction SilentlyContinue
    Write-Host "[VRTime] 已取消 Windows 开机静默自启任务 ($TaskName)。"
    exit 0
}

$pythonw = (Get-Command pythonw.exe -ErrorAction SilentlyContinue).Source
if (-not $pythonw) {
    $python = (Get-Command python.exe -ErrorAction Stop).Source
    $candidate = Join-Path (Split-Path $python) "pythonw.exe"
    $pythonw = if (Test-Path $candidate) { $candidate } else { $python }
}

$action = New-ScheduledTaskAction -Execute $pythonw -Argument "`"$ServerScript`"" -WorkingDirectory $RepoRoot
$trigger = New-ScheduledTaskTrigger -AtLogOn
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit (New-TimeSpan -Days 365) -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1)

Register-ScheduledTask -TaskName $TaskName -Action $action -Trigger $trigger -Settings $settings -Description "VRTime 后台服务：自动监听 SteamVR 串流游戏并通过 Wi-Fi 同步到头显" -Force | Out-Null

Write-Host "[VRTime] 已注册 Windows 登录静默自启任务：$TaskName"
Write-Host "  可执行程序：$pythonw"
Write-Host "  服务脚本：  $ServerScript"
Write-Host "  后续每次开机自动后台运行，串流时头显通过 Wi-Fi 自动发现并无感同步，无需手动操作！"
