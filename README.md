# myDV Kotlin / Compose 重建工程

目标是完整迁移 myDV 二开的功能与交互，使用可维护的 Kotlin 源码、标准 Gradle Android 工程和具名业务 API。当前处于持续迁移阶段，尚不能作为稳定版替代品。

## 工程结构

- `core/auth`：Cookie 校验、会话恢复和登录验证。
- `core/network`：具名请求、请求签名、传输错误处理、接口 DTO 与领域模型映射。
- `core/domain`：视频、用户、清晰度、分页、搜索历史和弹幕时间轴。
- `core/data`：业务 Repository 与客户端资源管理。
- `app/feature`：登录、推荐/搜索/直播、个人中心、播放器/详情、设置 Compose 页面；`app/playback` 提供 Media3 缓存和预加载，`app/auth` 提供 Android Keystore 加密存储。

这些目录位于各模块的 `src/main/kotlin/com/github/mytv/dv/` 下。

## 命名

业务类型使用 PascalCase，方法与属性使用有语义的 camelCase，常量使用 UPPER_SNAKE_CASE。例如 `VideoItem`、`UserProfile`、`fetchFavoriteVideos`、`selectPlaybackUrl`。布尔状态使用 `is/has/can/should` 前缀。

Compose 函数遵循框架 PascalCase 规范；Android override 保持框架要求的名称。服务端的 `aweme_id` 等字段只出现在 DTO 映射与请求契约中，不向页面传播混淆类名或无语义标识符。

## 构建

需要 JDK 17、Android SDK Platform 35 与 Build Tools 35.0.0。可设置 `ANDROID_HOME`，或在 `local.properties` 配置本机 SDK 路径：

```properties
sdk.dir=/your/android/sdk
```

```sh
./gradlew :core:test :app:assembleDebug :app:lintDebug
./gradlew :app:assembleDebugAndroidTest
```

Wrapper 固定 Gradle 8.11.1 并校验官方发行包 SHA-256。首次构建需要网络下载依赖。调试包输出为 `app/build/outputs/apk/debug/app-debug.apk`，独立包名 `com.github.mytv.dv.rebuild`，用于避免覆盖稳定版。

## 验收边界

本地已编译登录、推荐、搜索/热搜/建议、关注直播、个人中心五个标签、播放器/视频详情、清晰度/倍速/主题/过滤设置、搜索历史、弹幕叠层与缓存。当前 103 项 core 测试、30 项应用状态测试与 19 项正式入口/导航 Android 专项通过；另有正式入口两次真实进程结束验收通过，Debug/AndroidTest/Unsigned Release 构建及 Lint 通过（0 错误、23 警告）。此前 Android 全套 110 项属于旧检查点，本轮未全量重跑。真实接口登录、媒体播放、完整电视焦点链及剩余旧版能力仍需迁移和验收。详见 `docs/LEGACY_FEATURE_INVENTORY.md`。

Cookie 可手动输入或通过临时二维码配对从手机推送；浏览器标识补全与资料验证成功后使用 Android Keystore 加密保存。配对仅在窗口打开时启动，关闭、后台或过期后停止。未使用真实账号作为测试夹具；真实登录及持续会话令牌刷新仍待验收，见 `docs/LOGIN_MIGRATION.md`。

依据现有 smali 的接口契约和行为进行重建；JADX 仅辅助理解，不直接复制反编译的控制流。上游源码可用性调查另行记录，不将“已抽样调查”表述为“所有历史均不存在源码”。详见 `docs/MIGRATION.md`。

弹幕请求、视频令牌补查、分钟分段、滚动文字叠层和五类设置已接入，详见 `docs/DANMAKU_MIGRATION.md`。自制媒体实际解码中的暂停/回拖/倍速/缓冲和弹幕同步已通过；真实弹幕服务与令牌过期刷新尚待验收。

遥控器进度跳转、根页双返回处理与列表返回焦点细项见 `docs/NAVIGATION_RUNTIME_VERIFICATION.md`。

搜索 15 个快捷分类词和关于/手动发布检查已迁移；更新入口与独立开发包兼容性边界见 `docs/SEARCH_AND_ABOUT_MIGRATION.md`。

遥控器别名、长按确认与取消事件的范围和证据见 `docs/REMOTE_INPUT_MIGRATION.md`。

HLS fMP4、FLV H.264、PCM 音频与滑动直播清单已通过合成媒体真播放验收；修复了直播清单被点播缓存冻结的问题。直播走直接网络，点播保留缓存。真实 CDN 与物理音画同步仍待验；AAC 双轨软件时序的后续验收见 AUDIO_VIDEO_VERIFICATION.md，详见 `docs/MEDIA_RUNTIME_VERIFICATION.md`。

作者完整资料异步刷新与选择视频时的历史写入已接入，失败不阻断作品列表或播放；见 `docs/PROFILE_HISTORY_MIGRATION.md`。真实账号写入和历史列表可见性尚待验收。

直播掉出窗口后的有限自动恢复、显式重试与真实 200 MiB 缓存淘汰已通过专项测试，见 docs/LIVE_RECOVERY_AND_CACHE.md；长期弱网和磁盘异常仍待验收。

方向键短按抬起提交、长按不触发短按动作，以及菜单/切源时取消待跳转见 `docs/DIRECTION_INPUT_MIGRATION.md`。

登录/恢复/退出按最新操作提交，存储读写与清除串行；退出立即移除内存业务状态，存储失败在登录页保留清除重试。详见 docs/SESSION_LIFECYCLE.md。

