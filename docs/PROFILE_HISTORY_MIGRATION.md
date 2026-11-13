# 作者资料与观看历史迁移

## 旧行为依据

本轮只读核查主线 `b37ab7f`。与先前 `c522ecf` 比较，本文涉及的 `o5/a0`、`q5/k`、`c6/b` 没有变化。

- 作者资料：`a0/t1.smali:3942` → `c6/b.v` → `o5/a0.w`（9311–9618）。界面在初始用户摘要后补拉资料；`n5/a1` 展示简介、关注、粉丝和获赞。
- 历史写入：`q5/k.l`（1455 起）在已登录且作者/视频标识非空时启动请求，经 `a0/q.smali:2831` → `c6/b.C` → `o5/a0.D`（4081–4341）。`q5/g.smali:499`、`k0/g.smali:525` 等选择视频路径调用它。触发点为选择视频，不要求等待第一帧。

## 具名实现

`DouyinApiClient.fetchUserProfile` 使用 GET `/aweme/v1/web/user/profile/other/`，传入 `sec_user_id`、`source=channel_pc_web`、`publish_video_strategy_type=2`、`personal_center_strategy=1`。Repository 映射已有 `UserProfile` 模型，并拒绝 secureUserId 不匹配的响应；ViewModel 再核对 userId。

`BrowserViewModel` 在他人作者页先显示原摘要，再异步刷新头像、昵称、简介和统计。失败保留摘要和作品列表，点击现有“刷新”重试。离开页面或改变登录会话时取消请求，并用会话身份及 pageEntryId 隔离过期响应。返回到尚未完成资料请求的页面会重新请求。

`DouyinApiClient.recordWatchHistory` 使用 POST `/aweme/v1/web/history/write/`，表单正文为 `author_id`、`aweme_id`，Referer 为 `https://www.douyin.com`。复用现有签名、Cookie 和 CSRF 请求处理。入口校验 ID 和登录状态。

选择列表中的视频后异步写入历史；失败不阻断播放，同一在途视频请求去重。最多保留 16 个在途任务，达到上限取消最早任务，是重建版的有界尽力写入策略。重新打开已关闭的视频可再次写入；作者页返回原播放器不重复写入。退出登录取消待处理请求，不持久化或跨账号重放。历史列表仍来自服务端，需要刷新或重新选择标签获取更新，不伪造本地成功记录。

## 验证与边界

新增 4 项 core 契约测试、4 项 ViewModel 测试和 1 项 Android 导航集成测试：参数及表单、无效输入、失败响应、资料重试/取消、历史去重/失败/退出取消，以及搜索→播放→详情→作者资料→返回暂停播放器→原卡片焦点。

当前应用源码全量验证：83 项 core、17 项 ViewModel、61 项 Android TV 34 测试通过；Debug/AndroidTest APK 构建成功，Lint 0 错误、22 警告。证据为 `live-cache-final-build.log` 与 `live-cache-final-all-tests.log`（135.101 秒）；资料/历史原专项证据为 `profile-history-navigation-tests.log`。截图额外等待原生弹窗退场后保存。

测试只使用合成账号和回环 MockWebServer，没有向真实账号写入观看历史。实际服务接受性、服务器历史可见性、真实头像网络加载仍待验收。有限测试通过不代表所有并发时序和实体电视已覆盖。
