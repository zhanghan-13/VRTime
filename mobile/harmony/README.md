# VRTime 鸿蒙端

面向 HarmonyOS NEXT 5.0（API 12）手机和平板。使用 ArkUI 管理服务地址与返回导航，用 ArkWeb 打开同一服务的 `/mobile/`。登录、日历、游戏排行及分享管理使用 [移动版页面](../../server/web/mobile.html)。应用通过系统文件选择器保存 PNG，只声明网络权限。需要联网，手机本身的使用记录不会采集。

## 构建和运行

1. 在 DevEco Studio 5.0 或兼容版本打开本目录，安装对应 HarmonyOS SDK，等待工程同步。若使用[华为命令行工具](https://developer.huawei.com/consumer/cn/download/command-line-tools-for-hmos)，在本目录执行 `ohpm install`，再执行 `hvigorw assembleHap --mode module -p product=default -p module=entry@default -p buildMode=debug`。
2. 在项目签名设置选个人开发团队或使用本地调试签名，连接设备后运行 `entry`。请勿把证书和口令提交进仓库。
3. 首次启动预填 `https://vrtime.bugdesigner.cn`。核对地址或改为自建服务的 HTTPS 根地址，登录头显使用的账号，选择有记录的日期，核对时段和排行。打开「分享主页」，设置昵称，选择复制链接或生成海报，点「保存海报」时选择本地文件夹。用另一台设备验证扫码，再关闭分享确认链接失效。
4. 更换服务器之前，可在页面最下方点「退出账号」。不同站点的会话独立保存，更换服务器不会主动注销旧服务器的会话。

当前开发环境没有 HarmonyOS SDK 或鸿蒙真机。工程配置与页面已分别检查，仍需在 DevEco Studio 编译并验证 ArkWeb 下载、返回手势、文件选择和软键盘。未签名前也能用手机浏览器打开同一 HTTPS 服务的 `/mobile/`。
