#requires -Version 5.1
<#
.SYNOPSIS
为当前 Windows 用户启用 SteamVR 云同步。重新运行可续期，-Uninstall 停止同步并注销。
#>
[CmdletBinding(DefaultParameterSetName = 'Install')]
param(
    [Parameter(ParameterSetName = 'Install')][string]$Server = 'https://vrtime.bugdesigner.cn',
    [Parameter(ParameterSetName = 'Run', Mandatory)][switch]$Run,
    [Parameter(ParameterSetName = 'Run')][string]$PythonExe = 'python.exe',
    [Parameter(ParameterSetName = 'Private', Mandatory)][string]$PrivateOpenVRExe,
    [Parameter(ParameterSetName = 'ClearPrivate', Mandatory)][switch]$ClearPrivateOpenVR,
    [Parameter(ParameterSetName = 'Uninstall', Mandatory)][switch]$Uninstall
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Security
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$taskName = "VRTimeSteamCloud-$($identity.User.Value)"
$configPath = Join-Path $env:LOCALAPPDATA 'VRTime\steam-cloud.dpapi'
$worker = Join-Path $PSScriptRoot 'steam_cloud_sync.py'
$utf8 = [Text.UTF8Encoding]::new($false)
$scope = [Security.Cryptography.DataProtectionScope]::CurrentUser

function Get-VRTimeOrigin([uri]$Url) {
    if (!$Url.IsAbsoluteUri -or $Url.Scheme -ne 'https' -or !$Url.Host -or
        $Url.UserInfo -or $Url.PathAndQuery -ne '/' -or $Url.Fragment) {
        throw '请使用 HTTPS 服务根地址。'
    }
    $Url.GetLeftPart([UriPartial]::Authority)
}

function Read-VRTimeConfig {
    if (!(Test-Path -LiteralPath $configPath)) { return }
    $bytes = [Security.Cryptography.ProtectedData]::Unprotect([IO.File]::ReadAllBytes($configPath), $null, $scope)
    $config = $utf8.GetString($bytes) | ConvertFrom-Json
    $config.server = Get-VRTimeOrigin $config.server
    $config
}

function Save-VRTimeConfig($config) {
    $bytes = $utf8.GetBytes(($config | ConvertTo-Json -Compress))
    $sealed = [Security.Cryptography.ProtectedData]::Protect($bytes, $null, $scope)
    [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($configPath)) | Out-Null
    $temp = "$configPath.$([guid]::NewGuid()).tmp"
    try {
        [IO.File]::WriteAllBytes($temp, $sealed)
        if ([IO.File]::Exists($configPath)) {
            [IO.File]::Replace($temp, $configPath, [NullString]::Value)
        } else { [IO.File]::Move($temp, $configPath) }
    } finally {
        if ([IO.File]::Exists($temp)) { Remove-Item -LiteralPath $temp }
    }
}

function New-VRTimeAction([string]$Python) {
    # A console app can open Windows Terminal before -WindowStyle Hidden takes effect.
    # Version the GUI launcher by source so renewal never overwrites a running binary.
    $source = Join-Path $PSScriptRoot 'RunPowerShell.cs'
    if (!(Test-Path -LiteralPath $source)) { throw '缺少 RunPowerShell.cs。' }
    $version = (Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash.Substring(0, 12)
    $bin = Join-Path $env:LOCALAPPDATA 'VRTime\SteamCloud\bin'
    $launcher = Join-Path $bin "VRTimeBackground-$version.exe"
    if (!(Test-Path -LiteralPath $launcher -PathType Leaf)) {
        [IO.Directory]::CreateDirectory($bin) | Out-Null
        $compiler = Join-Path $env:SystemRoot 'Microsoft.NET\Framework\v4.0.30319\csc.exe'
        $output = & $compiler /nologo /target:winexe /optimize+ "/out:$launcher" $source
        if ($LASTEXITCODE -ne 0) { throw "无法生成 VRTime 后台启动器。$output" }
    }
    $arguments = "-NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -WindowStyle Hidden -File `"$PSCommandPath`" -Run -PythonExe `"$Python`""
    New-ScheduledTaskAction -Execute $launcher -Argument $arguments
}

function Get-VRTimeTriggers {
    New-ScheduledTaskTrigger -AtLogOn -User $identity.Name
    # A console interruption can stop the worker without triggering RestartOnFailure.
    New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(5) -RepetitionInterval (New-TimeSpan -Minutes 5)
}

function Invoke-VRTimeAuth($origin, $credential, $token) {
    Add-Type -AssemblyName System.Net.Http
    $handler = [Net.Http.HttpClientHandler]::new()
    $handler.AllowAutoRedirect = $false
    $client = [Net.Http.HttpClient]::new($handler)
    try {
        $client.Timeout = [TimeSpan]::FromSeconds(15)
        if ($credential) {
            $action = 'login'
            $body = @{ account = $credential.UserName; password = $credential.GetNetworkCredential().Password
                       clientType = 'cli' } | ConvertTo-Json -Compress
        } else {
            $action = 'logout'
            $body = '{}'
            $client.DefaultRequestHeaders.Authorization = [Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $token)
        }
        $content = [Net.Http.StringContent]::new($body, $utf8, 'application/json')
        $response = $client.PostAsync("$origin/api/v1/auth/$action", $content).GetAwaiter().GetResult()
        $response.EnsureSuccessStatusCode() | Out-Null
        $response.Content.ReadAsStringAsync().GetAwaiter().GetResult() | ConvertFrom-Json
    } finally {
        $client.Dispose()
    }
}

if ($Run) {
    $created = $false
    $lock = [Threading.Mutex]::new($true, "Global\$taskName", [ref]$created)
    if (!$created) { $lock.Dispose(); return }
    try {
        $config = Read-VRTimeConfig
        if (!$config) { throw '未配置 VRTime 云同步。' }
        $OutputEncoding = $utf8
        ($config | ConvertTo-Json -Compress) | & $PythonExe -X utf8 -B -u $worker
        exit $LASTEXITCODE
    } finally {
        $lock.Dispose()
    }
}

$old = Read-VRTimeConfig
$task = Get-ScheduledTask -TaskPath '\' -TaskName $taskName -ErrorAction SilentlyContinue
if ($PrivateOpenVRExe -or $ClearPrivateOpenVR) {
    if (!$old -or !$task) { throw '请先安装并登录 SteamVR 云同步。' }
    if ($ClearPrivateOpenVR) {
        $old.PSObject.Properties.Remove('privateOpenVR')
    } else {
        $exe = $PrivateOpenVRExe.Trim()
        if ($exe -notmatch '^[^\\/:*?"<>|\p{C}]+\.exe$' -or $exe.Length -gt 124) {
            throw '请提供独立游戏的 .exe 文件名，不含路径。'
        }
        $name = [IO.Path]::GetFileNameWithoutExtension($exe)
        if ($old.privateOpenVR.executable -ne $exe) {
            # Include a game already running when enabled, but never import past launches.
            $start = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
            $active = Get-Process -Name ([WildcardPattern]::Escape($name)) -ErrorAction SilentlyContinue |
                Where-Object { $_.ProcessName -eq $name -and $_.StartTime } |
                Sort-Object StartTime -Descending | Select-Object -First 1
            if ($active) { $start = ([DateTimeOffset]$active.StartTime).ToUnixTimeMilliseconds() }
            $entry = @{ executable = $exe; appName = $name; sinceMs = $start }
            $old | Add-Member -NotePropertyName privateOpenVR -NotePropertyValue $entry -Force
        }
    }
    Save-VRTimeConfig $old
    if ($task.State -eq 'Running') { $task | Stop-ScheduledTask }
    Set-ScheduledTask -TaskName $taskName -Trigger @(Get-VRTimeTriggers) | Out-Null
    Start-ScheduledTask -TaskName $taskName
    Write-Host '已更新本机的私人游戏采集设置。'
    return
}
if ($Uninstall) {
    if ($task) {
        $task | Stop-ScheduledTask
        $task | Unregister-ScheduledTask -Confirm:$false
    }
    if ($old) { Remove-Item -LiteralPath $configPath }
    Write-Host '已停止 SteamVR 云同步并移除本机登录凭据，游戏记录和待同步队列已保留。'
} else {
    $origin = Get-VRTimeOrigin $Server
    if (!(Test-Path -LiteralPath $worker)) { throw '缺少 steam_cloud_sync.py。' }
    $python = (Get-Command python.exe -CommandType Application | Select-Object -First 1).Source
    $action = New-VRTimeAction $python
    $credential = Get-Credential -Message "请登录 VRTime（$origin），输入用户名或邮箱及密码。"
    if (!$credential) { return }
    try { $auth = Invoke-VRTimeAuth $origin $credential }
    catch { throw 'VRTime 登录失败，请检查服务地址、网络和账号密码。' }
    if (!$auth.token -or !$auth.user.userId) { throw 'VRTime 登录响应不完整。' }
    $new = @{ server = $origin; userId = $auth.user.userId; token = $auth.token
              sinceMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() }
    if ($old.server -eq $origin -and $old.userId -ceq $auth.user.userId) {
        $new.sinceMs = $old.sinceMs
        if ($old.privateOpenVR) { $new.privateOpenVR = $old.privateOpenVR }
    }
    Save-VRTimeConfig $new
    $trigger = @(Get-VRTimeTriggers)
    $principal = New-ScheduledTaskPrincipal -UserId $identity.Name -LogonType Interactive -RunLevel Limited
    $settings = New-ScheduledTaskSettingsSet -MultipleInstances IgnoreNew -ExecutionTimeLimit ([TimeSpan]::Zero) `
        -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1)
    if ($task) { $task | Stop-ScheduledTask }
    Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger -Settings $settings -Principal $principal -Force | Out-Null
    Start-ScheduledTask -TaskName $taskName
    Write-Host '已启用 SteamVR 云同步。查看运行状态请打开 %LOCALAPPDATA%\VRTime\SteamCloud\status.json。'
}

if ($old) {
    try { Invoke-VRTimeAuth $old.server $null $old.token | Out-Null }
    catch { Write-Warning '旧登录令牌未能在服务端撤销，可能已过期或网络不可用。' }
}
