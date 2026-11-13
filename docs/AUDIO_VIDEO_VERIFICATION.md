# AAC 与 H.264 双轨播放验收

## 范围与素材

本轮验收生产 MediaPlaybackScreen/Media3、共享缓存及 HLS 预载，未改变生产播放器代码。此前只有 H.264 无声视频与单独 PCM 音频，不能据此确认 AAC 双轨播放。

新增 tools/generate-av-fixtures.swift，使用 macOS AVFoundation 生成无第三方内容的 12 秒素材：320×180、24 fps H.264 视频和 48 kHz 双声道 AAC 音频。每秒开始的两帧闪白，同一 2/24 秒窗口生成低音量 880 Hz 短音；两条源轨的时间范围均为 0–12 秒。AAC 可能包含编码填充；HLS 使用每片正的最大轨道时长，并保留音频尾片，标记零时长片不进入清单。

同时生成 MP4 和带音轨 fMP4 HLS（7 片）。生成器要求新输出目录，不覆盖现有文件；使用同一时间基准明确设置视频 PTS 和 PCM 采样 PTS。不是下载的媒体，不涉及真实账号、版权内容或线上接口。

本机 FFmpeg 因 x265 动态库缺失未启动，未安装或修改系统软件；采用已有 AVFoundation 路径。初次 AAC 编码在沙箱内注册失败，放行本地系统编码服务后 MP4 成功。HLS 最初双轨 passthrough 失败，AVFoundation 明确返回 -11875：自动 AppleHLS 分片不支持同时透传两轨。按接口约束改为双轨重新编码后生成成功，记录见 av-fixtures-validated.log。没有通过跳过音轨或用 PCM 替代 AAC 绕过验收。

## 测试方法

StreamPlaybackAndroidTest 新增两项使用生产组件的测试：

- MP4 通过回环 HTTP 首次播放。
- HLS 只运行预载后关闭服务器，再首次创建播放器；音视频均从共享缓存解码，后续请求数不增长。

两项均验证 AAC MIME、48 kHz、双声道、H.264 MIME、双解码器实际输出计数；暂停并跳到 4 秒后保持位置，恢复播放；再暂停跳到 7 秒并设 2 倍速，保持暂停意图后继续；最终达到 ENDED 且业务下一条回调恰好一次。

时序检查使用当前 Media3 1.6.1 的 VideoFrameMetadataListener：视频 PTS 与 releaseTimeNs（System.nanoTime 基准）由播放线程发出，将主线程 currentPosition 按同一 releaseTime 和当前 speed 投影后计算绝对偏差。已读官方 VideoFrameMetadataListener 和 MediaCodecVideoRenderer 源码，确认回调扣除了流偏移。既有 Apache-2.0 Media3 组件仍在维护，无新增运行依赖。

每个速度阶段至少 24 帧、覆盖至少 900 毫秒媒体时间；排除主线程读取与计划呈现时刻相距超过 100 毫秒的观测。测试上限为 95 分位 120 毫秒、单次 250 毫秒，足以捕获明显软件时序漂移；不是声学/显示器延迟标准。暂停状态另等待 400 毫秒，避免只检查一次 seek 回调。

## 专项结果

av-sync-dual-tests.log：2 项通过，17.512 秒。av-sync-focused-metrics.txt 中测得：

| 容器 | 阶段 | 帧数 | 95 分位偏差 ms | 最大偏差 ms |
|---|---|---:|---:|---:|
| MP4 | 正常 | 25 | 21.46 | 22.73 |
| MP4 | 暂停/跳转后恢复 | 25 | 21.45 | 21.97 |
| MP4 | 2 倍速 | 25 | 44.39 | 46.61 |
| HLS 离线 | 正常 | 25 | 14.91 | 15.35 |
| HLS 离线 | 暂停/跳转后恢复 | 24 | 18.48 | 18.87 |
| HLS 离线 | 2 倍速 | 25 | 43.20 | 46.42 |

数据来自特定合成素材和模拟器运行，不能作为硬件或线上视频的一般性能结论。最终全套结果另行追加。

## 未覆盖

模拟器启动参数禁用了宿主音频输出。AAC 解码和 AudioTrack 输出计数证明软件链路运行，不证明实体扬声器发声或画面闪烁与声音的物理同步。未测 HDMI/蓝牙/音频透传、电视硬解差异、真实直播、MPEG-TS、长时间漂移、断续网络下的双轨缓冲、直播窗口恢复时的音视频同步。当前 12 秒素材和三个阶段测试不能支持这些范围的完成声明。

最终全套：89 core + 28 app 状态 + 88 Android TV 34 = 205 项通过。Debug/AndroidTest 构建成功，Lint 0 错误、22 警告。证据：av-sync-final-build.log、av-sync-final-all-tests.log（Android 185.09 秒）；全套时序数据另存 av-sync-final-mp4-metrics.txt 与 av-sync-final-hls-metrics.txt。此前暂停直播偶发超时本轮未复现，本轮未修改生产代码，不称为其根因修复。
