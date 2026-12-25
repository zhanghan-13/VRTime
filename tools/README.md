# VRTime 历史数据导入

`vrtime_recover.py` 使用 Python 3 标准库，输出 VRTime v2 JSON。以下 PowerShell 命令在 `tools/` 目录执行。生成后可在头显点击「导入 JSON 备份」，或登录 Web 看板点击「导入 JSON」。

## 本机 SteamVR

推荐从游戏电脑直接扫描。可在 `--steam-vr-auto` 后指定 Steam 安装目录。

```powershell
python .\vrtime_recover.py --steam-vr-auto -o .\vrtime-pcvr.json
```

工具解析 Steam 游戏进程和待机日志，按自然日拆分会话，再用 VRChat 日志补充未覆盖的时段。单次连续待机不超过 15 分钟照常计入，超过时扣掉与游戏运行重合的整段。先判断整段时长，再按游戏和午夜切分。退出后重新启动的间隔不计时。

自动扫描导出的 Steam 快照用 `steamReportedMs` 保留 Steam 累计原值供对照。`cumulativeMs` 扣除已确认的长待机后用于对账，`durationMs` 只保留明细尚未覆盖的余额。单独读取 Steam 累计或 Web API 无法还原待机，请优先使用 `--steam-vr-auto`。旧待机日志已被覆盖的时段，只能按现有记录核对。

本地快照用 `localconfig.vdf` 的修改时间估算截止点。Steam 的累计时长可能包含同款游戏的非 VR 模式。共用电脑时请检查导出结果，避免把其他人的记录导入自己的账号。

**VRChat 只统计能确认使用了 VR 模式的记录。** Steam 启动参数或 VRChat 日志明确关闭 VR 时会跳过该次启动。历史扫描只用有头显连接或 VR 模式证据的客户端日志补缺。Steam 本地和 Web API 的累计时长混合了桌面和 VR 两种模式，Windows SRUM 也只能识别进程，因此这三种来源都不用于补算 VRChat。只有旧的累计数字、没有模式记录的时段可能无法恢复。

如只需导入 Steam 存量和 VRChat 日志，或想改用 Steam Web API，可分别运行以下命令。第二条命令需要预先设置 `STEAM_ID64` 和 `STEAM_API_KEY`。

```powershell
python .\vrtime_recover.py --steam-local --vrchat-logs -o .\vrtime-steam.json
python .\vrtime_recover.py --steam-id "$env:STEAM_ID64" --steam-api-key "$env:STEAM_API_KEY" -o .\vrtime-api.json
```

## Windows 登录后自动同步

使用远程服务时，在装有 SteamVR 和 Python 3 的 Windows 电脑上打开 PowerShell，进入 `tools` 目录，执行下面的命令。它会将采集器复制到当前用户的应用数据目录，避免移动仓库后自启失效。请在弹窗里输入 **VRTime 账号和密码**。默认登录 `https://vrtime.bugdesigner.cn`，自建服务可在最后一行末尾加 `-Server https://你的域名`。

```powershell
$bin = Join-Path $env:LOCALAPPDATA 'VRTime\SteamCloud\bin'
New-Item -ItemType Directory -Force -Path $bin | Out-Null
Copy-Item -LiteralPath .\windows_cloud_sync.ps1, .\RunPowerShell.cs, .\steam_cloud_sync.py, .\vrtime_recover.py -Destination $bin -Force
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File "$bin\windows_cloud_sync.ps1"
```

安装脚本用 Windows 自带的 .NET Framework 编译无窗口启动器。首次登录后立即启动，以后随当前 Windows 用户登录在后台运行。它每 30 秒检查一次 Steam 日志，只上传启用后启动、且 Steam 已记录退出的 VR 游戏。游戏退出时若头显还在待机，采集器会等到唤醒或待机超过 15 分钟再结算。跨午夜按北京时间分到两天。不会把旧的 Steam 累计时长重新传一遍。需要补以前的记录请用上面的历史导入工具。

密码仅用于登录。Windows 为当前用户加密保存登录令牌，令牌过期后重新运行上面的命令。同一服务和账号续期时保留原来的采集起点、私人游戏设置和待传记录。采集器使用本机 Steam 日志，多个 Steam 账号共用电脑时请留意上传范围。计划任务每 5 分钟尝试恢复已停止的进程，不会重复启动。要持续暂停，请在任务计划程序禁用当前用户的 `VRTimeSteamCloud-` 任务。

### 额外记录一款仅自己可见的独立游戏

