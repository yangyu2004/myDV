# 播放器与缓存运行时验收

环境：独立 Android TV 34 模拟器、Media3 1.6.1、本地回环 HTTP 服务、自制 H.264 方块动画和 PCM 测试音。没有使用真实账号、线上媒体或原电视。

## HLS、FLV、音频与直播刷新

`StreamPlaybackAndroidTest` 使用生产 `MediaPlaybackScreen`、真实 ExoPlayer 与本地 HTTP：

- HLS fMP4：请求初始化文件和多个分片，真解码后暂停跳到 8 秒；关闭服务、重建播放器后仍可从共享缓存重播。
- HLS 直播：去掉 ENDLIST 后识别为直播时间轴；左右键不会产生延迟 seek。滑动窗口每次刷新向前移动一个分片，确认同一清单 URL 被重新请求，并加载 segment-3。
- FLV：将同一 H.264 动画重新封装，确认生产播放器渲染超过 12 帧且时间推进超过 1 秒。这个 FLV 样本没有音轨。
- PCM 音频：4 秒单声道 WAV，验证选中音轨、16 kHz 参数、音频 renderer 输出计数以及暂停/跳转/继续。模拟器使用 `-no-audio`，因此不证明实体扬声器听感、音量或音画同步，也不证明 AAC 解码。
- 切换直播模式会释放旧播放器、更新原生 PlayerView 绑定，并在新播放器应用倍速。预载器按自己的生命周期释放，不随播放器重建被提前关闭；切换后新 URL 仍能生成缓存。

新测试复现了生产缺陷：直播与点播共用 CacheDataSource 时，直播清单被当成不可变文件缓存，后续刷新重复读旧窗口，最终触发 `PlaylistStuckException`。修复后直播使用相同请求头/超时的直接 HTTP 数据源，点播继续使用磁盘缓存。选择绕过整个直播缓存，避免依赖 `.m3u8` 后缀猜测；代价是直播分片不复用磁盘缓存。

最初的滑动夹具一次删除全部三个旧分片，修复缓存后暴露 `BehindLiveWindowException`；已调整为相邻窗口保留重叠，每次只前移一个分片。后续另用跳过下一分片的夹具复现了窗口错误，现已实现有次数上限的默认直播位置恢复，见 LIVE_RECOVERY_AND_CACHE.md。

初始缓存缺陷证据：`live-refresh-before-fix.log`。最终六项专项证据：`stream-mode-group-diagnostic.log`，6 项通过。

复查还调整了资源所有权：预载器只在自己的 DisposableEffect 销毁时关闭，播放器模式切换不关闭共享预载器。加强后的测试以两个 URL 的实际缓存字节验证预载，不能假定每次预载只有一个 Range 请求。

模式切换组合断言的偶发超时已在后续回归中定位：视频解码和原生绑定正常（220 帧），新预载下载后却没有缓存。取消旧预载时，它可能尚未释放缓存 span；默认 CacheDataSource 遇到被占用的 span 会绕过缓存，导致新的预载完成但 0 字节写入。`preload-lock-before-fix.log` 用独立测试稳定复现预期 65536 字节、实际 0 字节。

修复只作用于后台 VideoPreloader：其 CacheDataSource 增加 FLAG_BLOCK_ON_CACHE，等待旧 writer 释放后继续写入。前台点播仍可以绕过占用缓存，不因后台写锁强制阻塞。等待是后台线程行为，主动取消会中断等待，失败统计不计主动取消。等待旧网络读取释放锁仍受原 10 秒读取超时限制。保留原始模式切换失败日志，而非简单把复测通过当作修复证据。

## 原有播放与预载行为

`MediaPlaybackAndroidTest` 使用生产 `MediaPlaybackScreen` 与真实 ExoPlayer，读取真实解码器的 renderedOutputBufferCount，确认帧已渲染。覆盖：

- HTTP 加载和真实视频解码；暂停后跳转至 4 秒。
- 手动暂停后切后台再回来保持暂停；原本播放时切后台暂停、返回前台恢复；1.5 倍参数与时间推进；离开页面后 isReleased。
- 同一个视频切换 URL（清晰度切换）保留位置与暂停意图。
- 服务器关闭后，销毁第一个播放器、创建第二个播放器，依靠同一缓存目录重播，仍有渲染帧且无新增网络请求。
- 使用 Android Instrumentation 发送实际 MENU/DPAD_DOWN：菜单打开前切视频、菜单内方向键不触发切视频、菜单关闭并取得窗口焦点后方向键恢复。测试显式等待窗口交还焦点，不用固定延迟掩盖时序。

`MediaPreloaderAndroidTest` 使用真实 CacheWriter 与 HTTP 数据源，覆盖：

