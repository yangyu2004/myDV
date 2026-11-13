# 遥控器别名与长按确认

本阶段覆盖短视频播放器和页面导航的已确认按键回调；不把方向提示表中的键一律视为功能。

## 旧版证据

- 当前 `n5/q0.smali` 的短按回调表将 DPAD_UP/CHANNEL_UP、DPAD_DOWN/CHANNEL_DOWN 指向相同回调，小键盘确认 160 与 DPAD_CENTER/ENTER 共用确认回调。菜单回调还包括 176（SETTINGS）、259（HELP）、36（H）；40（L）调用长确认对应的回调。
- `n5/q0.smali:837–935` 将 W/S/A/D 的业务回调设置为 null。虽然 `n5/w0` 中它们也出现在方向提示表，不能据此声称它们启用了视频切换或进度控制。
- `n5/v0` 在首个 DOWN 标记短按，在 repeatCount=1 时撤销短按并标记长按，UP 后调用对应回调。`n5/d4.smali:11954–12009` 将菜单/长确认回调接到 `n5/o3`。反编译 Java 仅用于辅助定位，以当前 smali 的常量、构造和调用为依据。

## Kotlin 实现

`RemoteKeyBindings` 使用 Android 具名常量维护确认、菜单和相邻视频映射。`RemotePlayerView` 保存每个命令键的按下/重复状态：

| 输入 | 行为 |
|---|---|
| DPAD_CENTER / ENTER / NUMPAD_ENTER 短按 | 抬起时切换播放/暂停 |
| 上述确认键长按 | 抬起时打开播放菜单，不再执行短按 |
| MENU / SETTINGS / HELP / H 短按 | 打开播放菜单；列表页面打开导航抽屉，抽屉内关闭 |
| L 短按 | 打开播放菜单 |
| CHANNEL_UP / CHANNEL_DOWN | 与上下方向键一样切换相邻短视频 |

取消的 UP、没有匹配 DOWN 的 UP 不执行命令。窗口失焦、View 脱离、播放器替换、媒体切换会清除命令键状态。后续已将短视频方向键/频道键统一为 UP 提交，长按无短按动作；左右累计 5 秒保留，详见 DIRECTION_INPUT_MIGRATION.md。数字键、WASD 未新增业务功能。菜单别名只在导航容器/原生播放器边界处理，搜索输入等独立 Dialog 不复用该拦截器。

## 验证范围

新增两项 MediaPlaybackAndroidTest：真实 H.264 播放中通过 Android Instrumentation 发送 NUMPAD_ENTER、CHANNEL_UP/DOWN，检查暂停和相邻回调；发送确认 DOWN、repeat=1、repeat=2、UP，验证仅打开菜单且保持暂停。SETTINGS/HELP/H/L 在生产原生 PlayerView 上派发测试，取消/孤立 UP/窗口失焦后 UP 验证无副作用。

新增 BrowserNavigationAndroidTest：聚焦第 31 张卡片，通过真实 H 键打开/关闭抽屉，取消后卡片仍聚焦且未进入播放。

已知边界：电视固件可能在应用收到事件前保留 SETTINGS/HELP，原生 View 边界测试不能保证各品牌遥控器都会转发。短视频方向长按已有后续专项验收；完整品牌设备兼容、直播完整按键、触控长按与所有焦点边界尚需进一步验收。

最终验证：79 core + 13 ViewModel + 42 Android TV34 = 134 项通过，Debug/AndroidTest 构建成功，Lint 0 错误、22 警告。日志 `remote-alias-final-build.log` 和 `remote-alias-all-instrumentation.log`；生产源码最后一次修改后全套 Android 重跑通过。

最新方向键及全套复验：83 core + 17 ViewModel + 65 Android TV 34 = 165 项通过。见 DIRECTION_INPUT_MIGRATION.md；上面的 134 项为早期别名阶段记录。
