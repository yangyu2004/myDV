# 弹幕迁移契约与验收

范围：点播视频的滚动文字弹幕，不把直播聊天当作同一接口。当前实现以 c522ecf 主线 smali 为接口和设置依据，JADX 仅辅助阅读。

## 原版依据

- `o5/a0.n`：GET `/aweme/v1/web/danmaku/get_v2/`，item_id/group_id 均为视频 ID；start_time/end_time/duration 使用毫秒；authentication_token 随请求签名；Referer 为视频页。
- `n5/w3`：先取 Aweme.authentication_token，回退 Video.authentication_token；均为空时补查视频详情。
- `n5/b4`：按 `position / 60000 * 60000` 分段请求，末段限制在视频总时长。
- `DanmakuItem$$serializer`：danmaku_id/text/offset_time/status/is_ad；`n5/g` 仅排入 status=1 且非广告的评论。
- `n5/b` 与 `n5/g`：16sp 基准字号，30dp 行距，约 8 秒横穿屏幕，速度倍率调整穿越时间，同一轨道前一条离场后才排下一条。
- `q5/a`：显示区域 10/25/50/75/100%；`q5/b`：字号倍率 0.5/0.75/1/1.25/1.5；`q5/c`：不透明度 0/25/50/75/100%；`q5/d`：速度 0.5/1/1.5。`q5/p` 默认启用、区域与不透明度 100%、中等字号、正常速度。

## 重建结构

- `DanmakuAccessToken` 在内存保存视频级令牌，模型字符串输出只显示 REDACTED，不持久化到偏好或日志。
- `DouyinApiClient.fetchDanmaku`、`DanmakuResponseDto`、`ApiResponseDecoder.decodeDanmaku` 将协议映射为 `DanmakuComment`。
- `DanmakuPlaybackSession` 每个视频/账号独立，补查令牌、串行去重、缓存最多三个分钟窗口；前一个窗口参与绘制，支持跨段与回拖；失败/取消不标记成功，允许重试。
- `DanmakuTimeline` 是按媒体时间计算的纯 Kotlin 排轨和位置逻辑。使用测量文字宽度；同轨不重叠，拥挤时跳过评论。
- `PlayerDanmakuOverlay` 从 Media3 Player 读取时间，STARTED 生命周期外停止采样并取消加载；窗口改变时取消旧窗口任务。Compose Canvas 不抢遥控器焦点，错误时提供独立重试按钮。
- `DanmakuSettingsSection` 提供五类设置，使用现有设置草稿确认保存，`PlaybackSettingsStore` 持久化；菜单打开设置前关闭菜单，避免两个对话框叠加。

## 实现选择与限制

每个窗口最多保留 2000 条正常文字弹幕，单条最多 500 字，过滤控制字符；这是重建版的资源边界，旧版相同上限未经确认。时间偏移与绘制直接跟随媒体时钟，冻结时钟可停在原位，回拖可重现，不依赖额外墙钟计时器。缓存持有上一窗口，当前窗口请求失败时已经到达的数据仍可继续显示。

GitHub 只读组件调查（2026-11-10）：bytedance/DanmakuRenderEngine 是 Apache-2.0，已归档、最近推送 2022-08-31；KwaiAppTeam/AkDanmaku 未归档但最近推送 2021-12-30，API 的 license 标识为 NOASSERTION，未判定其许可证兼容。两者具有弹幕能力但未提供足够的当前维护证据；引入会增加渲染引擎和分发依赖。此阶段沿用现有 Compose/Android Canvas 实现旧版简单文字行为，没有下载或安装这些库，也没有声称完成其安全审计。高密度、图片弹幕需求出现时应重新评估。

## 验证边界

JVM 测试覆盖真实请求构造/合成服务响应、两级令牌映射、隐藏/广告过滤、缺令牌补查、分钟边界、失败/取消重试、有界缓存、排轨防重叠和媒体时间倒退。

原有 Android 测试覆盖 Canvas 实际像素显示/到期/回拖/关闭/透明、五类设置保存与跨实例恢复，以及通过合成 Player 验证时间采样和后台/前台生命周期。

新增 `DanmakuPlaybackAndroidTest` 直接使用生产 MediaPlaybackScreen、真实 ExoPlayer、VideoRepository、弹幕请求/解码器和回环 HTTP 服务。五项测试覆盖：

1. H.264 实际解码后暂停在 4 秒，屏幕文字像素在墙钟推进后保持不变；跳到 9 秒文字到期，回到 4 秒恢复同一像素位置；2 倍速播放时文字随媒体时间向左移动。
2. 130 秒自制视频跳到 64 秒加载第二分钟，回拖复用窗口；后台 seek 到 124 秒不会发起第三分钟请求，回前台才请求，原手动暂停状态保持。
3. 第一条视频的弹幕请求无响应时切到第二条，OkHttp 观察到旧请求被取消；新视频正常显示弹幕。关闭弹幕后视频继续播放，重新启用复用成功窗口。
4. 弹幕 HTTP 503 显示重试入口，成功重试后恢复绘制，播放器仍停在 4 秒且不自动继续播放。
5. 暂时阻塞 HLS 的第三个媒体分片，直到 ExoPlayer 真正进入 BUFFERING；新增 UI 帧不使文字继续漂移，放行分片后视频和文字恢复推进。

动画测试使用手动推进的 Compose 帧时钟，Media3 解码与网络运行仍使用真实时间。原始自动时钟会使 Espresso 等待持续动画的空闲而超时，已修正测试调度；后台恢复分支也必须推进 UI 帧才能采样新的媒体位置。未将这些测试调度错误报告为产品缺陷。

像素断言测量 Compose 层的白色文字，Media3 原生控制条在测试中隐藏，避免误判。Compose captureToImage 不包含独立 SurfaceView 的视频内容，因此另用 UiAutomation 系统合成截图确认黄色方块视频与弹幕同时可见，并检查截图。初始纯黑底截图只证明叠层，不作为合成画面证据。

媒体来自自制方块动画：`danmaku-long-fixture.mp4` 为 130 秒 H.264，HLS 来自现有 streams/ 测试素材。弹幕文本与 Cookie 都是合成数据，签名器在该测试中使用固定值；不证明真实服务接受签名或账号。

专项证据：`danmaku-media-complete-tests.log`（5 项通过，28.187 秒）。最终全套：`danmaku-preload-final-all-tests.log`（55 项 Android 通过，127.833 秒）；另有 79 项 core、13 项 ViewModel 通过，共 147 项，Lint 0 错误、22 警告。

仍待：真实账号弹幕接口接受性、真实服务令牌失效识别与自动续期、真实电视完整焦点、高密度性能以及多种设备/编码的组合验收。视频与弹幕同步已有上述实际解码证据，不等于这些剩余条件已验收。

后续已实现用户显式重试时重新获取同一视频的令牌，保留成功窗口并限制失败后重复请求；见 DANMAKU_TOKEN_RETRY.md。没有猜测服务端过期错误码，线上令牌刷新接受性仍未验证。

弹幕按时间索引查询并直接绘制，4,000 条双窗口输入的暂停、回拖及两倍速已有合成实播验收；查询测量不代表整体帧率，见 `DANMAKU_DENSITY_VERIFICATION.md`。
