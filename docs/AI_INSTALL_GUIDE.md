# 抖映（myDV）AI 硬件体检与定制构建安装指南

本指南面向接手部署本项目的 AI Agent，定义了一套「**先硬件体检、再按硬件参数化定制构建、最后校验安装**」的标准流程。

> **当前版本（`v2.5.1` / `versionCode=251`）已支持全参数构建注入**：AI 体检完目标设备后，**无需修改 Kotlin / Manifest 源码**，直接通过 Gradle `-Pmydv.*` 参数或环境变量即可将应用名称、默认浏览模式、默认解码策略、右上角时钟开关、预加载条数与视频/内存/图片缓存上限编译进 APK。

---

## 一、AI 必查的硬件体检清单（ADB 只读采集）

安装前必须在同一局域网执行以下只读命令，**严禁跳过型号核对直接装到非目标手机设备**：

1. **设备身份与 TV 大屏环境（防误装校验）**
   ```bash
   adb -s <IP:5555> shell "getprop ro.product.brand; getprop ro.product.model; getprop ro.product.device; getprop ro.build.version.sdk; getprop ro.product.cpu.abi"
   adb -s <IP:5555> shell pm list features | grep leanback
   ```
2. **物理内存与进程堆上限（决定 `MemoryTier` 与是否开启多列片库）**
   ```bash
   adb -s <IP:5555> shell cat /proc/meminfo | head -n 5
   adb -s <IP:5555> shell "getprop ro.config.low_ram; getprop dalvik.vm.heapgrowthlimit; getprop dalvik.vm.heapsize"
   ```
3. **内置闪存可用空间（决定磁盘缓存上限）**
   ```bash
   adb -s <IP:5555> shell df -h /data
   ```
4. **编解码器硬解能力与实测帧率（决定 `H264_FIRST` vs `SMART`）**
   ```bash
   adb -s <IP:5555> shell "cat /vendor/etc/media_codecs*.xml /system/etc/media_codecs*.xml 2>/dev/null"
   ```
   重点核对：
   - 硬件解码器组件（如 `OMX.hisi.video.decoder.avc` / `hevc`、`OMX.amlogic.*`、`OMX.MTK.*`、`c2.*`）与 `OMX.google.*` 软解器；
   - `media_codecs_performance.xml` 中 `1920x1080` 与 `3840x2160` 的 `measured-frame-rate`；
   - 是否存在高 Profile/Level HEVC（如抖音常见的 `hvc1.1.6.L186`）硬件不兼容或回落 1080p 软解风险。
5. **CPU 核心数与实时负载**
   ```bash
   adb -s <IP:5555> shell "cat /proc/cpuinfo | grep -E 'processor|Hardware|Features' | head -n 20; dumpsys cpuinfo | head -n 15"
   ```

---

## 二、直接投喂给 AI 的标准安装提示词

复制下方文本发给执行装机的 AI（替换 `<项目路径>` 与 `<设备IP:端口>`）：

