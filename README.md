# VRTime

开源、跨平台的 VR 游玩时长记录与云端同步工具，同时支持 **Meta Quest（Horizon OS）** 与 **PICO（PICO OS）**。

- **GitHub 仓库**：https://github.com/zhanghan-13/VRTime
- **开源协议**：MIT License

## 核心功能

- **GitHub 风格活跃热力图**：按天直观记录过去半年的 VR 活跃趋势与连续打卡天数，点击任意日期即可查看当天游玩明细。
- **单应用游玩时长统计**：记录每款 VR 应用的累计时长、游玩次数、精确记录/历史存量拆分以及 Quest / PICO / PCVR 多端分布。
- **PCVR 串流自动识别**：内置 **Virtual Desktop、Steam Link、Meta Quest Link / Air Link、PICO 互联（PICO Connect）、ALVR** 白名单，也支持自定义新增串流包名；自动合并呼出系统菜单/安全边界造成的短暂中断，跨午夜游玩自动按自然日拆分。
- **双层历史存量抢救与保存（不污染每日热力图）**：
  - **精确会话层（`play_sessions`）**：驱动每日统计与热力图。除近 10 天 `UsageEvents` 精确事件外，支持自动补捞 Android `INTERVAL_DAILY` 残留日汇总，并配套 PC 端抢救工具从 **VRChat 本地日志、Windows `SRUDB.dat`（近 60 天逐小时 PCVR）、iOS 苹果健康（PICO 运动中心同步）、Meta 官方归档**中尽最大努力抢救逐天记录。
  - **历史存量基线层（`legacy_baselines`）**：支持一键扫描头显 `INTERVAL_MONTHLY / INTERVAL_YEARLY`（近 2 年累计存量，自动扣除已有精确记录防重复）、导入 **SteamVR 终身累计总时长** 以及手动补录老账；完整计入生涯总时长与单应用排行，绝不污染热力图。
- **跨平台同游戏合并**：内置跨平台游戏归一化目录（自动将 Meta Quest、PICO 与 SteamVR PCVR 上不同包名的同款游戏如 **VRChat / Beat Saber / Eleven Table Tennis / 实况钓鱼** 合并为同一款游戏），展示三端彩色时长拆解，并支持手动合并/解除自定义游戏别名。
- **多用户账号体系 + 头显 6 位快捷配对码**：服务端支持正式注册/登录（PBKDF2-SHA256 密码加盐哈希 + 全表 `user_id` 严格隔离）；在 Quest / PICO 头显内点击「获取 6 位配对码」，于手机/电脑 Web 看板确认即可免打字自动绑定头显并同步（亦支持直接账号密码登录）。
- **一键本地数据导出与导入恢复**：支持一键导出为 **VRTime v2 JSON（含全部会话与存量基线）** 或 **CSV（Excel 表格）** 到 `Download/VRTime/`，并支持在 App 或 Web 看板中一键导入恢复。

---

## 目录结构

```text
VRTime/
├── android/                  # Kotlin + Jetpack Compose VR 2D 面板客户端
│   └── app/src/main/java/com/vrtime/app/
│       ├── model/            # 数据模型（PlaySession / LegacyBaseline）& 串流白名单
│       ├── data/             # Room v2 数据库（含迁移）、JSON/CSV 导出导入器
│       ├── tracking/         # UsageStatsManager 精确采集 + 头显近 2 年历史存量扫描
│       ├── sync/             # 多设备云端双向同步客户端（会话 + 存量基线）
│       └── ui/               # 暗色 VR 2D 看板 UI（总览、应用时长、数据与同步、关于）
├── server/                   # 零依赖云端同步服务端 + 内置 Web 看板
│   ├── vrtime_server.py      # Python 3 + SQLite (WAL) 同步 API、导出与 JSON 导入接口
│   ├── web/index.html        # 同款 Web 端 VR 活跃热力图看板
│   ├── test_server.py        # 自动化接口测试
│   ├── Dockerfile
│   ├── docker-compose.yml
│   └── deploy/               # systemd 服务配置 & Nginx 反代模板
└── tools/                    # 零依赖 PC 端历史存量与逐天记录抢救工具
    ├── vrtime_recover.py     # 支持 Steam / VRChat / SRUM 60天 / Apple Health / Meta 归档
    ├── test_recover.py       # 抢救解析器单元测试
    └── README.md             # 各渠道抢救命令手册
```

