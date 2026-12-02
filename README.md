<div align="center">

<img src="app/src/main/res/drawable-xxxhdpi/tv_banner.png" width="520" alt="抖映 (myDV) Banner">

# 抖映 (myDV)

**为 Android TV 与智能投影仪原生重构的抖音大屏客户端**

轻量纯净 · 免登录直刷 · 智能硬解防卡死 · 局域网扫码登录 · AI 硬件体检定制构建

*A clean, native Douyin client for Android TV & projectors — built with Kotlin, Jetpack Compose, and Media3.*

**简体中文** · [English](README.en.md)

<p>
  <a href="https://github.com/yangyu2004/myDV/releases/latest">
    <img alt="下载最新 APK" src="https://img.shields.io/badge/%E4%B8%8B%E8%BD%BD%20APK-34a853?style=for-the-badge&logo=android&logoColor=white">
  </a>
  <a href="#安装指南">
    <img alt="快速安装" src="https://img.shields.io/badge/%E5%BF%AB%E9%80%9F%E5%AE%89%E8%A3%85-1f6feb?style=for-the-badge&logo=gnubash&logoColor=white">
  </a>
  <a href="docs/AI_INSTALL_GUIDE.md">
    <img alt="AI 定制装机" src="https://img.shields.io/badge/AI%20%E5%AE%9A%E5%88%B6%E8%A3%85%E6%9C%BA-f59e0b?style=for-the-badge&logo=sparkles&logoColor=white">
  </a>
</p>

<p>
  <a href="https://github.com/yangyu2004/myDV/releases/latest">
    <img alt="Release" src="https://img.shields.io/github/v/release/yangyu2004/myDV?style=flat-square&label=%E6%9C%80%E6%96%B0%E7%89%88%E6%9C%AC&color=2997ff">
  </a>
  <img alt="Android 6.0+" src="https://img.shields.io/badge/Android%20TV-6.0%2B%20(API%2023)-3ddc84?style=flat-square&logo=android&logoColor=white">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-2.1.20-7f52ff?style=flat-square&logo=kotlin&logoColor=white">
  <img alt="Jetpack Compose" src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285f4?style=flat-square&logo=jetpackcompose&logoColor=white">
  <img alt="Media3" src="https://img.shields.io/badge/Media3-ExoPlayer%201.6-ff6f00?style=flat-square">
  <img alt="APK 体积" src="https://img.shields.io/badge/APK%20%E4%BD%93%E7%A7%AF-~3.8%20MB-555555?style=flat-square">
</p>