```text
请把 <项目路径> 里的「抖映 / myDV」按目标设备的硬件实测指标定制编译并部署到 <设备IP:端口>。
严禁跳过体检套默认包，也禁止未核对型号前直接 adb install。请按以下 4 步执行：

【第 1 步：只读硬件体检与防误装确认】
1. adb connect <设备IP:端口> 后读取 ro.product.brand / ro.product.model / ro.product.device，确认是目标投影仪或电视盒子。
2. 采集并汇总以下实测数据：
   - 内存：/proc/meminfo (MemTotal, MemAvailable)、ro.config.low_ram、dalvik.vm.heapgrowthlimit。
   - 存储：df -h /data 可用容量（Available）。
   - 编解码器：从 /vendor/etc/media_codecs*.xml 与 /system/etc/media_codecs*.xml 提取 H.264/HEVC 硬解与软解的 1080p/4K measured-frame-rate、最高码率及分辨率限制。
   - CPU/系统：SDK 版本、ABI、CPU 核数与 dumpsys cpuinfo 当前空闲负载。

【第 2 步：产出「整机推荐配置表」并确认参数】
按以下硬件分级标准生成整体配置方案：
1. 设备分级（LOW / MID / HIGH）：
   - LOW：isLowRam=true 或总内存 <= 2GB 或 heapgrowthlimit <= 128MB
   - MID：总内存 3~4GB 且 heapgrowthlimit <= 256MB
   - HIGH：总内存 > 4GB 且 heapgrowthlimit > 256MB 且 1080p 硬件解码稳定 >= 120fps
2. 默认首页交互模式（mydv.defaultBrowseMode）：
   - LOW / 入门四核投影仪：DIRECT_FEED（沉浸直刷，避免多列封面网格占用显存与图片解码堆）
   - MID（可用内存充裕）或 HIGH：可设为 GRID_LIST（开启多列片库网格选片）
3. 缓存与预加载（视频磁盘缓存 + 图片磁盘缓存总和严禁超过 /data 剩余空间的 15%）：
   - 视频磁盘缓存（mydv.diskCacheOverrideMb，0 为自动分层 256/384/512MB）：LOW=128~256 / MID=384 / HIGH=512~1024（若 /data 可用 < 2GB 则压到 <= 128）
   - 播放器内存缓冲（mydv.targetBufferOverrideMb，0 为自动分层 10/20/32MB）：LOW=10 / MID=20 / HIGH=32
   - 图片磁盘缓存（mydv.imageCacheOverrideMb，0 为自动分层 64/96/128MB）：LOW=64 / MID=96 / HIGH=128
   - 默认预加载视频数（mydv.defaultPreloadCount，仅允许 1/3/5/10）：LOW=1~3 / MID=5 / HIGH=5~10
4. 解码策略（mydv.defaultDecoderStrategy）：
   - 推荐大多数电视/投影仪（如海思 Hi3751）设为 H264_FIRST：优先走最稳的 H.264 硬解，仅在视频缺少 H.264 流时才自动兼容 HEVC，避免踩 hvc1.1.6.L186 卡死并跌入 CPU 软解。
   - 仅当明确验证该机硬件 HEVC 全规格稳定且无 L186 卡死时，才可设为 SMART（HEVC 优先）；严禁在 1080p 软解实测 < 60fps 设备上设为 SOFTWARE_FIRST。
5. 展示与播放页设置：
   - 应用桌面名（mydv.appLabel）：例如 "抖映" 或 "MYDV"（无版本号后缀）。
   - 播放页右上角时钟（mydv.defaultShowPlayerClock）：默认 true（按 Asia/Shanghai 显示时间）。

【第 3 步：直接用 Gradle 构建参数打出定制 APK】
无需改动源码，在 <项目路径> 执行：
./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease --no-daemon \
  -Pmydv.appLabel="<名字>" \
  -Pmydv.defaultBrowseMode="<DIRECT_FEED|GRID_LIST>" \
  -Pmydv.defaultDecoderStrategy="<H264_FIRST|SMART|FORCE_H264>" \
  -Pmydv.defaultPreloadCount=<1|3|5|10> \
  -Pmydv.defaultShowPlayerClock=<true|false> \
  -Pmydv.diskCacheOverrideMb=<0或MB整数> \
  -Pmydv.targetBufferOverrideMb=<0或MB整数> \
  -Pmydv.imageCacheOverrideMb=<0或MB整数>

注意边界：若目标设备已安装过旧版并在 SharedPreferences("playback") 中保存过设置，覆盖安装只会更新代码层的内存/磁盘缓存上限与全新安装默认值，不会覆盖用户先前手动保存过的偏好；如需重置默认设置请在确认后清应用数据或重装。

【第 4 步：核对安装并实机验证】
1. 仅向已校验型号的 <设备IP:端口> 执行 adb install -r app/build/outputs/apk/release/app-release.apk。
2. 冷启后通过 logcat 核对实际调用的解码器为硬件解码（非 OMX.google 软解），无 AndroidRuntime:E 崩溃且内存占用正常。
```

---

## 三、已支持直接打进 APK 的构建参数总表

以下全部参数已在 [app/build.gradle.kts](../app/build.gradle.kts) 中完成校验与注入（同时支持 `-Pmydv.*` Gradle 属性或 `MYDV_*` 环境变量）：

