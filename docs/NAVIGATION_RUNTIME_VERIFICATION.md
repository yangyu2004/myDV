# 遥控器与返回焦点验收

范围：独立重建包、Android TV 34 隔离模拟器、合成列表与本地合成 H.264。此阶段不是完整旧版导航栈的验收。

## 行为依据与实现

- 当前旧工程 `smali/n5/l3.smali:325,409` 使用 ±5000 毫秒，`n5/v3.smali:276` 使用 500 毫秒延迟；`RemotePlayerView` 累计连续左右键请求，在最后一次按键 500 毫秒后跳转，限制在媒体有效范围内。媒体更换、播放器更换或 View 脱离时清理待跳转请求。
- 确认键/Enter 在抬起且未取消时切换播放与暂停。上下切换相邻视频、菜单隔离沿用已通过的原生按键入口。直播不使用短视频左右跳转。
- 当前旧工程 `smali/n5/m.smali:138` 的退出确认窗口为 2000 毫秒。具名 `ExitConfirmation` 使用单调时间；`ConfirmExitBackHandler` 仅在已登录推荐根页启用，第一下提示，窗口内第二下调用退出。离开根页、显示对话层或进入后台后清空确认状态。
- `GridReturnFocus` 保存被激活卡片的业务 ID；页面的 SaveableStateProvider 与 LazyGridState 保存滚动位置，卡片重新布局时恢复焦点一次。分页重组不会持续抢回焦点。

## 验收记录

- 两项核心测试覆盖首次返回、双返回、确认消费、精确超时边界、时钟倒退和手动清空。
- 两项 Android 返回键测试通过实际 KEYCODE_BACK 检查根页确认、禁用后交给子页面、重新进入根页和后台恢复后的重新确认。测试使用生产处理组件，退出回调使用计数器；未把真实 MainActivity.finish 的任务栈销毁当作已验证。
- 两项 Android 网格测试：40 条合成数据滚至第 31 张卡片，激活后卸载列表，关闭模拟播放页，再断言原卡片可见且已聚焦。分别覆盖 DiscoveryScreen 和 LibraryScreen；未覆盖真实账号数据变动或直播/关注列表完整跳转。
- 一项新增真实播放器测试：确认暂停、从 2 秒向右至 7 秒、两次向左累计并限制为 0、Enter 恢复播放。使用真实 Media3 与合成 H.264。
- 本阶段完整验证：74 项 core、6 项 app 单测，33 项 Android 测试；Debug 与 AndroidTest APK 构建通过，Lint 零错误。日志：`navigation-final-build.log`、`navigation-all-instrumentation.log`。

## 尚未覆盖

首次验收时原抽屉和来源返回栈尚未实现，下文记录后续实现与验收；所有列表/弹窗焦点路径、WASD/频道键别名及长按行为、拖动进度提示、视频末端与真实直播按键语义仍需迁移或专项验收。当前 smali 有返回来源页面的分支，不能用旧 JADX 的简化返回逻辑替代它。

## 来源返回栈与导航抽屉

后续迁移依据当前 `n5/m.smali` 的作者来源返回、FEED 来源记录优先于双返回退出，以及 `q5/l.smali:29,49,69,89,109` 的 FEED/LIVE/SEARCH/PROFILE/SETTINGS 入口。重建版的列表与播放为独立界面，所以用明确的页面栈表达来源关系；不复制旧版混淆字段和全局布尔状态。

