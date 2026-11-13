# 播放页面状态保存与 Activity 重建

## 已确认的缺口

此前只有 MediaPlaybackScreen 的 onDispose 回调把位置和暂停意图交给来源页面。Android 可以先保存实例状态，再销毁 Compose 页面；此时 BrowserContent 的检查点映射尚未收到当前播放位置。即使 ViewModel 在配置变更时保留了选中视频，重建的播放器仍可能从零开始并自动播放。

新增三个回归测试在修复前均失败，见 playback-save-before-tests.log：暂停状态丢失、后台进度丢失、切视频后的恢复不正确。它们使用 AndroidX StateRestorationTester 的保存后销毁/恢复顺序和实际 Media3 解码，不依赖事后注入检查点。

## 实现

沿用当前 AndroidX Compose rememberSaveable/listSaver。保存回调即时读取播放器，只序列化媒体 ID、非负毫秒位置和播放意图，不序列化播放器、Context、URL、Cookie 或完整业务列表。新播放器仅接受同媒体 ID 的检查点；切视频重置保存状态，同一视频切清晰度继续保留实时进度。

ON_STOP 的临时 pause 与用户主动暂停分开：保存后台状态时保留先前播放意图，恢复到后台不会立即播放，等 ON_START 再恢复。直播不恢复过时的绝对进度，保存位置为零，重新准备现有直播源；本轮不声称已覆盖所有直播重建行为。

原 onDispose 来源页检查点继续支持播放→作者→返回的导航路径，并正常释放旧播放器。没有新增依赖。只读检查 AndroidX 官方仓库为 Apache-2.0、未归档；采用已经在工程中的 Compose 1.8.0 状态保存机制，与当前框架配套，避免引入第二套导航/播放器状态库。

## 验证范围

- StateRestorationTester：暂停在 4 秒时保存早于销毁，恢复后仍暂停在原位置；旧播放器释放。
- 后台保存：停止期间保存播放意图，恢复后保持停止，生命周期开始后恢复播放。
- 媒体隔离：第一条暂停在 8 秒，第二条从头播放；第二条暂停在 2 秒后再次保存恢复，不继承第一条的暂停或进度。
- ActivityScenario.recreate：搜索→滚动到第 30 张卡片→播放并暂停在 4 秒→实际销毁/重建 Activity→保持暂停进度→返回原搜索卡片并恢复焦点；搜索请求仍为一次。

实际 Activity 测试使用仅 debug 存在、exported=false 的 RestorationTestActivity，重建后重新安装同一测试内容；BrowserContent、播放器和列表均使用生产组件。测试宿主持有相同 BrowserViewModel，验证配置重建下的保留语义，不模拟进程死亡。宿主内容在每次测试后清除，不加入 release manifest。

播放器专项 14 项通过，导航专项 7 项通过。最终完整回归为 89 core + 19 ViewModel + 72 Android TV 34 = 180 项通过；Debug/AndroidTest 构建成功，Lint 0 错误、22 警告。证据：playback-save-final-build.log、playback-save-final-all-tests.log（Android 159.487 秒）。真实账号、完整进程死亡后的导航/会话恢复、品牌电视仍待验收。不要把 Activity 重建等同于系统杀进程后恢复整个应用。

后续已接入 SavedStateHandle 保存导航标识：同账号的新 ViewModel 恢复主入口、作者来源栈、搜索与分页，失败可重试，并按账号隔离 Compose 状态。系统状态包与新 ViewModel 链路已通过集成测试，真实系统杀进程仍待验收；见 `NAVIGATION_STATE_RESTORATION.md`。

后续已完成 Android TV 34 专用模拟器的两次真实后台进程结束验收：旧 PID 消失后由系统状态包恢复作者来源栈、4 秒暂停位置、网络失败重试和来源卡片焦点；使用 debug 宿主与合成服务，不覆盖正式 MainActivity 登录入口、真实账号、品牌电视或强制停止语义。方法、复现命令和边界见 `PROCESS_RESTORATION_VERIFICATION.md`。