---

## 一、本地运行与开发调试

### 1. 启动本地服务端与 Web 看板
```bash
cd server
python3 vrtime_server.py
```
浏览器打开 `http://127.0.0.1:8787` 即可查看 Web 看板（本地默认口令 `vrtime-demo-key`）。

### 2. 编译 Android 客户端（Kotlin + Jetpack Compose）
在 `android/` 目录下执行（构建正式版时可通过 `-PvrtimeCloudUrl` 注入你的线上服务端域名）：
```bash
cd android
./gradlew testDebugUnitTest assembleDebug
# 打包指向正式云端地址的 Release APK：
./gradlew assembleRelease -PvrtimeCloudUrl=https://your-domain.com
```

### 3. 抢救 PC / 第三方历史存量与逐天记录
详见 [`tools/README.md`](tools/README.md)，示例：
```bash
cd tools
python3 vrtime_recover.py --steam-local --vrchat-logs -o vrtime-recovery.json
# 或直接推送到你的 VRTime 服务端：
python3 vrtime_recover.py --steam-local --vrchat-logs --push-url http://127.0.0.1:8787 --sync-key vrtime-demo-key
```

---

## 二、安装到 Meta Quest / PICO 真机并授权

> 已在 **Meta Quest 3（Horizon OS / Android 14）** 与 **PICO 4 Ultra（PICO OS / Android 14）** 双真机完成全流程实测验证：自动识别设备型号与平台、精准过滤 Horizon OS / PICO OS 空间多窗口系统组件、自动识别 `PICO 互联` / `Meta Remote Desktop` 等串流时长并自动抢救近 2 年历史存量。

1. 头显开启开发者模式与 USB / 无线调试后，执行安装并**一次性授予使用情况访问权限**（PICO 4 Ultra 也可直接在 App 内点击「打开系统授权页」授权）：
   ```bash
   adb install -r android/app/build/outputs/apk/debug/app-debug.apk
   adb shell cmd appops set com.vrtime.app GET_USAGE_STATS allow
   # 若用 USB 联调本地 PC 服务端（http://127.0.0.1:8787），额外执行端口映射：
   adb reverse tcp:8787 tcp:8787
   ```
2. 打开头显内的 **VRTime** → 进入 **「账号与同步」**：
   - 推荐：先在电脑或手机打开 Web 看板注册/登录账号，然后在头显内点击 **「获取 6 位配对码」**，在网页端点击 **「绑定头显」** 输入 6 位码即可免打字自动完成账号绑定与双端同步（也支持直接在头显内输入账号密码登录）；
   - 点击 **「一键扫描头显历史存量（近 2 年）」**，立即抢救头显里保留的历史记录；
   - 随时可点击 **「一键导出 JSON」** / **「一键导出 CSV」** 备份到 `Download/VRTime/`，或点击 **「导入 JSON 备份」** 恢复数据。

---

## 三、部署服务端到云服务器（以阿里云 ECS 为例）

### 方式 A：直接 Python 3 + systemd（最轻量，无需安装 Docker）
```bash
sudo mkdir -p /opt/vrtime/data
# 上传 server/ 到 /opt/vrtime/server，并修改 deploy/vrtime.service 中的 VRTIME_SYNC_TOKEN
sudo cp /opt/vrtime/server/deploy/vrtime.service /etc/systemd/system/vrtime.service
sudo systemctl daemon-reload
sudo systemctl enable --now vrtime
```
搭配 `server/deploy/nginx-vrtime.conf` 配置域名与 HTTPS 证书即可。

### 方式 B：Docker Compose
```bash
cd server
cp .env.example .env
# 编辑 .env 修改 VRTIME_SYNC_TOKEN
docker compose up -d --build
```