- `BrowserPageSnapshot` 留存来源页及分页控制器；离开时取消该页请求和收集协程，返回后恢复列表与游标。取消中的请求不会永久保留加载状态，用户可继续加载或刷新。
- `BrowserViewModel.navigateBack` 按详情、播放器、作者来源栈、推荐根页处理。`returnToCurrentUser` 是显式主入口操作，与返回上一页分开。嵌套作者页逐层返回；选择主入口清理嵌套栈，四个主入口保留最近列表，刷新按钮仍显式获取新数据。
- `pageEntryId` 标识页面实例；`retainedPageIds` 同步清理已移除页面的 Compose 保存状态和播放检查点。登录会话替换/退出后清空导航缓存，不恢复前一账号的列表。
- `BrowserContent` 统一编排已登录页面，将界面导航从 Activity 移出。每个保留页面的滚动与卡片焦点独立保存；播放器离开前回传具名 `PlaybackCheckpoint`，从作者页返回时恢复原视频、进度和暂停意图。
- `NavigationDrawerDialog` 使用已有 Material3 的 ModalDrawerSheet/NavigationDrawerItem，独立 Dialog 窗口约束遥控器焦点；列表 MENU 或“导航菜单”按钮打开，MENU/Back/“关闭菜单”关闭。选择目的地后聚焦导航按钮；从卡片按 MENU 打开并取消后焦点仍在原卡片。抽屉开启会清空根页退出确认。播放器 MENU 仍用于播放菜单，返回列表后可访问主导航。

已完成只读 GitHub 核对：`androidx/androidx` 使用 Apache-2.0、未归档；查询时最近推送为 2026-11-10。现有 Compose/Material3 提供布局、焦点与窗口组件，足以复用；没有新增导航依赖，也没有对现有依赖宣称安全审计完成。

### 新增证据

5 项 ViewModel 测试覆盖：搜索来源恢复后不重拉已加载列表且能按原 cursor 翻页；嵌套作者返回关注标签；主入口切换保留来源并清空作者栈；取消中的来源请求返回后无永久 spinner；退出后无法恢复旧账号导航。

3 项 Android 集成测试运行生产 BrowserContent、ViewModel、接口层、列表和 Media3：

1. 40 条关注数据滚至第 31 位，进入作者页后通过真实 KEYCODE_BACK 返回，原作者卡片可见且聚焦，关注列表仅请求一次。
2. 40 条搜索数据滚至第 31 位，播放合成 H.264 并暂停在 4 秒，打开播放菜单/视频详情/作者作品；真实返回键恢复同一个视频的 4 秒暂停状态，再返回原搜索卡片，搜索仅请求一次。
3. 抽屉默认聚焦当前入口，方向键不传给底层卡片；关闭恢复原卡片焦点，选择搜索切换主入口，返回推荐后的双返回逻辑正确；中途打开抽屉会清空退出确认。

最终生产源码验证：74 core + 11 ViewModel + 36 Android = 121 项通过。Debug/AndroidTest 构建成功，Lint 0 错误、21 警告。证据为 `source-navigation-final-build.log` 和 `source-navigation-all-instrumentation.log`。截图测试单独等待原生窗口稳定，不把窗口入场过渡帧作为最终界面。

未覆盖：进程被杀后完整来源栈重建、真实账号数据更新下的返回、所有焦点边界/按键别名/长按、直播完整返回链，以及真实 MainActivity.finish 的任务栈销毁。本轮测试使用合成数据与本地媒体，不证明远端接口或旧版所有交互等价。

后续方向键短按/长按、取消、菜单与切源的待跳转隔离已补齐，见 DIRECTION_INPUT_MIGRATION.md；品牌硬件与所有页面焦点路径仍未完整验收。

播放实例状态保存时即时读取进度和播放意图；Activity 实际重建后暂停位置及来源搜索卡片焦点已通过专项测试，见 `PLAYBACK_STATE_RESTORATION.md`。测试保留同一个 ViewModel，不代表系统杀进程后的完整导航恢复已完成。

后续已接入 SavedStateHandle 保存导航标识：同账号的新 ViewModel 恢复主入口、作者来源栈、搜索与分页，失败可重试，并按账号隔离 Compose 状态。系统状态包与新 ViewModel 链路已通过集成测试，真实系统杀进程仍待验收；见 `NAVIGATION_STATE_RESTORATION.md`。

搜索/登录弹窗的 IME 提交与加载中防重复提交、设置已选清晰度初始焦点，以及真实系统 1.5 倍字体下的标签和遥控器保存链路已补齐；范围与证据见 `DIALOG_REMOTE_INPUT.md`。