[核心特性](#核心特性) · [安装指南](#安装指南) · [遥控器操作](#遥控器操作指南) · [登录与隐私](#登录方式与隐私保护) · [AI 定制装机](#ai-硬件体检与定制构建) · [源码构建](#从源码构建)

</div>

---

## 为什么做「抖映」

市面上的大屏短视频应用往往体积臃肿、广告密集、遥控焦点混乱，在 1~2 GB 内存的投影仪或老电视盒子上更容易因为 HEVC 高规格流硬解卡死或内存溢出闪退。

**抖映 (myDV)** 基于 **Kotlin + Jetpack Compose + AndroidX Media3** 从底层重新编写，安装包仅约 **3.8 MB**，聚焦**纯净观看、低配设备流畅硬解、顺手的大屏遥控体验**：

- **零门槛开刷**：装完直接进入游客推荐流全屏连播，自动持久化访客态并记录已看视频，重启不反复重推开头。
- **专治电视硬解疑难杂症**：针对电视/投影仪芯片深度调优解码与预加载管线，告别卡死、黑屏与掉帧。
- **开源可控**：标准多模块 Kotlin/Gradle 工程，无第三方统计与云端中转，支持单命令按硬件参数编译专属 APK。

---

## 核心特性

### 1. 极致流畅的电视播放引擎
- **H.264 硬解优先（`H264_FIRST`）**：默认优先选择兼容性最稳的 H.264 硬解流，避免投影仪/电视盒子在部分高 Profile/Level HEVC（如 `hvc1.1.6.L186`）流上卡死或回落 CPU 软解掉帧；缺失 H.264 流时自动兼容 HEVC。共提供 6 种解码策略随时切换（`H264_FIRST` / `SMART` / `HARDWARE_FIRST` / `SOFTWARE_FIRST` / `FORCE_H264` / `FORCE_HEVC`）。
- **超规格流防卡死与自动恢复**：内置 `SafeVideoRenderersFactory` 拦截超出硬件解码器 `VideoCapabilities` 边界的异形分辨率流（如 `1922×1080`），防止 OMX 硬件解码器 flush 死锁，并在 ExoPlayer 异常阻塞时自动重建恢复。
- **Media3 邻接预加载 & 无锁缓存**：接入 Media3 `PreloadMediaSource` 预载后续视频（支持 `1 / 3 / 5 / 10` 条配置），支持 MP4 与分片感知 HLS 预载；采用无锁并发优化的 `SimpleCache`，上下切视频几乎零等待。
- **低内存设备自动分层**：启动时根据设备物理内存与堆上限自动分级控制视频磁盘缓存、播放器内存缓冲与 Coil 图片缓存，1~2 GB 入门投影仪也能长时间稳定连播。

### 2. 双浏览模式与大屏沉浸体验
- **直刷模式（默认）**：打开即进入推荐流全屏连播，上下键无缝切视频，大幅节省低配投影仪显存与内存。
- **多列片库模式**：高配电视与盒子可在侧边栏或设置中一键切换为多列封面网格选片。
- **四大完整板块**：
  - **推荐**：游客直刷与登录个性化推荐，自动已看去重、可选隐藏竖屏视频。
  - **搜索**：支持实时热搜榜、搜索联想建议、15 个内置快捷分类词与本地搜索历史。
  - **直播**：关注直播间列表、HLS/FLV 多协议与清晰度择优，支持断流自动重连恢复。
  - **我的**：完整个人片库（作品 / 喜欢 / 收藏 / 关注 / 历史）与作者主页浏览。
- **丰富播放控制**：
  - 支持 **0.5× ~ 3.0×** 七档倍速（`0.5 / 0.75 / 1.0 / 1.25 / 1.5 / 2.0 / 3.0`）与清晰度切换（自动 / 480P / 720P / 1080P）。
  - 实时滚动**弹幕叠层**：独立可调开关、透明度、显示区域占比、字号与滚动速度。
  - **右上角实时时钟胶囊**：半透明 `HH:mm` 时钟（`Asia/Shanghai`），短视频与直播页均可在设置中一键关闭。
  - 支持**跟随系统 / 浅色 / 深色**主题模式。

### 3. 轻量灵活的登录与大屏安全设计
- **游客直刷**：无需登录即可刷推荐、看热搜、搜视频、浏览作者公开作品。
- **局域网手机扫码配对**：电视端临时启动本地配对服务并展示二维码，同一 Wi-Fi 下手机扫码一键推送 Cookie，窗口关闭或过期即刻停服。
- **网页二维码 / 手动导入**：亦支持电视内置 WebView 扫码登录或直接粘贴 Cookie。
- **本地加密保存**：账号凭据使用 **Android Keystore** 加密落盘，纯客户端直连，无中转服务器。

---

## 安装指南

### 系统要求
- Android 6.0 及以上（`minSdk 23` / `targetSdk 35`）
- 支持标准 Android TV、国产智能电视（小米 / TCL / 酷开 / 海信等）与智能投影仪

### 方式一：下载预编译 APK（推荐）

1. 前往 [Releases 页面](https://github.com/yangyu2004/myDV/releases/latest) 下载最新的 `myDV-v*.apk`。
2. 选择以下任一方式安装到电视 / 投影仪：
   - **U 盘安装**：将 APK 拷贝到 U 盘，插入电视后在文件管理器中直接安装。
   - **ADB 无线安装**（同一局域网下，需在电视开发者选项开启网络调试）：
     ```bash
     adb connect <电视或投影仪IP>:5555
     adb -s <电视或投影仪IP>:5555 install -r myDV-v2.5.1.apk
     ```

> **提示**：覆盖升级请保留 `-r` 参数，可无损保留已保存的登录态与播放设置。

---

## 遥控器操作指南

| 场景 | 按键 | 操作效果 |
| :--- | :--- | :--- |
| **播放页** | `上键` / `下键` / `频道 ±` | 切换上一个 / 下一个视频（直播页支持切台） |
| **播放页** | `左键` / `右键`（短按） | 快退 / 快进步进跳转，并显示实时 Seek HUD 预览 |
| **播放页** | `左键` / `右键`（长按） | 连续加速拖动进度条，松手即刻提交跳转 |
| **播放页** | `确认 / OK`（单击） | 暂停 / 继续播放 |
| **播放页** | `确认 / OK`（双击） | 点赞并触发红心反馈 |
| **播放页** | `确认 / OK`（长按） | 加入 / 取消收藏 |
| **播放页** | `菜单键` / `设置键` / `H` | 打开视频详情与播放控制菜单 |
| **首页 / 列表** | `菜单键` / `设置键` / `H` | 打开 / 关闭左侧导航抽屉（切换板块、浏览模式、登录与设置） |
| **全局** | `返回键` | 关闭弹窗或返回上一页；首页根视图双击返回防误退出 |

---

## 登录方式与隐私保护

在首页按 **菜单键** 打开侧边导航抽屉，点击 **「登录抖音账号」**，可按需选择：

1. **局域网扫码推送（推荐）**：电视展示二维码 → 手机与电视连接同一 Wi-Fi 后扫码 → 按网页引导推送 Cookie → 配对完成后本地服务自动关闭。
2. **内置网页扫码登录**：直接通过 WebView 展示官方登录页扫码，自动提取会话。
3. **手动输入 Cookie**：适合熟悉浏览器开发者工具的高级用户。

**隐私边界**：
- 所有账号 Cookie 仅保存在本机，并由 **Android Keystore** 加密保护。
- 退出登录立即清空内存状态与本地存储。
- 项目不含任何广告 SDK、行为统计或第三方中转后端。

---

## AI 硬件体检与定制构建

本项目支持**全参数化编译注入**——无需修改任何 Kotlin 或 Manifest 源码，即可通过 Gradle 参数 `-Pmydv.*`（或同名 `MYDV_*` 环境变量）把应用名称、默认浏览模式、解码策略、画质、预加载条数、时钟开关与缓存上限直接编译进 APK。

更进一步，我们编写了专门面向 AI Agent 的 [**AI 硬件体检与定制构建安装指南**](docs/AI_INSTALL_GUIDE.md)：只需复制文档中的标准提示词交给 Claude Code / Codex / Antigravity 等编程助手，它会自动通过 ADB 体检你家电视或投影仪的内存、闪存与硬件解码帧率，再一键编译出最契合该设备硬件的专属安装包。

**自定义参数构建示例（低配 2GB 投影仪）：**

```bash
./gradlew :app:assembleRelease --no-daemon \
  -Pmydv.appLabel="抖映" \
  -Pmydv.defaultBrowseMode="DIRECT_FEED" \
  -Pmydv.defaultDecoderStrategy="H264_FIRST" \
  -Pmydv.defaultPreloadCount=3 \
  -Pmydv.defaultShowPlayerClock=true \
  -Pmydv.diskCacheOverrideMb=192 \
  -Pmydv.targetBufferOverrideMb=10 \
  -Pmydv.imageCacheOverrideMb=64
```

完整参数表见 [docs/AI_INSTALL_GUIDE.md](docs/AI_INSTALL_GUIDE.md#三已支持直接打进-apk-的构建参数总表)。

---

## 从源码构建

### 环境依赖
- **JDK 17**
- **Android SDK Platform 35** & **Build Tools 35.0.0**
- 项目内置 **Gradle Wrapper 8.11.1**（无需额外安装 Gradle）

### 编译与测试

1. 克隆仓库并配置 `ANDROID_HOME`（或在根目录创建 `local.properties` 写入 `sdk.dir=/你的/Android/Sdk`）：
   ```bash
   git clone https://github.com/yangyu2004/myDV.git
   cd myDV
   ```
2. 运行单元测试、Lint 检查与 Debug 构建：
   ```bash
   ./gradlew :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
   ```
3. 构建正式签名 Release APK（配置 `-Pmydv.keystore.*` 或 `MYDV_KEYSTORE_*`）：
   ```bash
   ./gradlew :app:assembleRelease \
     -Pmydv.keystore.file=/path/to/release.jks \
     -Pmydv.keystore.password=*** \
     -Pmydv.keystore.alias=*** \
     -Pmydv.keystore.keyPassword=***
   ```
   > 仅本地联调可临时追加 `-Pmydv.allowDebugSignedRelease=true` 使用调试签名（勿公开分发）。

### 工程架构与技术栈

| 模块 / 组件 | 说明 |
| :--- | :--- |
| `:core`（纯 JVM 模块） | `auth`（Cookie 校验/访客续期/局域网配对服务）、`network`（请求构造/签名/DTO 异步解码）、`domain`（视频/直播/弹幕/分页/解码选择）、`data`（业务 Repository） |
| `:app`（Android TV 应用） | `feature`（Compose TV 界面：推荐/搜索/直播/我的/播放器/设置/弹幕）、`playback`（Media3 缓存/预加载/安全渲染器/内存分层策略）、`auth`（Keystore 加密存储） |
| 核心技术栈 | Kotlin `2.1.20` · Jetpack Compose BOM `2025.04.01` · Media3 ExoPlayer `1.6.1` · OkHttp `4.12.0` · Ktor CIO `3.1.2` · Coil `2.7.0` · ZXing `3.5.3` |

<details>
<summary>查看详细技术设计、迁移记录与验收报告索引（docs/）</summary>

- [docs/AI_INSTALL_GUIDE.md](docs/AI_INSTALL_GUIDE.md) — AI 硬件体检、参数注入表与标准装机提示词
- [docs/MIGRATION.md](docs/MIGRATION.md) & [docs/LEGACY_FEATURE_INVENTORY.md](docs/LEGACY_FEATURE_INVENTORY.md) — 架构重建与功能对齐清单
- [docs/HLS_PRELOADING.md](docs/HLS_PRELOADING.md) & [docs/LIVE_RECOVERY_AND_CACHE.md](docs/LIVE_RECOVERY_AND_CACHE.md) — HLS 分片预载、缓存淘汰与直播自动恢复
- [docs/AUDIO_VIDEO_VERIFICATION.md](docs/AUDIO_VIDEO_VERIFICATION.md) & [docs/MEDIA_RUNTIME_VERIFICATION.md](docs/MEDIA_RUNTIME_VERIFICATION.md) — 音画解码与媒体播放专项验证
- [docs/DANMAKU_MIGRATION.md](docs/DANMAKU_MIGRATION.md) & [docs/DANMAKU_DENSITY_VERIFICATION.md](docs/DANMAKU_DENSITY_VERIFICATION.md) — 弹幕渲染与高密度性能验证
- [docs/LOGIN_MIGRATION.md](docs/LOGIN_MIGRATION.md) & [docs/SESSION_LIFECYCLE.md](docs/SESSION_LIFECYCLE.md) — 扫码配对与会话生命周期安全
- [docs/REMOTE_INPUT_MIGRATION.md](docs/REMOTE_INPUT_MIGRATION.md) & [docs/FORMAL_PROCESS_RESTORATION.md](docs/FORMAL_PROCESS_RESTORATION.md) — 遥控交互与进程恢复验收

</details>

---

## 致谢与免责声明

- **致谢**：本项目在功能与交互思路上致敬开源项目 [mytv-android/myDV](https://github.com/mytv-android/myDV)，在此基础上以现代 Kotlin / Compose / Media3 栈重新设计与深度优化。
- **免责声明**：本项目仅面向个人学习、Android TV 开发与多媒体播放技术研究，与抖音及字节跳动官方无任何关联。请自觉遵守相关平台服务协议与当地法律法规，勿用于任何商业或违规用途。

---

<div align="center">
  <sub>如果「抖映」让你的电视或投影仪用起来更爽了，欢迎点一颗 ⭐ <b>Star</b> 支持一下！</sub>
</div>
