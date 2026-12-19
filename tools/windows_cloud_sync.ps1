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
    [IO.File]::WriteAllBytes($configPath, $sealed)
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
    $credential = Get-Credential -Message "请登录 VRTime（$origin），输入用户名或邮箱及密码。"
    if (!$credential) { return }
    try { $auth = Invoke-VRTimeAuth $origin $credential }
    catch { throw 'VRTime 登录失败，请检查服务地址、网络和账号密码。' }
    if (!$auth.token -or !$auth.user.userId) { throw 'VRTime 登录响应不完整。' }
    $since = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    if ($old.server -eq $origin -and $old.userId -ceq $auth.user.userId) { $since = $old.sinceMs }

    Save-VRTimeConfig @{ server = $origin; userId = $auth.user.userId; sinceMs = $since; token = $auth.token }
    $arguments = "-NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -WindowStyle Hidden -File `"$PSCommandPath`" -Run -PythonExe `"$python`""
    $action = New-ScheduledTaskAction -Execute "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" -Argument $arguments
    $trigger = New-ScheduledTaskTrigger -AtLogOn -User $identity.Name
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
