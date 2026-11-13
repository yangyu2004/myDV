# 导航信息保存与新 ViewModel 恢复

## 原缺口和方案

此前 BrowserViewModel 只在内存中保留 rootPages、previousPages 和分页控制器。新 ViewModel 验证登录后总是选择推荐页，因此仅恢复播放器实例状态还不能恢复完整页面路径。

当前 MainActivity 的 ViewModel Factory 通过 CreationExtras.createSavedStateHandle 接入 AndroidX SavedStateRegistry。复用已有 lifecycle 2.8.7 和 Compose 1.8.0；只读核查 AndroidX 官方仓库为 Apache-2.0、未归档，没有引入新依赖或新的导航框架。相比把整个 BrowserUiState 放入 Bundle，按业务标识重建需要网络重载，但可避免保存过期 URL、整份 API 响应和分页控制器。

BrowserNavigationCheckpoint 使用版本化的字符串列表，保存账号 ID、四个主入口、作者来源栈及当前页；每页保存稳定 pageEntryId、页面类型、个人中心标签、搜索词、作者标识/显示名、已加载原始条目数、选中视频或直播 ID、详情是否打开。它不包含 Cookie、播放地址、视频 DTO、Player、Context 或请求任务。旧页面 ID 保留，让 Compose 的滚动/焦点及播放检查点仍对应原来源页。Compose 保存状态另外按账号 ID 隔离。

## 恢复和失败行为

1. 首先用已有 SessionRepository 重新验证持久化登录。同一账号才使用保存的导航；无登录、账号变化、显式新登录或损坏格式回到默认导航，退出登录立即清除保存的导航。
2. 只加载当前页面；保存的主入口和作者来源页在返回时延迟加载。搜索使用原关键词，个人中心使用原标签，作者作品使用作者标识，直播房间从新响应中选择。分页从 0 开始并沿接口返回游标继续，达到原条目数或列表末尾后停止。正常内存导航仍复用现有分页控制器。
3. 选中视频必须仍在重载结果中，房间必须仍在新的直播响应中；找不到时提示恢复失败。不会用另一个视频替代，也不保存旧 URL 强行播放。恢复直接设置选中状态，不调用播放点击的历史写入路径。
4. 网络失败时保留恢复目标，支持明确重试或返回已加载列表；离页取消恢复请求。错误弹窗期间不挂载空网格，避免提前消费和覆盖原来源页的滚动位置。重试成功后仍能恢复原卡片焦点。

保存限制为最多 64 个页面、合计 32,768 个字符串字符，每页最多 10,000 个已加载条目。格式/大小超限会移除该导航检查点，后续新进程回到默认页；不会往 Bundle 塞入无界列表。每次页面恢复最多 100 次分页请求，游标或条目不前进时停止并提示恢复失败。此限制只约束恢复，正常浏览不受本次新增请求上限限制。数据重排或删除仍可能使恢复无法匹配原视频，需返回列表重新选择。

## 验证证据

- 新增 3 项格式测试：多页面往返；未知版本、非法 ID、枚举、数量、重复页面 ID 和非法播放组合拒绝；页面数/条目数上限。
- 新增 6 项 ViewModel 测试：嵌套作者→原搜索及分页续载；跨账号丢弃和退出清除；主入口个人标签/热搜独立；失败保留目标/重试/离页取消；视频已删除时返回列表；直播从新响应选择房间。
- 最初三项 ViewModel 恢复测试在未接入实现前全部失败（navigation-restore-before.log），修复后 app 28 项测试通过。
- 新增 3 项 Android 集成测试使用生产 BrowserContent、ViewModel、Repository、Media3 和真实系统保存状态：作者页→销毁旧 ViewModel→重新创建→返回原搜索视频的 4 秒暂停状态→原卡片焦点；当前播放→重新创建后 HTTP 503→重试→同样保留暂停和焦点；换账号→不继承旧列表位置。
- Android 宿主通过 ActivityScenario.recreate 保存系统状态并在 onDestroy 清空 ViewModelStore，验证 CreatedModels=2 且新旧对象不同。只有 debug 宿主具备这项开关，测试结束清除；release MainActivity 使用正常生命周期。它覆盖真实 Bundle/SavedStateHandle 与新 ViewModel 链路，但没有杀掉 Linux 进程，不将其表述为真实系统进程回收已验收。
- 断网重试首次测试显示播放暂停位置正确，但返回卡片不可见：错误弹窗下面挂载的空网格覆盖了滚动状态。修改恢复占位分支后导航专项 10 项通过（navigation-restore-focus-tests.log，21.588 秒）。

## 仍需验收

正式 MainActivity 入口的整链路、实际低内存压力、任务被移除/强制停止、实体电视生命周期、线上数据重排/删除、大分页恢复的耗时和网络变化。系统没有提供 saved instance state 时没有导航检查点可以恢复；不会把强制停止或划掉任务等同于常规后台进程回收。真实账号和服务仍未使用，合成数据测试不证明线上接口可用性。

最终验收：89 core + 28 app 状态/格式 + 75 Android TV 34 = 192 项通过。Debug/AndroidTest 构建成功，Lint 0 错误、22 警告。日志：navigation-restore-accepted-build.log、navigation-restore-accepted-all-tests.log（Android 全套 163.613 秒）。旧暂停直播窗口的偶发超时本轮未复现，但未将导航改动视为该问题的根因修复。

后续已完成 Android TV 34 专用模拟器的两次真实后台进程结束验收：旧 PID 消失后由系统状态包恢复作者来源栈、4 秒暂停位置、网络失败重试和来源卡片焦点；使用 debug 宿主与合成服务，不覆盖正式 MainActivity 登录入口、真实账号、品牌电视或强制停止语义。方法、复现命令和边界见 `PROCESS_RESTORATION_VERIFICATION.md`。
