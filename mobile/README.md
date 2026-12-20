# VRTime 手机端

在手机上登录与头显相同的服务器和账号，可以看 PICO、Quest、SteamVR 合并后的累计时长、近 7 天时长、历年日历与游戏排行。手机不采集本机应用使用记录。头显和电脑上的记录要先同步到服务端，手机上点「刷新」就能看到。

1. 登录页默认填入 `https://vrtime.bugdesigner.cn`。使用[自建服务](../docs/development.md)时改成头显所用的 HTTPS 根地址，不要附加 `/api/v1`。已登录的手机会继续连接原服务器。切换前先退出，再在新地址用迁移后的账号登录。
2. 打开「日历」，默认显示最近有记录的年份。用年份两侧的「上一年」「下一年」切换，自动跳过空年份。只有一年时直接显示年份。用「上月」「下月」在这一年内翻月。选定游戏后，可切换的年份、当年活跃天数、时长和每日明细随之更新。点有颜色的日期查看当天各平台的记录，时间按服务器时区显示。
3. 在「分享卡」填写独立的公开昵称，选择是否公开具体时段，再点「开启分享并生成卡片」。分享默认关闭，具体时段默认隐藏。可把卡片 PNG 发到系统分享面板，或单独复制链接。换链接或关闭分享会立即停用原二维码，已发出的图片仍可查看。

年份和游戏筛选只影响日历和当天明细。没有具体日期的时长仍计入累计时长和排行。使用尚未支持年历的旧版自建服务时，日历仍显示近 182 天，升级服务端后即可查看历年记录。

在「分享卡 → 隐藏游戏」中搜索并勾选游戏，选择会立即保存，即使尚未开启分享也能设置。已隐藏的游戏仍在你自己的日历、游戏排行和总时长中显示。访客主页、分享卡和公开排行榜的总时长与明细都会排除这些游戏。取消勾选后恢复展示。已经发出的图片不会更新。

分享卡的热力图显示未隐藏游戏近 26 周的记录。扫码或打开原有的有效链接，访客可以[切换年份查看全年日历](../README.md#分享卡片和访客主页)。累计活跃天数按所有年份的游玩日期统计，同一天只算一次。

**二维码地址。** 手机用 USB 调试地址连接时，需要在服务器上设置 `VRTIME_PUBLIC_URL`，例如 `https://vr.example.com`，让其他设备能访问同一服务。这个设置只影响分享链接与二维码，登录和获取数据始终使用登录时选择的地址。没有外部地址时，手机仍可通过 USB 查看记录。

## Android

项目与头显使用不同的包名。手机端为 `com.vrtime.mobile`，最低 Android 8.0。使用仓库的 Gradle Wrapper、JDK 17 或以上和 Android SDK Platform 37。先设置 `ANDROID_HOME`，在仓库根目录编译。

```powershell
.\android\gradlew.bat -p .\mobile testDebugUnitTest assembleDebug
adb devices -l
$phone = "替换为上一步列出的手机序列号"
adb -s $phone install -r .\mobile\android\build\outputs\apk\debug\app-debug.apk
```

Release 构建使用 `assembleRelease`，输出位于 `mobile/android/build/outputs/apk/release/`，分发前需自行签名。调试版额外允许本机 HTTP 回环地址。电脑的服务监听 8787 端口时，可执行以下命令，然后点登录页的「USB 调试 · 填入本机地址」。

```powershell
adb -s $phone reverse tcp:18965 tcp:8787
```

## iOS

使用 Apple Silicon Mac、Xcode、JDK 和 [XcodeGen](https://github.com/yonaskolb/XcodeGen)。工程支持 iOS 16 及以上的真机和 ARM64 模拟器。从仓库根目录执行以下命令。

```sh
cd mobile/ios
xcodegen generate
xcodebuild -project VRTime.xcodeproj -scheme VRTime -configuration Debug \
  -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
```

打开 `VRTime.xcodeproj`，选择模拟器可直接运行。在真机上运行需配置 Apple 签名团队和可用的 Bundle Identifier。首次构建会下载 Kotlin/Native 依赖，Xcode 的构建脚本通过 [Gradle 直接集成](https://kotlinlang.org/docs/multiplatform/multiplatform-direct-integration.html)生成 `VRTimeKit`。此版本在 Windows 下开发，iOS 工程尚未在 Xcode 编译或真机验收。

## 工程结构

- `src/commonMain/kotlin` 包含两端共享的 Compose 页面、日历和接口逻辑。Android 编译时直接加入该源码目录，iOS 在独立的 [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.13.0) 工程里引用同一目录。两套构建互不依赖对方的 SDK。
- `android/` 使用 Android Keystore 加密登录令牌，系统分享通过 FileProvider 临时授权读取 PNG。
- `ios/` 用 Swift 对接 URLSession、钥匙串、剪贴板和系统分享。两端都不保存密码。
- 鸿蒙工程见 [harmony/](harmony/)。
