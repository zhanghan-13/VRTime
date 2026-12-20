# VRTime 测试与部署

[返回项目首页](../README.md) · [USB 安装](../README.md#编译并安装头显调试版) · [升级前备份](../README.md#从旧版本升级到-140)

## 只通过 USB 同步

如果只想让头显通过数据线连接电脑，可以单独启动本机看板和同步接口。下面的命令只监听 `127.0.0.1`，不启动局域网发现和 SteamVR 后台采集。它使用默认数据库 `server/data/vrtime.db`，自定义过数据库位置的用户请先改好路径。

1. 在电脑上打开[本机看板](http://127.0.0.1:8787)。如果已经按这个方式启动了服务，直接跳到第 3 步。如果普通服务还在运行，先在原终端按 `Ctrl+C` 停止它。
2. 在仓库根目录打开 PowerShell，运行下面这段命令，保持窗口打开。

   ```powershell
   @'
   from server.vrtime_server import VRTimeHTTPServer, VRTimeStore

   store = VRTimeStore("server/data/vrtime.db")
   with VRTimeHTTPServer(("127.0.0.1", 8787), store, "") as server:
       server.serve_forever()
   '@ | python -B -
   ```

3. 用 USB 连上装好[头显调试版](../README.md#编译并安装头显调试版)的设备。在另一个终端运行 `adb reverse tcp:8787 tcp:8787`，再到头显的「账号与同步」里登录，点「立即云端同步」。

拔插数据线后，通常只需重做第 3 步的端口转发。电脑重启后，先重新启动服务。两种情况都不用重装应用。

## 在头显上验证

下面的命令从仓库根目录执行。两种测试使用不同的包名，均不会覆盖日常使用的 `com.vrtime.app`。每次只构建其中一种。

| 想验证什么 | 使用哪个包 | 数据来源 |
| --- | --- | --- |
| 历史扫描是否重复计时，旧数据库能否正常升级 | `com.vrtime.app.verify` | 头显系统的使用记录和临时测试库，全程离线 |
| 断线、重启、跨设备修改后能否同步 | `com.vrtime.app.synctest` | 电脑上的临时服务、测试账号和合成记录 |

### 独立验证包

用 USB 连接一台 PICO 4 Ultra。脚本先检查包名、测试入口和权限，再给验证包临时授予使用情况访问权限。它连续扫描两次历史记录，挑出最多 12 条会话，模拟只采到一半、后来补齐的过程。新装的验证包会在结束后自动移除。

`android/app/build/outputs/vrtime-verify-result.txt` 只保存检查状态和汇总数字。`replayMismatches` 为 0 表示回放样本逐条吻合。`replayOldExcessMs` 是旧算法在模拟场景下多算的毫秒数，不能从真实账号里直接扣掉。

```powershell
.\android\gradlew.bat -p .\android assembleDebug "-PvrtimeVerify=true"
Copy-Item .\android\app\build\outputs\apk\debug\app-debug.apk .\android\app\build\outputs\apk\debug\vrtime-verify.apk
.\tools\验证头显.cmd
```

### 真机端到端联调

设置 `ANDROID_HOME` 指向 Android SDK，保留头显的 TCP 18965 端口供测试使用。以下命令构建带独立包名的联调版，不能与离线验证参数同时使用。连接多台头显时，用 `adb devices` 查看序列号，每次加上 `--serial <序列号>` 指定一台。

```powershell
.\android\gradlew.bat -p .\android assembleDebug "-PvrtimeSyncTest=true"
python -B .\tools\verify_sync.py
```

脚本在电脑的回环地址启动临时服务器，通过 ADB 转发连接 `com.vrtime.app.synctest`。联调包不申请读取系统使用记录的权限。测试使用临时账号、合成记录和临时 SQLite 数据库，覆盖 PCVR 存量抵扣、301 条会话分批上传、丢失回执后重启重试、并发同步、跨设备删除、账号切换、看板统计和 JSON 导出。结束时移除临时包和端口转发。如果头显已有同名测试包，脚本会停止。

联调还会验证分享默认关闭、生成 PNG、更新昵称、轮换及撤销。在 `verify_sync.py` 后加 `--card .\test-card.png` 可在移除测试包前取出测试卡片和同名的 `.txt` 预期网址，两个文件都必须不存在。图片中的链接已经撤销。

## 运行自动化测试

在仓库根目录执行。服务端测试会在本机临时开启 HTTP 和 UDP 端口。Web 测试需要 Node.js 18 或更高版本。

```powershell
.\android\gradlew.bat -p .\android testDebugUnitTest
python -B -m unittest discover -s server
python -B -m unittest discover -s tools
node --test server/test_web.cjs
```

可选的浏览器联调需要 Chrome 和三个测试依赖。脚本在本机启动两个独立端口，用临时库和测试账号生成卡片，解码下载的 PNG，打开访客页并验证时段隐藏、换链接和撤销。

```powershell
python -m pip install playwright pillow zxing-cpp
python -B tools/verify_share.py
python -B tools/verify_headset_web.py
```

头显版测试使用临时账号从 Web 看板进入 `/headset/`，检查登录复用、热力图、游戏详情、排序、窄屏导航和退出登录。无需连接头显。

## 游戏可见性

用账号登录后，`GET /api/v1/share/visibility` 返回自己的游戏及隐藏状态。`POST` 到同一地址，传入 `{"gameId":"…","hidden":true}` 隐藏一款游戏，或把 `hidden` 改为 `false` 恢复公开。保存后返回更新后的游戏列表，无需开启分享。

导入一款尚未出现的私人游戏前，可以先提交 `{"packageName":"example.game","hidden":true}`。只有在响应确认 `hidden: true` 后才上传对应包名的记录。旧服务器不支持这个操作，需要先升级。已有隐藏名单的服务器若要回退到不支持该功能的版本，须先停止对外分享及榜单访问，以免重新公开记录。

旧版分享卡使用 `GET /api/v1/me/profile` 的近 182 天数据，同样遵守隐藏设置。个人看板使用 `GET /api/v1/me/profile?calendar=annual` 或私有统计接口。导出和同步仍包含私人记录，请只把分享链接和新生成的卡片发给访客。

Windows 采集器将明确指定的独立 OpenVR 游戏发往 `POST /api/v1/share/private-import`，只接受含 `sessions` 的请求。会话使用 `openvr:` 加小写程序文件名作为包名。隐藏设置和本批会话在同一事务中提交，成功后返回 `hidden: true` 和导入计数。客户端不会回退到普通导入。配置方法见[独立游戏采集](../tools/README.md#额外记录一款仅自己可见的独立游戏)。

## 分享地址

未配置 `VRTIME_PUBLIC_URL` 时，卡片沿用生成它的客户端当前所连服务根地址。填入访客能访问的服务根地址，例如 `https://vr.example.com`，重启后重新生成图片。头显的 USB 同步地址和鉴权请求仍使用原地址。仅设置变量不会创建域名、证书或公网转发。

独立访客域名只需向同一服务转发 `/p/`、`/api/v1/public/`、`/assets/profile.js`、`/assets/profile.css` 和 `/assets/icon.svg`。应用登录、同步和 `/mobile/` 走主服务。请勿缓存访客数据或记录含分享密钥的完整 URL。二维码使用内置的 [Nayuki qrcodegen 1.8.0](../server/qr_encoder.py) 离线生成，许可证见文件头。

本机调试可执行 `python -B tools/share_lan.py`。多网卡环境可指定 `--address 192.168.1.12`，请换成本机地址。使用 `--no-usb` 跳过端口转发。它单独运行 USB 同步和局域网只读服务，不启动 SteamVR 自动采集或 UDP 发现。局域网为 HTTP，请仅在可信网络使用。连接手机后若需登录 Android 调试版，执行 `adb -s <手机序列号> reverse tcp:18965 tcp:8787`，再点「USB 调试 · 填入本机地址」。

## 部署到远程主机

### 迁移已有账号和记录

先让每台设备在原服务器完成同步，停止写入并保留原库。用 Python 3.9 以上和 SQLite 3.27 以上执行以下命令。输出文件必须尚不存在。

```powershell
python -B tools/prepare_cloud_db.py server/data/vrtime.db server/data/vrtime-cloud.db
```

副本保留账号、密码哈希、设备、游玩明细、历史存量、别名、隐藏游戏名单和同步版本。旧版本地空间继续独立保存。登录令牌、配对码、访客链接和本机 SteamVR 绑定均不迁移。原库的授权状态不变。切换后要重新登录，想分享时再生成新链接。

副本含私人数据，只通过加密通道单独传输到目标主机的私有目录，核对两端的 SHA-256。首次安装时把副本作为新服务器的 `vrtime.db`。不要覆盖已有库，后续升级只更新程序。切换后先核对记录，再恢复采集，避免两边同时写入。

### systemd

准备 Python 3.9 或更高版本。将 `server/` 下的 `vrtime_server.py`、`leaderboard.py`、`share_qr.py`、`qr_encoder.py`、`web/` 和 `deploy/` 放到 `/opt/vrtime/server/`。代码由 root 管理，不要附带 `data/` 或本机 `.env`。首次部署先创建服务用户和数据目录。

```bash
sudo useradd --system --user-group --no-create-home --shell /usr/sbin/nologin vrtime
sudo install -d -m 0700 -o vrtime -g vrtime /opt/vrtime/data
# 仅首次迁入旧库时执行，目标必须为空
sudo test ! -e /opt/vrtime/data/vrtime.db && sudo install -m 0600 -o vrtime -g vrtime vrtime-cloud.db /opt/vrtime/data/vrtime.db
```

在 `/etc/vrtime.env` 写入 `VRTIME_PUBLIC_URL=https://vr.example.com`，换成实际域名。该文件也能覆盖[服务模板](../server/deploy/vrtime.service)中的其他环境变量。限制为仅 root 可读写。

```bash
sudo install -m 0644 /opt/vrtime/server/deploy/vrtime.service /etc/systemd/system/vrtime.service
sudo systemctl daemon-reload
sudo systemctl enable --now vrtime
curl -fsS http://127.0.0.1:8787/api/v1/health
```

### Docker Compose

与 systemd 二选一。在仓库根目录执行以下命令。已有 `.env` 时保留原配置，跳过复制步骤。迁移时在首次启动前将副本放到专用的 `server/data/vrtime.db`，不要把备份目录挂进容器。

```bash
cd server
cp .env.example .env
# 在 .env 中填写 VRTIME_PUBLIC_URL，按需修改时区
docker compose up -d --build
```

### 账号和网络设置

两个部署模板都只在主机回环地址发布 8787，关闭新账号注册、UDP 发现、模拟器桥接和本机 SteamVR 采集。个人账号无需配置 `VRTIME_SYNC_TOKEN`。全新空库可在接入公网前临时设 `VRTIME_ALLOW_REGISTRATION=1`，通过 SSH 端口转发在本机看板注册，随后改回 `0` 并重启服务或重新创建容器。直接运行 Python 脚本仍默认允许注册和局域网发现。

将 [Nginx 模板](../server/deploy/nginx-vrtime.conf) 中所有 `vr.example.com` 替换成自己的域名，作为独立站点在 `http` 中加载。首次申请证书时先启用 80 端口段，确保域名解析到本机，ACME 验证目录为 `/var/www/letsencrypt`。取得证书后再启用完整配置，并配置续期后重载。每次重载前先运行 `nginx -t`。保留原有站点，只为此服务开放 80 和 443。

在外网访问 `https://你的域名/api/v1/health`，应返回 `status=ok` 和 `syncVersion=2`。未登录的 `/api/v1/sync/pull` 应返回 401，注册关闭时 `POST /api/v1/auth/register` 应返回 403。用原账号检查电脑看板和 `/mobile/`，确认设备与历史，再切换头显。

### 编译 Release 版

把示例地址换成自己的 HTTPS 服务根地址。在仓库根目录执行以下命令，生成的 APK 需要自行签名。

```bash
cd android
sh ./gradlew assembleRelease -PvrtimeCloudUrl=https://vr.example.com
```