| 参数（Gradle Property / Env） | 允许值与校验范围 | 默认值 | 代码/Manifest 生效点 |
| :--- | :--- | :--- | :--- |
| `mydv.applicationId` / `MYDV_APPLICATION_ID` | 合法包名 | `com.github.mytv.dv.v2` | `defaultConfig.applicationId` |
| `mydv.versionCode` / `MYDV_VERSION_CODE` | 正整数 | `251` | `defaultConfig.versionCode` |
| `mydv.versionName` / `MYDV_VERSION_NAME` | 版本名字符串 | `2.5.1` | `defaultConfig.versionName` |
| `mydv.appLabel` / `MYDV_APP_LABEL` | 非空纯文本（不含 `<>&$`） | `抖映` | [AndroidManifest.xml](../app/src/main/AndroidManifest.xml) `${appLabel}` 与 `BuildConfig.APP_LABEL` |
| `mydv.defaultBrowseMode` / `MYDV_DEFAULT_BROWSE_MODE` | `DIRECT_FEED`, `GRID_LIST` | `DIRECT_FEED` | [PlaybackSettings.kt](../app/src/main/kotlin/com/github/mytv/dv/feature/settings/PlaybackSettings.kt) |
| `mydv.defaultDecoderStrategy` / `MYDV_DEFAULT_DECODER_STRATEGY` | `H264_FIRST`, `SMART`, `HARDWARE_FIRST`, `SOFTWARE_FIRST`, `FORCE_H264`, `FORCE_HEVC` | `H264_FIRST` | [PlaybackSettings.kt](../app/src/main/kotlin/com/github/mytv/dv/feature/settings/PlaybackSettings.kt) 与 [BrowserViewModel.kt](../app/src/main/kotlin/com/github/mytv/dv/feature/browser/BrowserViewModel.kt) |
| `mydv.defaultVideoQuality` / `MYDV_DEFAULT_VIDEO_QUALITY` | `AUTO`, `P480`, `P720`, `P1080` | `AUTO` | [PlaybackSettings.kt](../app/src/main/kotlin/com/github/mytv/dv/feature/settings/PlaybackSettings.kt) |
| `mydv.defaultPreloadCount` / `MYDV_DEFAULT_PRELOAD_COUNT` | `1`, `3`, `5`, `10` | `5` | [PlaybackSettings.kt](../app/src/main/kotlin/com/github/mytv/dv/feature/settings/PlaybackSettings.kt) |
| `mydv.defaultShowPlayerClock` / `MYDV_DEFAULT_SHOW_PLAYER_CLOCK` | `true` / `false`（或 `1`/`0`） | `true` | [PlaybackSettings.kt](../app/src/main/kotlin/com/github/mytv/dv/feature/settings/PlaybackSettings.kt)（播放页右上角时钟） |
| `mydv.diskCacheOverrideMb` / `MYDV_DISK_CACHE_OVERRIDE_MB` | `0`（自动分层）或 `32..4096` | `0` | [DeviceMemoryPolicy.kt](../app/src/main/kotlin/com/github/mytv/dv/playback/DeviceMemoryPolicy.kt)（视频磁盘缓存） |
| `mydv.targetBufferOverrideMb` / `MYDV_TARGET_BUFFER_OVERRIDE_MB` | `0`（自动分层）或 `4..256` | `0` | [DeviceMemoryPolicy.kt](../app/src/main/kotlin/com/github/mytv/dv/playback/DeviceMemoryPolicy.kt)（ExoPlayer 内存缓冲） |
| `mydv.imageCacheOverrideMb` / `MYDV_IMAGE_CACHE_OVERRIDE_MB` | `0`（自动分层）或 `16..1024` | `0` | [MyDvApplication.kt](../app/src/main/kotlin/com/github/mytv/dv/app/MyDvApplication.kt)（Coil 图片磁盘缓存） |
| `mydv.keystore.*` / `MYDV_KEYSTORE_*` | 签名库路径、密码与别名 | Debug 签名兜底 | [app/build.gradle.kts](../app/build.gradle.kts) `signingConfigs.release` |
