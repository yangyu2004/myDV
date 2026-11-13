# Project: myDV 投影仪端稳定性修复与解码器策略升级

## Architecture
- **UI / Presentation Layer (`app`)**:
  - Compose TV + Android Views
  - `BrowserViewModel`: 管理页面状态、会话与交互同步（点赞、收藏、历史等）
  - `MediaPlaybackScreen`: 播放器调度、ExoPlayer 构建与渲染器定制、首帧看门狗与降级状态机
  - `WebQrLoginDialog`: 抖音网页扫码登录弹窗与内核容灾
  - `PlaybackSettingsDialog`: 播放设置交互（清晰度、倍速、解码策略）
- **Core Domain & Network Layer (`core`)**:
  - `VideoModels`: 视频流领域模型（`VideoMedia`, `BitRate`，支持 HEVC 与 H.264 双流）
  - `DecoderStrategy`: 解码策略枚举（智能选择、硬解优先、软解优先、强制 H.264、强制 HEVC）
  - `PlaybackUrlSelector`: 根据画质和解码策略挑选候选流 URL
  - `DouyinRequestFactory` & `RequestSigner`: 签名生成与统一请求构造
  - `SessionRepository`: 会话与加密 Cookie 存储管理
- **System & Device Adaptation (`app/playback` & `core`)**:
  - `DeviceMemoryPolicy`: 根据 `isLowRamDevice()`、`totalMem`、`memoryClass` 动态分级内存与磁盘缓存
  - `DecoderCapabilityChecker`: 动态查询 `MediaCodecList` 校验硬件 HEVC 能力
  - `MediaCache`: 自适应容量的 Media3 `SimpleCache` 数据源
  - `VideoPreloader`: 自适应并发与预加载容量的视频预加载器

## Feature Inventory
| # | Feature | Description | Milestone | Source |
|---|---------|-------------|-----------|--------|
| 1 | 写接口异常重试与防掉登 | `launchInteractionSync` 增加有界指数退避重试，写接口返回 8 时严禁直接清除会话，仅提示操作失败 | M1 | Survey R1 |
| 2 | 会话注销读接口复核 | 仅当读接口（`profile/self`）明确返回凭据失效时才允许执行 `handleLoginExpired` 和 `sessions.signOut()` | M1 | Survey R1 |
| 3 | POST 签名与参数校验对齐 | 校验并统一 `DouyinRequestFactory` POST 与 GET 的设备/指纹参数传递与一致性 | M1 | Survey R1 |
| 4 | WebView 旧内核加固 | 为 `WebQrLoginDialog` 补充 `WebChromeClient`、`mixedContentMode`、`databaseEnabled` 及 `globalThis` 垫片 | M2 | Survey R2 |
| 5 | 自适应内存/磁盘缓存策略 | 新建 `DeviceMemoryPolicy`，根据 `isLowRamDevice()` 及内存分档配置 MediaCache、ExoPlayer 缓冲及 Preloader | M2 | Survey R2 |
| 6 | 视频领域模型双流区分 | `VideoMedia` 与 `BitRate` 同时保留 `playAddress`（HEVC）与 `playAddressH264`（H.264） | M3 | Survey R3 |
| 7 | 解码策略与选流算法 | 增加 `DecoderStrategy` 枚举并在 `PlaybackUrlSelector` 中按策略排序 URL | M3 | Survey R3 |
| 8 | MediaCodecList 动态能力探测 | `DecoderCapabilityChecker` 动态查询硬件 HEVC 支持情况，识别低配海思芯片规格上限 | M3 | Survey R3 |
| 9 | 软解优先配置与 MediaCodecSelector | 构建 ExoPlayer 时按策略注入 `MediaCodecSelector.PREFER_SOFTWARE` 或 `DEFAULT` | M3 | Survey R3 |
| 10 | 解码异常即时降级与 Toast 提示 | 捕获解码 `PlaybackException` 自动退回 H.264/软解并 Toast 告知用户 | M3 | Survey R3 |
| 11 | 8秒首帧超时看门狗降级 | 8 秒未收到 `onRenderedFirstFrame` 触发流/解码器自动降级与 Toast 提示 | M3 | Survey R3 |
| 12 | 解码策略设置项 UI 与持久化 | 在 `PlaybackSettingsDialog` 提供 5 档解码策略选择并持久化 | M3 | Survey R3 |
| 13 | 参数化构建 (versionCode=243) | 使用 JDK 17 及本地 debug.keystore 成功打包 release APK | M4 | Survey R4 |
| 14 | ADB 隔离与保留数据覆盖升级 | 严格使用 `adb -s 192.168.101.7:5555 install -r` 覆盖安装，保留已登录会话 | M4 | Survey R4 |
| 15 | ADB 遥控按键自动化验证 | 模拟点赞、收藏、切视频、扫码页与播放全功能验证，无崩溃及异常掉登录 | M4 | Survey R4 |

