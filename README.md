# VRTime

VRTime 记录 Meta Quest、PICO 和 PCVR 的游玩时长。头显端使用 Kotlin、Jetpack Compose 和 Room，服务端使用 Python 与 SQLite，内置 Web 看板。支持按天查看热力图、按游戏汇总跨平台时长，以及导入和导出 JSON。

[GitHub 仓库](https://github.com/zhanghan-13/VRTime) · [MIT 许可证](LICENSE)

## 从旧版本升级到 1.4.0

**先备份，再升级服务端，最后更新头显应用和 PC 工具。**

1. 暂停客户端写入，分别导出头显和 Web 端 JSON。停止旧服务，复制整个数据库目录，包括存在的 `vrtime.db-wal` 和 `vrtime.db-shm`。默认目录为 `server/data/`，自定义部署以 `VRTIME_DB_PATH` 为准。JSON 只用于恢复游玩数据，保留数据库备份才能恢复账号和同步状态。
2. 保持原数据库路径启动新服务，首次启动会迁移 SQLite 表。访问 `GET /api/v1/health`，确认返回 `"syncVersion": 2`。新版头显在同步前检查协议版本，连接旧服务端时会暂停同步。
3. 用原签名覆盖安装头显应用，保留本地数据。Room 升到 v4，支持从 v1、v2、v3 迁移。首次同步会先拉取服务端数据，后续按 `revision` 增量同步会话、存量、游戏别名及删除记录。上传前会在当前账号的数据库中保存待传内容的摘要。连接中断后，即使重启应用，也会先核对服务端已写入的记录，再上传离线期间的修改。备份 JSON 仍为 `schemaVersion: 2`。
4. 如需继续采集本机 SteamVR，在本机看板重新确认绑定。旧版登录时的自动绑定不再生效。

## 本地运行

以下 PowerShell 命令均从仓库根目录执行。准备 Python 3、JDK 17、Android SDK Platform 37 和 ADB。

### 启动服务端

```powershell
$env:VRTIME_HOST = "127.0.0.1"
python .\server\vrtime_server.py
```

打开 [本机看板](http://127.0.0.1:8787) 注册或登录账号。服务端地址在构建 Android 应用时指定，头显和 Web 使用同一服务端、同一账号。

### 编译并安装头显调试版

在另一个终端连接已开启开发者模式和 USB 调试的头显。以下命令将头显的本地端口转发到电脑。

```powershell
.\android\gradlew.bat -p .\android testDebugUnitTest assembleDebug "-PvrtimeCloudUrl=http://127.0.0.1:8787"
adb install -r .\android\app\build\outputs\apk\debug\app-debug.apk
adb reverse tcp:8787 tcp:8787
adb shell cmd appops set com.vrtime.app GET_USAGE_STATS allow
```

- Debug 默认访问 `http://10.0.2.2:8787`，适用于 Android 模拟器。USB 真机调试要使用上面的地址和端口转发，断开后可能需要重新执行 `adb reverse`。
- Debug 和 Release 都可使用 `-PvrtimeCloudUrl` 覆盖服务地址。填写服务根地址，省略 `/api/v1`。Release 只接受 HTTPS。
- 也可在头显的系统设置中授予使用情况访问权限。进入「账号与同步」直接注册或登录，无需配对码。登录后会自动同步，也可点击「立即云端同步」。如果旧版曾自动发现其他局域网地址，升级后需重新登录。
- 重装后若提示选择设备，原头显请选择原设备，另一台头显请选择「作为新设备同步」。切换账号后本机只采集切换以后的记录，退出账号后暂停采集。

### 独立验证包

以下构建仅用于验证，不覆盖已安装的 VRTime，不包含联网权限。脚本只选择唯一的 USB PICO 4 Ultra，检查签名包的包名、目标和权限，读取系统用量并做重复扫描与离线回放。新装的验证包在结束后自动移除。结果保存到 `android/app/build/outputs/vrtime-verify-result.txt`，只包含状态与汇总数值。回放中模拟的时长差不能直接用于修正账号总时长。

```powershell
.\android\gradlew.bat -p .\android assembleDebug "-PvrtimeVerify=true"
Copy-Item .\android\app\build\outputs\apk\debug\app-debug.apk .\android\app\build\outputs\apk\debug\vrtime-verify.apk
.\tools\验证头显.cmd
```

### 真机端到端联调

只连接一台已授权 USB 调试的头显。设置 `ANDROID_HOME` 指向 Android SDK，保留头显的 TCP 18965 端口供测试使用。以下命令构建带独立包名的联调版，不能与离线验证参数同时使用。

```powershell
.\android\gradlew.bat -p .\android assembleDebug "-PvrtimeSyncTest=true"
python -B .\tools\verify_sync.py
```

脚本在电脑的回环地址启动临时服务器，通过 ADB 转发连接 `com.vrtime.app.synctest`。联调包不申请读取系统使用记录的权限。测试使用临时账号、合成记录和临时 SQLite 数据库，覆盖 PCVR 存量抵扣、301 条会话分批上传、丢失回执后重启重试、并发同步、跨设备删除、账号切换、看板统计和 JSON 导出。结束时移除临时包和端口转发。如果头显已有同名测试包，脚本会停止。

在仓库根目录运行其余自动化测试，Web 测试需要 Node.js 18 或更高版本。

```powershell
.\android\gradlew.bat -p .\android testDebugUnitTest
python -B -m unittest discover -s server
python -B -m unittest discover -s tools
node --test server/test_web.cjs
```

### PCVR 采集

在运行 SteamVR 的电脑上保留 `server/` 与 `tools/` 的相对目录。通过 [本机看板](http://127.0.0.1:8787) 登录个人账号，点击「绑定本机 SteamVR」，确认同步本机历史和后续记录。需要立即刷新时点击「扫描本机 SteamVR 游戏」。

- 绑定只允许从本机直连看板操作。退出网页后仍会采集。要停止采集或更换账号，请用原账号点击「解除 SteamVR 绑定」，已同步的记录会保留。
- 若服务端在另一台机器上，在游戏电脑上运行 [PC 历史导入工具](tools/README.md)，可生成 JSON 或推送到远程服务端。

## 数据口径与备份

- 头显优先读取近 10 天的系统事件，历史扫描尝试用近 100 天的日汇总补齐缺失明细。实际可恢复范围取决于系统保留的数据。
- 「一键扫描头显历史存量（近 2 年）」会读取月度、年度汇总并扣除覆盖期内已有明细。剩余存量和手动补录计入累计时长及应用排行，不计入每日热力图。
- App 和 Web 都可以导入 VRTime JSON，导出 JSON 或 CSV。头显默认保存到 `Download/VRTime/`。需要恢复时使用 JSON，CSV 用于表格分析。

## 部署到远程主机

**systemd** 方式先把 `server/` 放在 `/opt/vrtime/server/`，再安装并启动[服务模板](server/deploy/vrtime.service)。

```bash
sudo mkdir -p /opt/vrtime/data
sudo cp /opt/vrtime/server/deploy/vrtime.service /etc/systemd/system/vrtime.service
sudo systemctl daemon-reload
sudo systemctl enable --now vrtime
```

**Docker Compose** 方式可在仓库根目录执行以下命令。已有 `.env` 时保留原配置，跳过复制步骤。

```bash
cd server
cp .env.example .env
# 按需修改 .env 中的时区和旧版账号设置
docker compose up -d --build
```

两个部署模板都设置了 `VRTIME_AUTO_PCVR_WATCH=0`。个人数据请使用个人账号登录。默认不允许匿名读取旧账号数据，只有仍需访问旧版默认账号时，才为 `VRTIME_SYNC_TOKEN` 单独设置随机密钥。升级时请清除旧模板中的占位密钥。使用 [Nginx 模板](server/deploy/nginx-vrtime.conf) 时补齐域名和 HTTPS 证书配置，限制后端 8787 端口仅供反向代理访问。

从仓库根目录为自建服务构建 Release APK，发布安装前需自行签名。

```bash
cd android
sh ./gradlew assembleRelease -PvrtimeCloudUrl=https://vr.example.com
```
