# VRTime 历史数据导入

`vrtime_recover.py` 使用 Python 3 标准库，输出 VRTime v2 JSON。以下 PowerShell 命令在 `tools/` 目录执行。生成后可在头显点击「导入 JSON 备份」，或登录 Web 看板点击「导入 JSON」。

## 本机 SteamVR

推荐从游戏电脑直接扫描。可在 `--steam-vr-auto` 后指定 Steam 安装目录。

```powershell
python .\vrtime_recover.py --steam-vr-auto -o .\vrtime-pcvr.json
```

工具解析 Steam 游戏进程和待机日志，按自然日拆分会话，再用 VRChat 日志补充未覆盖的时段。Steam 累计快照会保留原始时长、覆盖区间和扣除明细后的剩余时长，即使剩余为零也会输出。新版服务端会结合已入库明细重新计算，避免日志轮转后重复累计。

本地快照用 `localconfig.vdf` 的修改时间估算截止点。Steam 的累计时长可能包含同款游戏的非 VR 模式。共用电脑时请检查导出结果，避免把其他人的记录导入自己的账号。

如只需导入 Steam 存量和 VRChat 日志，或想改用 Steam Web API，可分别运行以下命令。第二条命令需要预先设置 `STEAM_ID64` 和 `STEAM_API_KEY`。

```powershell
python .\vrtime_recover.py --steam-local --vrchat-logs -o .\vrtime-steam.json
python .\vrtime_recover.py --steam-id "$env:STEAM_ID64" --steam-api-key "$env:STEAM_API_KEY" -o .\vrtime-api.json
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