- 32 KiB 短文件预载完整且重复 URL 去重；关闭服务器后从共享 CacheDataSource 逐字节读取原数据。
- 3 MiB 响应最多缓存前 2 MiB，Range 为 bytes=0-2097151；忽略 HLS manifest 和非 HTTP(S) URL。
- 慢速响应中取消后工作线程退出，不计为网络失败。
- 真实 HTTP 503 计为失败，关闭预载器后不再接受新任务。
- 旧预载仍持有写锁时替换同 URL 的预载，完整内容最终进入缓存；避免“下载完成但 0 缓存”。
- 其他读取者占用缓存 span 时，预载可取消等待；释放 span 后重新预载成功，主动取消不计网络失败。

## 修复

1. 原先清晰度切换无条件设置自动播放；现在同一 mediaId 保留 playWhenReady 与位置。
2. 原先只在 Compose 父容器拦截方向键，Media3 原生 PlayerView 会消费方向键；现在 `RemotePlayerView` 在原生分发入口接管菜单及上下切视频，其他键交给 Media3。菜单关闭后请求恢复原生焦点。
3. 原先 IOException 一律算下载失败，含主动取消；现在为每个 PendingPreload 持有原子取消标记，仅统计非主动取消的 IO 错误。preload/cancel/close 同步管理，close 后不启动新任务。
4. `MediaCache` 可以显式关闭，释放 SimpleCache 与数据库；可指定独立缓存目录，提供只读缓存大小以支持资源验收。生产仍由 Application 持有单个实例。

## 测试资源与依赖

- `app/src/androidTest/assets/playback-fixture.mp4` 为本地生成的移动黄色方块，无第三方素材。
- `tools/generate-playback-fixture.swift` 使用 macOS AVFoundation 生成视频。Homebrew ffmpeg 当前缺 x265 动态库，因此未使用，也未修改系统安装。
- `tools/generate-stream-fixtures.swift` 使用 AVAssetReader/Writer 将自制视频封装为 HLS fMP4/FLV，并生成 PCM WAV。生成器当前可正常运行，拒绝覆盖已有目录；素材与来源说明放在 `app/src/androidTest/assets/streams/` 和 assets/README.md。
- 复用仅 Android 测试使用的 MockWebServer 4.12.0，与现有 JVM 测试版本一致；没有新增运行时依赖。
- Debug 专用网络安全配置仅允许 localhost/127.0.0.1 明文，基础配置仍禁用其他明文域。已解析 release 合并 Manifest，确认其中没有 networkSecurityConfig 或 usesCleartextTraffic 覆盖。此检查不是 release APK 完整验收。
- 只读核对了官方 androidx/media 1.6.1 CacheWriter、PlayerView 源码。项目 Apache-2.0、未归档，继续复用已安装 Media3，没有替换播放器栈。

## 验收结果与剩余范围

2026-11-10：83 core JVM + 17 app ViewModel + 61 Android 测试通过，共 161 项。调试 APK/测试 APK 构建成功，Lint 零错误、22 条警告。最新证据：live-cache-final-build.log、live-cache-final-all-tests.log（61 项，135.101 秒）；本轮新增直播/HTTP 恢复测试 4 项、真实容量缓存淘汰测试 1 项。

未覆盖：真实抖音 CDN/账号/直播、HLS MPEG-TS/加密流/变体切换、AAC 与音画同步、HLS 分片预载、弱网无响应时取消的最坏延迟与通用重连、长期缓存压力、长视频与大量弹幕性能。真实解码过程中的弹幕同步已有新增专项验收，见 DANMAKU_MIGRATION.md。列表返回焦点与遥控器跳转已有单独验收记录，见 NAVIGATION_RUNTIME_VERIFICATION.md。预载取消依赖读操作退出，当前 HTTP 读取超时为 10 秒；不能宣称所有网络阻塞都立即结束。

后续直播窗口恢复、暂停意图、连续失败上限、手动重试以及真实 200 MiB 缓存淘汰验收见 LIVE_RECOVERY_AND_CACHE.md。

后续已实现 .m3u8 点播清单的分片感知预载，主清单/默认音轨、重定向、初始化分片、字节范围及 AES-128 完整密钥缓存共用每条 2 MiB 预算；普通与加密样本已完成仅预载后的离线首次解码。直播和 DRM 不预载，无后缀 HLS 与真实 CDN 仍待验，见 `HLS_PRELOADING.md`。

后续新增 AAC 48 kHz 双声道 + H.264 双轨 MP4/HLS 合成素材；暂停、跨位置跳转、2 倍速、正常结束和视频 PTS/播放时钟偏差已有专项验证，HLS 覆盖预载后离线首次双轨解码。实体音画同步仍待验，见 `AUDIO_VIDEO_VERIFICATION.md`。

后续已接入无后缀 HLS 的共享类型探测（响应 Content-Type、重定向后缀或最多 1 KiB 清单前缀），同时用于预载和实际播放；预载字节计入 2 MiB 预算，类型提示随缓存持久化，详情与验证边界见 `EXTENSIONLESS_HLS.md`。

后续 MPEG-TS HLS（H.264/AAC）已完成生产预载→关闭服务器→重开磁盘缓存→首次双轨解码/跳转/2 倍速验收；范围及证据见 `MPEG_TS_VERIFICATION.md`。不代表所有 TS/自适应流或实体音画同步均已验收。