## Milestones
| # | Name | Scope | Dependencies | Status |
|---|------|-------|-------------|--------|
| 1 | 点赞收藏与会话治理防掉登 (M1) | 修复 `launchInteractionSync`，加入读接口复核，优化 POST 签名 | none | DONE |
| 2 | WebView 兼容与自适应缓存 (M2) | `WebQrLoginDialog` 配置加固，`DeviceMemoryPolicy` 自适应缓存重构 | none | IN_PROGRESS |
| 3 | 解码器策略升级与失败兜底 (M3) | 双流模型、`PlaybackUrlSelector`、`DecoderCapabilityChecker`、ExoPlayer 构建与 8s 看门狗降级、设置 UI | M1, M2 | PLANNED |
| 4 | 构建部署与 ADB 实机验证 (M4) | versionCode 243 构建、覆盖安装、ADB 遥控自动化操作与全场景验证 | M3 | PLANNED |

## Interface Contracts
### `core/domain/playback/DecoderStrategy.kt`
- `enum class DecoderStrategy(val label: String, val description: String)`:
  - `SMART`, `HARDWARE_FIRST`, `SOFTWARE_FIRST`, `FORCE_H264`, `FORCE_HEVC`

### `core/domain/model/VideoModels.kt` ↔ `PlaybackUrlSelector.kt`
- `BitRate(gearName: String?, playAddress: PlayAddress?, playAddressH264: PlayAddress?)`
- `VideoMedia(bitRates: List<BitRate>, playAddress: PlayAddress?, playAddressH264: PlayAddress?, ...)`
- `PlaybackUrlSelector.selectPlaybackUrls(item: VideoItem, quality: VideoQuality, strategy: DecoderStrategy): List<String>`

### `app/playback/DeviceMemoryPolicy.kt` ↔ `MediaCache` / `PlaybackBufferPolicy` / `VideoPreloader`
- `DeviceMemoryPolicy.resolveMediaCacheDiskBytes(context: Context): Long` (低配 64MB, 中配 128MB, 高配 256MB)
- `DeviceMemoryPolicy.resolveTargetBufferBytes(context: Context): Int` (低配 8MB, 中配 24MB, 高配 32MB)
- `DeviceMemoryPolicy.resolveBufferDurationsMs(context: Context): Pair<Int, Int>` (低配 min 4s max 12s, 默认 8s/24s)
- `DeviceMemoryPolicy.resolvePreloadConfig(context: Context): Pair<Int, Long>` (低配 1线程 1MB, 默认 2线程 2MB)

### `BrowserViewModel.kt` ↔ `SessionRepository.kt` & `VideoRepository.kt`
- 在写接口遇到 8/`LoginRequired` 时：先异步调用 `repository.fetchCurrentUser(session.cookie)`。若成功则说明会话有效，仅更新 UI 提示失败；仅当读接口明确返回 `LoginRequired` 时才调用 `handleLoginExpired(session)`。

## Code Layout
- `app/src/main/kotlin/com/github/mytv/dv/feature/browser/BrowserViewModel.kt`: 交互同步与会话失效逻辑
- `core/src/main/kotlin/com/github/mytv/dv/network/DouyinRequestFactory.kt`: 请求构建与签名
- `app/src/main/kotlin/com/github/mytv/dv/feature/auth/WebQrLoginDialog.kt`: WebView 设置与兼容兜底
- `app/src/main/kotlin/com/github/mytv/dv/playback/DeviceMemoryPolicy.kt`: 设备内存与缓存自适应策略
- `app/src/main/kotlin/com/github/mytv/dv/playback/MediaCache.kt`: 磁盘缓存
- `app/src/main/kotlin/com/github/mytv/dv/playback/VideoPreloader.kt`: 预加载器
- `app/src/main/kotlin/com/github/mytv/dv/feature/player/PlaybackBufferPolicy.kt`: 内存缓冲策略
- `core/src/main/kotlin/com/github/mytv/dv/domain/model/VideoModels.kt`: 视频领域模型
- `core/src/main/kotlin/com/github/mytv/dv/domain/playback/DecoderStrategy.kt`: 解码策略
- `core/src/main/kotlin/com/github/mytv/dv/domain/playback/PlaybackUrlSelector.kt`: 选流算法
- `core/src/main/kotlin/com/github/mytv/dv/network/dto/ApiResponseDecoder.kt`: DTO 解码与双流保留
- `app/src/main/kotlin/com/github/mytv/dv/playback/DecoderCapabilityChecker.kt`: 硬件解码能力检查器
- `app/src/main/kotlin/com/github/mytv/dv/feature/player/MediaPlaybackScreen.kt`: 播放器调度、RenderersFactory、看门狗降级
- `app/src/main/kotlin/com/github/mytv/dv/feature/settings/PlaybackSettings.kt`: 解码策略设置数据结构
- `app/src/main/kotlin/com/github/mytv/dv/feature/settings/PlaybackSettingsDialog.kt`: 解码策略设置 UI
