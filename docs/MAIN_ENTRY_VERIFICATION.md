# 正式 MainActivity 入口验收

## 装配范围

测试通过 ActivityScenario 启动 Manifest 中的 `com.github.mytv.dv.app.MainActivity`，由入口实际创建 BrowserViewModel、CookiePairingViewModel、AboutViewModel 和设置存储；不直接创建 BrowserContent 或替换页面状态。登录使用真实 SessionRepository、BrowserSessionBootstrapper、LegacyRequestSigner、DTO 解析和 Android Keystore。

ApplicationServices 接受构造注入的 OkHttpClient，默认超时与正式服务地址不变。MyDvApplication 通过受保护的 createServices 工厂创建共享服务。测试运行器使用 EntryTestApplication，仅替换该工厂返回的 HTTP 传输。没有增加生产端点开关或可从 Intent 设置的依赖。

网络替身位于 androidTest，通过 OkHttp 应用拦截器返回合成响应，不建立网络连接；未配置或未知请求失败。它检查注册请求不携带 Cookie、首页使用注册标识、业务请求含签名和网页提取的 webid，以及响应 msToken 优先于 HTML。签名字段非空只证明签名流程被调用，算法一致性由既有测试覆盖；两者均不能证明远端接受。

## 初始登录场景

1. 空会话启动 → 正式登录弹窗输入合成 Cookie → IME 提交 → 推荐卡片出现且弹窗关闭。检查加密持久化；销毁 Activity 后重新启动，重新读取和验证保存会话，再由导航进入“我的”并退出；退出清除存储，重建入口保持未登录。
2. 保存会话验证收到 HTTP 503 → 入口显示重试按钮且保存值不被覆盖 → 显式重试成功、令牌被持久化 → 配置重建不重复登录验证。
3. 输入但未提交的 Cookie 经取消/Activity 重建后不保留，整个场景没有请求。系统键盘可能先消费第一次返回，随后返回才关闭弹窗。

第一轮夹具省略视频播放地址，推荐解析器正常过滤该条目；已给夹具补充不可访问的示例地址，测试不播放该视频。第一次返回关闭键盘也是正常行为。没有据此修改生产解析或返回行为，也不把夹具修正称为产品缺陷修复。

## 运行方法

使用项目配置的 RebuildTestRunner，构建并安装 Debug APK 与 AndroidTest APK。只在任务专用模拟器运行：

```sh
adb -s emulator-5580 shell am instrument -w -r \
  -e class com.github.mytv.dv.MainActivityEntryTest \
  com.github.mytv.dv.rebuild.test/com.github.mytv.dv.testing.RebuildTestRunner
```

移除 `-e class ...` 运行全部仪器测试。运行器继承 AndroidJUnitRunner，测试 Application 的网络替身不会回落到真实服务。其他现有测试自己创建的回环服务器和客户端保持原有路径。

## 边界

这验证正式 Activity 与生产业务组件的装配，不等于真实 Cookie/API/CDN/手机扫码或品牌电视验收。ActivityScenario.close 后重开不是系统杀进程；配置重建保留 ViewModel。此前独立的后台进程结束验收仍使用 debug 宿主，参见 PROCESS_RESTORATION_VERIFICATION.md。该检查点未验证正式入口的真实进程回收；后续正式入口进程结束验证见 FORMAL_PROCESS_RESTORATION.md，物理局域网扫码仍待验证；播放器联合链路的后续合成实播验收见下文。

测试类、测试 Application 和测试运行器只存在于测试 APK；Unsigned Release 的 Manifest/DEX 排除检查已通过。只读检查 android/android-test：未归档、Apache-2.0；复用当前固定 AndroidX 测试依赖，没有新增依赖或安装其他项目。

## 初始入口检查点

该初始检查点的完整回归：98 项 core、28 项 app JVM、110 项 Android TV 34（共 236 项）通过；Android 全套耗时 222.352 秒，日志 main-entry-final-all-tests.log。Debug、AndroidTest、Unsigned Release 构建成功，Lint 0 错误、23 警告，日志 main-entry-final-build.log（25 秒）。专用模拟器随后关闭。既有暂停直播窗口测试本次通过，但此前偶发时序风险未定位，不能据此宣称根因已修复。

## 正式入口实际播放与跨页返回

新增 formalEntryPlaybackSettingsAuthorReturnAndRecreationPreservePausedMedia，复用 MainActivity 和 Application 的实际 MediaCache，服务端仅为模拟器 127.0.0.1 的 MockWebServer，媒体为现有 12 秒合成 H.264 无音轨素材。业务请求仍由测试拦截器返回合成数据，未触达真实服务。

登录弹窗 IME 提交后，以系统 DPAD_CENTER 激活推荐卡片；等待 ExoPlayer READY 且 videoDecoderCounters.renderedOutputBufferCount > 0。遥控器确认暂停、右键跳进 5 秒，再通过播放菜单保存 1.5 倍速，验证实际 player 参数及新建 SettingsStore 的读取结果。

从播放菜单进入视频详情、作者页后返回，验证旧播放器已释放，新播放器解码出帧且保持同一暂停位置。随后重建正式 Activity，再次验证解码、暂停位置和 1.5 倍速；返回列表，原卡片可见并获得焦点，整个流程历史写入恰好一次。本场景关闭弹幕以隔离装配链路；弹幕既有验收见其专项文档。

该用例首次运行通过（6.537 秒）；与已有登录、重试和分页入口场景一起运行，正式入口 6 项全部通过（16.375 秒）。测试 APK 构建 8 秒，Lint 14 秒通过，0 错误/23 原有警告。日志 formal-playback-first-tests.log、formal-playback-entry-tests.log、formal-playback-build.log、formal-playback-lint.log。仅新增测试，没有修改生产行为，因此不把这次验收描述为产品修复。媒体服务 finally 关闭，专用模拟器退出完成。

此流程没有杀应用进程；Activity 配置重建保留 ViewModel，不代替实际进程回收测试。无音轨样本不证明实体音画同步，设置和作者按钮部分使用 Compose 点击，仅播放控制/返回使用系统按键，不证明全程所有焦点可达性。

另有正式推荐/关注页刷新失败重试 2 项，见 PAGINATION_RETRY.md；播放检查点时入口测试类共 6 项，后续新增扫码场景后为 9 项。

## 正式入口扫码与生命周期

新增 3 项从实际“手机扫码登录”入口开始：捕获并解码二维码，经真实 Ktor 套接字提交合成 Cookie，再验证正式登录和加密存储；取消或转后台后连接被拒绝，恢复前台不自行重开；资料验证失败不保存，新配对使用新凭证。二维码地址与凭证不写日志。手机请求由套接字模拟，非实体手机浏览器。

本类 9 项与 PairingAndroidTest 3 项联合通过，30.424 秒，见 formal-pairing-after-tests.log。同时复现并修复成功响应被服务清理截断的竞争，协议及边界见 PAIRING_RECEIPT_VERIFICATION.md。本轮完整 JVM 131 项、Debug/AndroidTest 构建及 Lint 通过；未重跑全套 Android 或 Release。

## 后续真实进程结束验收

已在正式 MainActivity 完成两次 am kill 后登录初始化/作者返回/恢复错误重试/原推荐卡片焦点验证，保留原 5.222 秒暂停位置，历史仅写入一次。修复作者返回栈错误保存详情显示状态的问题。当前本类 9 项加导航 10 项通过；主机验收无 instrumentation 驻留，隔离及边界见 FORMAL_PROCESS_RESTORATION.md。
