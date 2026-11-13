# 刷新失败后的页尾重试

## 问题与行为

DiscoveryScreen 和 LibraryScreen 在分页失败时将页尾按钮显示为“重试加载”，由 BrowserViewModel.loadNextPage 调用共享 PaginatedListController.loadNextPage。控制器原先只检查上一成功结果的 hasMore，并总是追加下一页。

因此，已加载完的列表刷新失败后，页尾重试不发请求；尚有下一页的列表刷新失败后，则会请求旧游标并追加结果，无法正确重新加载第一页。

控制器现在记录失败操作是否为刷新。页尾重试优先恢复失败操作：刷新从游标 0 请求，成功替换旧结果；追加从原游标请求并合并去重。失败期间保留旧列表；取消重试恢复原错误与可重试操作；成功清除失败标记，随后正常按 hasMore 加载。该标记由控制器现有 Mutex 保护，仅属于当前查询/账号实例，没有改变服务端协议。

## 验证

- 三项新核心测试在修复前全部失败；修复后分页专项 9 项通过。覆盖加载完后的刷新、已有多页时刷新重试替换、取消重试后再次恢复；原有追加重试和去重测试继续通过。
- 正式 MainActivity 新增推荐与关注两项测试：加载完 → 刷新返回 HTTP 503 → 保留旧卡片 → 滚动页尾并以系统 DPAD_CENTER 确认重试 → 新卡片替换旧卡片、错误消失。请求 refresh_index/offset 都为 0、0、0。
- 两项页面缺陷都在修复前 APK 复现，修复后入口五项通过（11.548 秒）。关注页最初未滚动到懒加载页尾，修正测试操作后，才确认基线失败发生在按下重试之后。
- 所有响应为合成数据。真实账号/API 的错误码与失效续期契约尚未证实，不将任意 HTTP 或业务错误当作登录过期，也不自动清除会话。

证据日志：refresh-retry-before-tests.log、refresh-retry-after-tests.log、refresh-retry-before-android-tests.log、refresh-retry-following-before-tests.log、refresh-retry-after-android-tests.log。

最新代码验证：101 项 core、28 项 app JVM 通过；正式入口 5 项和来源导航 10 项 Android 测试通过。Debug/AndroidTest 构建成功，Lint 0 错误、23 警告。未重跑其余 Android 测试或 Release 构建；上一正式入口检查点为 Android 全套 110 项通过。专用模拟器已关闭。
