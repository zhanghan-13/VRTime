<#
.SYNOPSIS
通过 USB 验证 VRTime 独立测试包，仅读取正式版安装状态、版本和授权状态。
.EXAMPLE
.\verify_headset.ps1
.EXAMPLE
.\verify_headset.ps1 -Serial 'DEVICE_SERIAL'
#>
[CmdletBinding()]
param([string]$Serial)

$ErrorActionPreference = 'Stop'
$official = 'com.vrtime.app'
$verify = 'com.vrtime.app.verify'
$outputDir = Join-Path $PSScriptRoot '..\android\app\build\outputs'
$apk = Join-Path $outputDir 'apk\debug\vrtime-verify.apk'
$resultPath = Join-Path $outputDir 'vrtime-verify-result.txt'
New-Item -ItemType Directory -Path $outputDir -Force | Out-Null
$report = [ordered]@{ time = Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz'; result = 'FAIL' }
$removeAfter = $false
$restoreMode = $null
$stage = '寻找 Android SDK'
$exitCode = 1

function Get-AndroidSdkTool([string]$Name, [string]$RelativePath) {
    $roots = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, "$env:LOCALAPPDATA\Android\Sdk", "$env:USERPROFILE\AppData\Local\Android\Sdk")
    foreach ($root in $roots) {
        if (-not $root) { continue }
        $item = Get-Item -Path (Join-Path $root $RelativePath) -ErrorAction SilentlyContinue |
            Sort-Object FullName -Descending | Select-Object -First 1
        if ($item) { return $item.FullName }
    }
    $cmd = Get-Command $Name -CommandType Application -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    throw "未找到 $Name，请确认已安装 Android SDK 的 platform-tools 和 build-tools。"
}

# adb 的原始输出可能包含序列号、日志或使用记录，不直接写入报告或终端。
function Connect-Headset([string]$RequestedSerial) {
    # PowerShell 5.1 treats adb's cold-start messages on stderr as errors with Stop.
    # Check the native exit code instead. Never write raw device identifiers to the report.
    $ErrorActionPreference = 'Continue'
    $null = & $adb start-server 2>$null
    if ($LASTEXITCODE -ne 0) {
        $report.adb = 'server_failed'
        throw '电脑上的 ADB 服务启动失败。请检查本机 ADB 服务和 5037 端口的访问权限。'
    }

    $deadline = [DateTime]::UtcNow.AddSeconds(60)
    $candidate = $RequestedSerial
    $lastStatus = ''
    do {
        if (-not $candidate) {
            # -d selects exactly one USB device, ignoring emulators and Wi-Fi.
            $value = & $adb -d get-serialno 2>$null
            if ($LASTEXITCODE -eq 0 -and $value -and $value -ne 'unknown') {
                $candidate = ([string]$value).Trim()
            }
        }
        if ($candidate) {
            if ($candidate -match '[\s"]' -or $candidate.StartsWith('-')) {
                $report.adb = 'invalid_serial'
                throw '无效的设备序列号。'
            }
            $state = & $adb -s $candidate get-state 2>$null
            if ($LASTEXITCODE -eq 0 -and $state -eq 'device') {
                $report.adb = 'device'
                return $candidate
            }
        }
        $devices = & $adb devices 2>$null
        if ($LASTEXITCODE -ne 0) {
            $report.adb = 'server_unreachable'
            throw '无法连接本机 ADB 服务，请检查 5037 端口的访问权限。'
        }
        $rows = @($devices | Where-Object {
            $_ -match '^\S+\s+(device|offline|unauthorized)\s*$' -and
            (-not $candidate -or ($_ -split '\s+')[0] -ceq $candidate)
        })
        if ($rows -match '\sunauthorized\s*$') {
            $report.adb = 'unauthorized'
            $notice = '请戴上头显，确认是否出现允许此电脑进行 USB 调试的提示。'
        } elseif ($rows -match '\soffline\s*$') {
            $report.adb = 'offline'
            $notice = 'ADB 显示设备离线。请唤醒头显并检查 USB 连接。'
        } elseif (-not $candidate -and $rows.Count -gt 1) {
            $report.adb = 'ambiguous'
            throw '无法确定唯一的 USB 设备，请仅连接一台头显。'
        } else {
            $report.adb = 'not_ready'
            $notice = '正在等待 USB 头显，请保持头显唤醒并连接数据线。'
        }
        if ($report.adb -ne $lastStatus) {
            Write-Host $notice
            $lastStatus = $report.adb
        }
        Start-Sleep -Seconds 1
    } while ([DateTime]::UtcNow -lt $deadline)
    throw '等待头显连接超时。'
}