弹幕错误重试会重新获取同一视频的令牌，成功窗口保留、失败后需再次明确重试；详见 docs/DANMAKU_TOKEN_RETRY.md。线上过期规则和自动续期仍未验收。

播放实例状态保存时即时读取进度和播放意图；Activity 实际重建后暂停位置及来源搜索卡片焦点已通过专项测试，见 `docs/PLAYBACK_STATE_RESTORATION.md`。测试保留同一个 ViewModel，不代表系统杀进程后的完整导航恢复已完成。

后续已接入 SavedStateHandle 保存导航标识：同账号的新 ViewModel 恢复主入口、作者来源栈、搜索与分页，失败可重试，并按账号隔离 Compose 状态。系统状态包与新 ViewModel 链路已通过集成测试，真实系统杀进程仍待验收；见 `docs/NAVIGATION_STATE_RESTORATION.md`。

后续已实现 .m3u8 点播清单的分片感知预载，主清单/默认音轨、重定向、初始化分片、字节范围及 AES-128 完整密钥缓存共用每条 2 MiB 预算；普通与加密样本已完成仅预载后的离线首次解码。直播和 DRM 不预载；无后缀支持见后续 EXTENSIONLESS_HLS.md，真实 CDN 仍待验，见 `docs/HLS_PRELOADING.md`。

后续新增 AAC 48 kHz 双声道 + H.264 双轨 MP4/HLS 合成素材；暂停、跨位置跳转、2 倍速、正常结束和视频 PTS/播放时钟偏差已有专项验证，HLS 覆盖预载后离线首次双轨解码。实体音画同步仍待验，见 `docs/AUDIO_VIDEO_VERIFICATION.md`。

弹幕按时间索引查询并直接绘制，4,000 条双窗口输入的暂停、回拖及两倍速已有合成实播验收；查询测量不代表整体帧率，见 `docs/DANMAKU_DENSITY_VERIFICATION.md`。

后续已完成 Android TV 34 专用模拟器的两次真实后台进程结束验收：旧 PID 消失后由系统状态包恢复作者来源栈、4 秒暂停位置、网络失败重试和来源卡片焦点；使用 debug 宿主与合成服务，不覆盖正式 MainActivity 登录入口、真实账号、品牌电视或强制停止语义。方法、复现命令和边界见 `docs/PROCESS_RESTORATION_VERIFICATION.md`。

后续已接入无后缀 HLS 的共享类型探测（响应 Content-Type、重定向后缀或最多 1 KiB 清单前缀），同时用于预载和实际播放；预载字节计入 2 MiB 预算，类型提示随缓存持久化，详情与验证边界见 `docs/EXTENSIONLESS_HLS.md`。

搜索/登录弹窗的 IME 提交与加载中防重复提交、设置已选清晰度初始焦点，以及真实系统 1.5 倍字体下的标签和遥控器保存链路已补齐；范围与证据见 `docs/DIALOG_REMOTE_INPUT.md`。

正式 MainActivity 的手动登录、加密会话重开恢复、失败重试、导航退出与未提交凭据清理已纳入入口集成测试。测试只替换 HTTP 响应，保留生产签名/解析/存储，真实服务仍待验；正式入口的合成数据进程恢复已通过，见 FORMAL_PROCESS_RESTORATION.md，见 `docs/MAIN_ENTRY_VERIFICATION.md`。

列表刷新失败后的页尾重试已修复：恢复失败操作而非继续旧游标；正式推荐/关注入口与导航回归通过，见 `docs/PAGINATION_RETRY.md`。

正式入口的登录→实播→倍速保存→作者→返回→Activity 重建→原卡片焦点现已通过合成媒体集成验收，检查实际解码帧/暂停位置/单次历史写入，见 `docs/MAIN_ENTRY_VERIFICATION.md`。该场景是配置重建；后续真实进程结束验证见 FORMAL_PROCESS_RESTORATION.md，线上服务边界仍保留。

后续 MPEG-TS HLS（H.264/AAC）已完成生产预载→关闭服务器→重开磁盘缓存→首次双轨解码/跳转/2 倍速验收；范围及证据见 `docs/MPEG_TS_VERIFICATION.md`。不代表所有 TS/自适应流或实体音画同步均已验收。

扫码提交成功响应被过早清理截断的问题已修复，正式入口扫码、取消/后台关闭及失败重开通过合成数据验收；实体手机/局域网仍待验，见 `docs/PAIRING_RECEIPT_VERIFICATION.md`。页面脚本可用 `node --test tools/test-pairing-page.mjs` 验证。

正式 MainActivity 的登录→播放→作者→两次后台进程结束→失败重试→原卡片焦点已通过；修复了作者返回时详情弹窗被错误恢复的问题，见 `docs/FORMAL_PROCESS_RESTORATION.md`。真实账号与实体设备仍待验。

匿名当前首页返回 JS 验证内容，不能由 HTTP 200 推断令牌补全成功；旧版每请求 report 与当前登录期令牌补全仍有差异。现场证据、可安装开发包与真实账号验收步骤见 `docs/REAL_SERVICE_ACCEPTANCE.md`。

交付 ZIP 已在无 local.properties/构建产物的新目录通过包内 Wrapper 构建及 133 项 JVM 测试；复用 Maven 缓存，不宣称 APK 字节级可复现，详见 `docs/SOURCE_PACKAGE_VERIFICATION.md`。
