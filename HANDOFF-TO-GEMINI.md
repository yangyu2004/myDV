# myDV Kotlin 重写工程 — 交接给 Gemini 的说明

## 这是什么

myTV-android/myDV（抖音 TV 版，闭源只发 APK）的第三方 Kotlin 全量重写魔改工程。包名 `com.github.mytv.dv.v2`，双模块 Gradle 工程（`app` = UI/播放器/配对， `core` = API 客户端/数据/领域模型）。**这是现役主线**——`~/.gemini/antigravity/scratch/myDV/` 那个 smali/apktool 老工程已废弃，不要碰。

## 怎么构建（macOS）

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home   # 必须 JDK 17！brew 的 openjdk 27 Gradle 8.11.1 跑不起来
./gradlew :app:assembleRelease -Pmydv.versionCode=243 -Pmydv.versionName=2.4.3
# 产物：app/build/outputs/apk/release/app-release.apk
# 签名：debug keystore（CN=Android Debug），覆盖升级只需 versionCode 递增
./gradlew :app:testDebugUnitTest :core:test    # 单测（core 是 JVM 模块，用 :core:test）
```

坑：后台管道 `./gradlew ... | tail` 会吞失败码（找不到 Java 时管道仍返回 0），跑完务必看输出确认 BUILD SUCCESSFUL。

## 当前状态（v2.4.2 / versionCode 242，已装机实测）

已修批次：
1. **HEVC 黑屏（最重要）**：用户 Cookie 带 `hevc_supported=true` → 抖音下发 H.265 流 → 酷开 C10（海思 Hi3751V350）硬解/软解都报 `NoSupport [hvc1.1.6.L186]` → 黑屏。修法：`VideoMediaDto`/`BitRateDto` 新增 `play_addr_h264` 字段，解码层 `preferUrls()` 优先取 H.264 流（`core/.../dto/ApiResponseDecoder.kt`）。有单测锁定。
2. **刷视频卡顿**：起播缓冲 350ms 太激进 → rebuffer 抖动。改为起播 700ms / 断后续播 2000ms，并新增 `app/.../player/PlaybackBufferPolicy.kt` 按 `ActivityManager.memoryClass` 给 `DefaultLoadControl.setTargetBufferBytes()` 封顶（≤192MB 堆=16MB、≤384MB=32MB、高配不封顶）。
3. **图片缓存按机型分级**：`MyDvApplication.ImageCacheBudget` —— 低档（2G 内存投影这档）内存 10%+磁盘 64MB，中档 15%+96MB，高配 25%+128MB。
4. **网页扫码登录白屏**：老 WebView（Chrome 66）渲染不动 sso.douyin.com 的重 SPA。`isLegacyWebView` 改为版本号解析不到也视为旧内核；onPageFinished 后注入 JS 探针（数 img/canvas/svg+文本长度）发现空页自动出兼容横幅；15s 看门狗；Cookie 清理回调强制 post 主线程。官方取码 API 已被 bd-ticket-guard 封死（实测），WebView 取码无路，横幅引导走局域网配对。
5. 局域网配对（`core/.../auth/pairing/CookiePairingServer.kt`，ktor）：POST /api/submit，校验 Host/Origin/64hex token。

关键文件地图：
- 播放：`app/.../feature/player/MediaPlaybackScreen.kt`（ExoPlayer 装配）、`VideoPlayerScreen.kt`（选 URL/预加载）、`RemotePlayerView.kt`（TV 键控）、`PlaybackBufferPolicy.kt`
- 选流：`core/.../domain/playback/PlaybackUrlSelector.kt`（质量档位+CDN 优先级）、`core/.../network/dto/ApiResponseDecoder.kt`（H.264 优先）
- 缓存/预加载：`app/.../playback/MediaCache.kt`（SimpleCache 200MB LRU）、`VideoPreloader.kt`（每条 2MB、双线程）、`MediaTypeResolver.kt`
- 设置：`app/.../feature/settings/PlaybackSettings.kt`（quality/speed/preloadCount/danmaku）
- 弹幕：`app/.../feature/player/DanmakuOverlay.kt`

## 请你（Gemini）加的功能：解码策略智能选择

在 **播放设置**（`PlaybackSettingsDialog` + `PlaybackSettings`）加「解码策略」选项：

1. **智能选择（默认）**：优先硬解；流是 HEVC 且设备 `MediaCodecList` 报告不支持该 profile/level 时，自动改用 H.264 地址（`play_addr_h264`，已解析进 domain）。注意现在的 H.264 优先是「无条件」的，请改成按运行时解码能力决策：支持 HEVC 的设备优先 HEVC（省带宽），不支持的才退 H.264。
2. **硬解优先 / 软解优先**：ExoPlayer 自定义 `MediaCodecSelector`。硬解=`OMX.*`/`c2.*` hardware 解码器优先；软解优先需要考虑引入 media3 FFmpeg extension（`androidx.media3:media3-decoder-ffmpeg`，带原生 so，注意 APK 体积 + 老设备 ABI：armeabi-v7a 必须保留）——如果引入代价大，软解选项可以先只对「软解可处理的场景」生效并在 UI 标注。
3. **强制 H.264 / 强制 HEVC**：强制 H.264 = 复用现有 `preferUrls` 逻辑；强制 HEVC = 忽略 H.264 回退（设备不支持时给明确错误提示，别静默黑屏）。
4. 解码失败要有兜底：HEVC 黑屏的教训是 `NoSupport` 只打 warning、ExoPlayer 照样硬跑然后黑屏。请在 player error/首帧超时（比如 8s 无首帧）时自动降级重试（HEVC→H.264→软解），并弹一次 toast 说明。
5. 弹幕开关与解码策略无关，别动。

其他约束：
- minSdk 23，targetSdk 35，Compose TV，遥控器 DPAD 交互
- 保持现有单测风格（kotlin.test，AAA），新增逻辑补测试；改完 `./gradlew :app:testDebugUnitTest :core:test` 全绿
- 单函数 <50 行、文件 <800 行、不许 `!!`、不可变优先
- versionCode 用 243、versionName 2.4.3 出包
