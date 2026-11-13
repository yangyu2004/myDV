# MPEG-TS HLS 预载与离线实播

## 素材与复现

从既有、自产的 12 秒 av-sync.mp4（H.264 + AAC 48 kHz 双声道）使用 FFmpeg 8.1.2 流复制，生成六个 2 秒 TS 分片与 VOD 清单。新增 tools/generate-ts-fixtures.py，目标目录必须不存在，不覆盖已有素材；FFmpeg 仅用于重新生成测试资源，不是应用依赖。

清单加分片共 83,065 字节，分片大小均为 188 字节整数倍，每个包起始同步字节为 0x47；ffprobe 确认 MPEG-TS 容器、H.264 与 AAC。生成保留原音视频编码，没有下载第三方媒体。

## 验收路径

StreamPlaybackAndroidTest.mpegTsHlsDecodesAudioVideoAfterPreloadAndCacheReopenOffline 使用生产 VideoPreloader、HlsPreloadTask、MediaCache 与 MediaPlaybackScreen。循环等待全部预载任务结束，逐个核对清单及六个分片缓存字节数等于素材长度，总大小不超过生产 2 MiB 上限。

随后关闭 MockWebServer 并关闭/重新打开磁盘缓存，再首次创建播放器。Media3 的音频、视频解码计数均大于零；暂停与跳到 4 秒、恢复、跳到 7 秒并以 2 倍速继续、结束只通知一次下一条全部通过。服务器已关闭，播放完成没有新增服务端请求。此处成功不是只检查缓存非空或播放器 READY。

## 证据和限制

新专项首次通过（9.16 秒），与既有 fMP4 HLS 离线双轨场景一起运行，两项通过（17.81 秒）。测试 APK 构建 8 秒，Lint 15 秒通过，0 错误、23 原有警告。日志：mpegts-first-tests.log、mpegts-dual-container-tests.log、mpegts-build.log、mpegts-lint.log。

TS 视频时间戳相对于播放时钟，三个阶段每阶段至少 24 帧，95 分位偏差约 17.9、22.9、50.2 毫秒，最大约 56.9 毫秒；原始数据 mpegts-timing.txt。模拟器关闭宿主音频输出，该数据不代表物理音画同步、长期漂移或真实 CDN。

生产 src/main 源码与上一接受快照逐字节一致；本轮增加可复现素材和缺失的验收，不是新增解码器或修复已知 TS 产品故障。样本仅覆盖连续时间戳、固定单码率、非加密 TS VOD。跨变体自适应、时间戳跳变/绕回、广播流与线上 CDN 仍不在该证据范围内；其他媒体测试本轮未全量重跑。