function Invoke-HeadsetAdb([string[]]$Arguments) {
    $ErrorActionPreference = 'Continue'
    $output = & $adb -s $Serial @Arguments 2>$null
    if ($LASTEXITCODE -ne 0) { throw "ADB 执行失败，请检查 USB 连接及头显上的调试授权。" }
    return ($output -join [Environment]::NewLine).Trim()
}

function Get-UsageMode([string]$Package) {
    $state = Invoke-HeadsetAdb @('shell', 'cmd', 'appops', 'get', '--user', $userId, $Package, 'GET_USAGE_STATS')
    if ($state -match 'GET_USAGE_STATS:\s*(allow|deny|ignore|default|foreground|errored)\b') {
        return $Matches[1].ToLowerInvariant()
    }
    if ($state -match 'No operations') { return 'default' }
    return 'unknown'
}

function Set-VerifyMode([string]$Mode) {
    $null = Invoke-HeadsetAdb @('shell', 'cmd', 'appops', 'set', '--user', $userId, $verify, 'GET_USAGE_STATS', $Mode)
    if ((Get-UsageMode $verify) -ne $Mode) { throw '未能确认验证版的使用情况授权状态。' }
}

try {
    if (-not (Test-Path -LiteralPath $apk -PathType Leaf)) {
        throw '未找到 vrtime-verify.apk。请先用 -PvrtimeVerify=true 构建独立验证版。'
    }
    $adb = Get-AndroidSdkTool 'adb.exe' 'platform-tools\adb.exe'
    $aapt = Get-AndroidSdkTool 'aapt2.exe' 'build-tools\*\aapt2.exe'
    $stage = '校验验证包'
    $info = & $aapt dump badging $apk 2>$null
    if ($LASTEXITCODE -ne 0 -or -not ($info -clike "package: name='$verify' *")) {
        throw '验证版包名不符，已停止，未安装任何应用。'
    }
    if ($info -like "*permission*: name='android.permission.INTERNET'*") {
        throw '此验证包具有联网权限，请重新构建离线验证包。'
    }
    $manifest = & $aapt dump xmltree $apk --file AndroidManifest.xml 2>$null
    $targets = @($manifest -match 'android:targetPackage\b')
    if ($LASTEXITCODE -ne 0 -or $targets.Count -ne 1 -or
        $targets[0] -cnotmatch '="com\.vrtime\.app\.verify"' -or
        -not ($manifest -cmatch '="com\.vrtime\.app\.VerifyInstrumentation"')) {
        throw '验证入口或目标包不匹配，已停止。'
    }

    $stage = '连接本机 ADB 和头显'
    $automatic = -not $Serial
    $Serial = Connect-Headset $Serial
    $model = Invoke-HeadsetAdb @('shell', 'getprop', 'ro.product.model')
    $device = Invoke-HeadsetAdb @('shell', 'getprop', 'ro.product.device')
    $qemu = Invoke-HeadsetAdb @('shell', 'getprop', 'ro.kernel.qemu')
    if ($qemu -eq '1' -or $Serial -like 'emulator-*') { throw '请选择真实头显。' }
    if ($automatic -and $model -notmatch '^(?:PICO[ _-]*)?(?:4[ _-]*Ultra|A921H|A9210|sparrow)$' -and
        $device -notmatch '^(?:A921H|A9210|sparrow)$') {
        throw 'USB 设备不是已识别的 PICO 4 Ultra，请检查设备或显式指定 -Serial。'
    }
    $os = Invoke-HeadsetAdb @('shell', 'getprop', 'ro.build.version.release')
    if ($model -match '^[\w .()+-]{1,64}$') { $report.model = $model }
    if ($os -match '^[\w .-]{1,24}$') { $report.android = $os }
    $userId = Invoke-HeadsetAdb @('shell', 'am', 'get-current-user')
    if ($userId -notmatch '^\d+$') { throw '无法确认当前 Android 用户。' }
    Write-Host ("已连接 {0}，Android {1}" -f $report.model, $report.android)

    $stage = '检查应用状态'
    $installed = Invoke-HeadsetAdb @('shell', 'pm', 'list', 'packages', '--user', $userId, $official)
    $known = Invoke-HeadsetAdb @('shell', 'pm', 'list', 'packages', '-u', $official)
    if (($installed + [Environment]::NewLine + $known) -match '(?m)^(?!package:|\s*$).+') {
        throw '无法确认已安装的应用，已停止。'
    }
    $report.officialInstalled = ($installed -split '\r?\n') -ccontains "package:$official"
    if ($report.officialInstalled) {
        $state = Invoke-HeadsetAdb @('shell', 'dumpsys', 'package', $official)
        if ($state -match '(?m)^\s*versionName=([\w.+-]{1,48})\s*$') { $report.officialVersion = $Matches[1] }
        if ($state -match '(?m)^\s*versionCode=(\d+)') { $report.officialVersionCode = $Matches[1] }
        $report.officialUsageMode = Get-UsageMode $official
        Write-Host ("正式版 {0}，使用情况授权 {1}" -f $report.officialVersion, $report.officialUsageMode)
    }
    $existing = ($installed -split '\r?\n') -ccontains "package:$verify"
    if (-not $existing -and ($known -split '\r?\n') -ccontains "package:$verify") {
        throw '检测到其他用户或保留数据的验证包，为保护已有数据，本次已停止。'
    }
    $stage = '安装独立验证版'
    $installArgs = @('install', '--user', $userId)
    if ($existing) {
        $mode = Get-UsageMode $verify
        if ($mode -notin @('allow','ignore','deny','default','foreground')) {
            throw '无法确定已有验证版授权状态，本次已停止。'
        }
        $installArgs += '-r'
    }
    Write-Host '正在安装独立验证版，正式版和它的数据将保持不变。'
    $installResult = Invoke-HeadsetAdb ($installArgs + @($apk))
    if ($installResult -notmatch '(?m)^Success\s*$') { throw '安装失败，未尝试卸载已有应用。' }
    $removeAfter = -not $existing
    $stage = '授予验证版使用情况权限'
    if ($existing -and $mode -ne 'allow') { $restoreMode = $mode }
    Set-VerifyMode 'allow'
    $report.verifyUsageMode = 'allow'

    $stage = '运行头显验证'
    Write-Host '正在验证数据库、迁移、账号隔离和历史扫描，请保持连接。'
    $instrumentation = "$verify/com.vrtime.app.VerifyInstrumentation"
    $output = Invoke-HeadsetAdb @('shell','am','instrument','--user',$userId,'-w',$instrumentation)
    $checks = @('vrtimeVerify','room','migration','profiles','history')
    $metrics = @('stableDays','duplicateCount','changedDays','stableDeltaMs',
        'replayMixedAppDays','replaySkippedDailyMs','replaySamples','replayMismatches',
        'replayOldExcessMs','replayNewExcessMs')
    foreach ($line in ($output -split '\r?\n')) {
        if ($line -cmatch '^INSTRUMENTATION_RESULT: error=((?:(?:room|migration|profiles|history)/)?[A-Za-z_]{1,48}(?:,(?:room|migration|profiles|history)/[A-Za-z_]{1,48}){0,3})\s*$') {
            $report.error = $Matches[1]
        }
        if ($line -cmatch '^INSTRUMENTATION_RESULT: (\w+)=(PASS|FAIL|-?\d{1,19})\s*$') {
            $key = $Matches[1]
            $value = $Matches[2]
            if (($key -cin $checks -and $value -cin @('PASS','FAIL')) -or
                ($key -cin $metrics -and $value -match '^-?\d+$')) {
                $report[$key] = $value
            }
        }
    }
    if ($report.error -eq 'history/NO_REPLAY_SAMPLES') { throw '没有足够长的会话可用于时长回放。' }
    foreach ($key in $checks) {
        if ($report[$key] -cne 'PASS') { throw "验证未通过或缺少结果项 $key。" }
    }
    if ([long]$report.replaySamples -le 0 -or $report.replayMismatches -cne '0') {
        throw '缺少逐条回放结果或存在时长偏差。请检查验证包和回放结果。'
    }
    if ($output -notmatch '(?m)^INSTRUMENTATION_CODE: -1\s*$') { throw '未收到成功的验证结束码。' }
    $report.result = 'PASS'
    $exitCode = 0
} catch {
    $report.failedStage = $stage
    Write-Host ("{0}失败。{1}" -f $stage, $_.Exception.Message) -ForegroundColor Red
} finally {
    try {
        if ($removeAfter) {
            $removed = Invoke-HeadsetAdb @('shell','pm','uninstall','--user',$userId,$verify)
            if ($removed -notmatch '(?m)^Success\s*$') { throw '清理未完成' }
            $report.cleanup = 'removed'
        } elseif ($restoreMode) {
            Set-VerifyMode $restoreMode
            $report.cleanup = 'restored'
        }
    } catch {
        $report.cleanup = 'failed'
        $report.result = 'FAIL'
        $exitCode = 1
        Write-Host '清理独立验证包或恢复原授权未完成，请检查头显连接。' -ForegroundColor Yellow
    }
    $lines = $report.GetEnumerator() | ForEach-Object { '{0}={1}' -f $_.Key, $_.Value }
    $lines | Set-Content -LiteralPath $resultPath -Encoding UTF8
    $lines | ForEach-Object { Write-Host $_ }
    Write-Host '验证结果位于 android\app\build\outputs\vrtime-verify-result.txt'
}
exit $exitCode
