# VR Time

开源、跨平台的 VR 游玩时长记录与云端同步工具，同时支持 **Meta Quest（Horizon OS）** 与 **PICO（PICO OS）**。

- **GitHub 仓库**：https://github.com/zhanghan-13/vr-time
- **开源协议**：MIT License

## 核心功能

- **GitHub 风格活跃热力图**：按天直观记录过去半年的 VR 活跃趋势与连续打卡天数，点击任意日期即可查看当天游玩明细。
- **单应用游玩时长统计**：记录每款 VR 应用的累计时长、游玩次数、平均单次时长以及 Quest / PICO 双端分布。
- **PCVR 串流自动识别**：内置 **Virtual Desktop、Steam Link、Meta Quest Link / Air Link、PICO 互联（PICO Connect）、ALVR** 白名单，也支持自定义新增串流包名；自动合并呼出系统菜单/安全边界造成的短暂中断，跨午夜游玩自动按自然日拆分。
- **多头显云端同步**：在 Quest 与 PICO 上填入同一个同步口令即可合并多台头显的游玩记录，用户无需感知底层服务器地址。
- **一键本地数据导出**：支持一键导出为 **JSON（完整备份）** 或 **CSV（Excel 表格）** 到 `Download/VRTime/`，也支持通过「另存为」自选目录保存。
- **配套零依赖云端服务 + Web 看板**：Python 3 标准库 + SQLite（WAL）单文件后端，支持 Docker Compose 或 systemd 一键部署到云服务器，自带同款暗色 Web 看板与导出能力。

---

## 目录结构

```text
vr-time/
├── android/                  # Kotlin + Jetpack Compose VR 2D 面板客户端
│   └── app/src/main/java/com/vrtime/app/
│       ├── model/            # 数据模型 & Quest/PICO 串流包名白名单
│       ├── data/             # Room 本地数据库、一键导出器（JSON/CSV）、演示数据
│       ├── tracking/         # UsageStatsManager 采集器 & 会话合并/跨日拆分引擎
│       ├── sync/             # 多设备云端同步客户端
│       └── ui/               # 暗色 VR 2D 看板 UI（总览、应用时长、数据与同步、关于）
└── server/                   # 零依赖云端同步服务端 + 内置 Web 看板
    ├── vrtime_server.py      # Python 3 + SQLite (WAL) 同步 API & 导出接口
    ├── web/index.html        # 同款 Web 端 VR 活跃热力图看板
    ├── test_server.py        # 自动化接口测试
    ├── Dockerfile
    ├── docker-compose.yml
    └── deploy/               # systemd 服务配置 & Nginx 反代模板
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
生成的安装包位于 `android/app/build/outputs/apk/`。

---

## 二、安装到 Meta Quest / PICO 真机并授权

1. 头显开启开发者模式与 USB / 无线调试后，执行安装并**一次性授予使用情况访问权限**：
   ```bash
   adb install -r android/app/build/outputs/apk/debug/app-debug.apk
   adb shell cmd appops set com.vrtime.app GET_USAGE_STATS allow
   ```
2. 打开头显内的 **VR Time** → 进入 **「数据与同步」**：
   - 确认系统采集权限为 **「已授权」**，关闭「演示模式」即可开始真实记录；
   - 在你的 Quest 和 PICO 上填写相同的「同步口令」并点击 **「立即云端同步」** 即可合并双端数据；
   - 随时可点击 **「一键导出 JSON」** / **「一键导出 CSV」** 将全部游玩记录保存到 `Download/VRTime/`。

---

## 三、部署服务端到云服务器（以阿里云 ECS 为例）

### 方式 A：直接 Python 3 + systemd（最轻量，无需安装 Docker）
```bash
sudo mkdir -p /opt/vr-time/data
# 上传 server/ 到 /opt/vr-time/server，并修改 deploy/vrtime.service 中的 VRTIME_SYNC_TOKEN
sudo cp /opt/vr-time/server/deploy/vrtime.service /etc/systemd/system/vrtime.service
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