已经安装上面的云同步后，可以指定一款没有 Steam 游戏编号、通过 SteamVR 运行的独立 OpenVR 游戏。把示例里的 `Example.exe` 换成实际程序文件名，不带目录。

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File "$env:LOCALAPPDATA\VRTime\SteamCloud\bin\windows_cloud_sync.ps1" -PrivateOpenVRExe Example.exe
```

默认不启用。只统计这款程序在 SteamVR 合成器日志中已连接并断开的时段，包含启用时正在运行的这一局。仅启动桌面程序不会计时。忽略不足 30 秒的探测连接，按上面的待机规则结算。日志轮转前若缺少连接或断开事件，该次可能漏记。

每次上传前都会重新确认隐藏状态。服务器在同一事务中隐藏对应游戏并写入明细。私密接口不可用时，记录留在本机单独重试。切换游戏或账号不会把原来的待传数据发给新账号。若要停止这项采集，把命令末尾的 `-PrivateOpenVRExe Example.exe` 换成 `-ClearPrivateOpenVR`。已同步的记录仍保持隐藏。手动取消隐藏会立即公开历史记录。

查看 `%LOCALAPPDATA%\VRTime\SteamCloud\status.json` 可了解上次检查结果。`watching` 表示正在监听，`steam-not-found` 表示未找到 Steam，`retrying` 表示将重试，`login-required` 表示需要重新登录。离线时明细暂存在同一目录，收到服务器完整回执后清除。游戏结束后可在看板刷新「全部设备」查看。

下列命令停止自动同步，移除当前电脑的登录凭据，保留游戏记录和待传队列。

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File "$env:LOCALAPPDATA\VRTime\SteamCloud\bin\windows_cloud_sync.ps1" -Uninstall
```

## 持续同步

- 服务端就运行在游戏电脑上时，登录 [本机看板](http://127.0.0.1:8787)，点击「绑定本机 SteamVR」。退出网页后绑定仍然生效，解绑需使用原账号。
- 服务端在其他机器上时，可从游戏电脑直接推送。先将服务端升级到支持 `syncVersion: 2` 的版本，设置个人账号的 `VRTIME_ACCOUNT` 和 `VRTIME_PASSWORD`，再将下面的域名替换为实际地址。省略 `--watch 30` 即为单次推送。

```powershell
python .\vrtime_recover.py --steam-vr-auto --watch 30 --push-url https://vr.example.com --account "$env:VRTIME_ACCOUNT" --password "$env:VRTIME_PASSWORD" -o .\vrtime-pcvr.json
```

`--watch 30` 每 30 秒检查本地数据，运行中的游戏会继续更新。按 Ctrl+C 停止。CLI 通过 `/api/v1/import` 推送 JSON，不会修改服务端的 SteamVR 绑定。如果不希望通过命令行传入密码，使用看板导入 JSON 即可。

使用账号或 `--sync-key` 持续推送时，工具把待传记录保留在 `-o` 指定的 JSON 中。旁边的 `.pending` 文件只保存校验摘要，不存账号明文、密码、令牌或第二份游玩记录。服务端确认整批数据后，工具会移除该标记。

如果断网或退出后日志已轮转，保留这两个文件，用原来的服务器地址、登录名（或同一个同步密钥）和输出路径重新启动，工具会补传缺失记录。同一会话有更新时以新扫描结果为准。若目标不匹配、文件被改动或丢失，工具会停止并保留现有文件。不同账号、服务器或同时运行的采集进程请分别指定输出路径。未指定登录身份的旧版推送仅在当前进程内重试。

## 其他来源

- **Windows SRUM** 先用 [SrumECmd](https://ericzimmerman.github.io/) 导出 `AppResourceUseInfo` CSV，再传入实际文件路径。时长为按小时估算的记录。可与 `--steam-vr-auto` 合并导入，同次扫描优先保留 SteamVR 游戏明细。
- **Apple 健康** 解压 iPhone「健康」导出的归档，选取 `export.xml`。工具读取来源匹配 PICO 或 Meta 等设备的运动记录。
- **Meta Quest** 支持官方 JSON 归档 ZIP 或解压目录。无法获取时长的活动按 15 分钟估算，导入前请核对。

```powershell
python .\vrtime_recover.py --steam-vr-auto --srum-csv .\srum_out\AppResourceUseInfo.csv -o .\vrtime-srum.json
python .\vrtime_recover.py --apple-health .\export.xml -o .\vrtime-health.json
python .\vrtime_recover.py --meta-archive .\meta-export.zip -o .\vrtime-quest.json
```
