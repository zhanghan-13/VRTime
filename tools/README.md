# VRTime 历史存量与逐天数据抢救工具

`vrtime_recover.py` 是零第三方依赖的 Python 3 命令行工具，用于尽最大努力从 PC / 第三方归档中抢救你安装 VRTime 之前的历史数据，生成标准 **VRTime v2 JSON** 文件（可直接导入 App / Web 看板，或一键推送到云端）。

## 支持的抢救渠道

### 1. SteamVR 终身历史总时长（几百上千小时完整导入）
直接扫描本机 Steam 缓存，无需申请 API Key：
```bash
python vrtime_recover.py --steam-local -o vrtime-steam.json
```
或使用 Steam Web API：
```bash
python vrtime_recover.py --steam-id <你的SteamID64> --steam-api-key <KEY> -o vrtime-steam.json
```

### 2. VRChat 本地日志（精确逐天会话，直接点亮历史热力图）
```bash
python vrtime_recover.py --vrchat-logs -o vrtime-vrc.json
```

### 3. Windows 底层 `SRUDB.dat`（抢救最近 60 天精确到小时的 PCVR 串流记录）
1. 用管理员权限通过开源工具 [SrumECmd](https://ericzimmerman.github.io/) 导出 `C:\Windows\System32\sru\SRUDB.dat`：
   ```powershell
   SrumECmd.exe -f C:\Windows\System32\sru\SRUDB.dat --csv .\srum_out
   ```
2. 用本脚本提取 `AppResourceUseInfo` CSV 中的 SteamVR / Virtual Desktop / PICO 互联 / PCVR 游戏记录：
   ```bash
   python vrtime_recover.py --srum-csv .\srum_out\*AppResourceUseInfo*.csv -o vrtime-srum-60d.json
   ```

### 4. PICO 运动中心（经由 iOS 苹果健康导出，精确逐天）
在 iPhone「健康」App → 点击右上角头像 →「导出所有健康数据」，解压出 `export.xml` 后运行：
```bash
python vrtime_recover.py --apple-health export.xml -o vrtime-pico-health.json
```

### 5. Meta Quest 官方「下载你的信息」JSON 归档
```bash
python vrtime_recover.py --meta-archive meta-export.zip -o vrtime-quest-archive.json
```

### 一键组合扫描并直接推送到 VRTime 云端
```bash
python vrtime_recover.py --steam-local --vrchat-logs --push-url http://127.0.0.1:8787 --account 你的用户名 --password 你的密码
```
