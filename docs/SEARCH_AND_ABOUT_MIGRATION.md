# 搜索快捷分类与关于/发布查询

## 已核对行为

当前主线 smali 的 `n5/e2` 静态列表包含热门、搞笑、美食、音乐、游戏、舞蹈、知识、旅行、萌宠、动漫、科技、体育、影视、生活、汽车。`a0/e0.smali:845–857` 创建 `n5/n` 第 14 路回调并传入 `e2.b`；`n5/l1:714` 创建词条点击回调，`n5/m1:57–65` 将词条字符串传回，`n5/n` 调用 `q5/o.f(String)`，再进入普通关键词搜索。这些是快捷搜索词，并非服务端分类 ID 或独立频道接口。

`SearchTopic` 用具名枚举保存这 15 个词。搜索首页在热榜前展示快捷入口；点击沿用 `BrowserViewModel.search` 的查询校验、历史记录、分页与取消。结果页提供“热门搜索”按钮，`showSearchLanding` 取消旧请求、清空结果/查询、重新加载热榜并分配新页面标识。

## 关于和更新边界

当前旧工程 `o5/k0.smali:61–68` 在更新入口直接 return null，后面的检查逻辑不可达。历史遗留 `o5/i0:348` 指向上游 `mytv-android/myDV` 的 latest Release，`n5/p1` 展示上游项目二维码。不能把残留下载代码等同于当前启用的自动更新功能。

重建版 AboutDialog 从 Android PackageManager 读取实际 versionName/versionCode，展示本仓库和上游来源；项目二维码与配对二维码复用已有 ZXing 组件。二维码、版本标题固定可见，长发布说明在右侧单独滚动，适配电视焦点滚动。登录页和主导航抽屉均有“关于”入口。

手动“检查发布”通过具名 `ReleaseRepository.fetchLatestRelease` 匿名请求 `yangyu2004/myDV/releases/latest`。请求不携带 Douyin Cookie/签名，也不使用用户 GitHub 凭证。独立 DTO 解包；限制响应 1 MiB、说明展示 20,000 字符；校验页面为本仓库 HTTPS/tag 对应地址；拒绝草稿/预发布、跨域链接、URL 凭证、重定向和异常响应。404 表示暂无正式发布；403/429 提示稍后重试，其他失败提供重试。重复点击不会并发查询，关闭窗口取消请求并清空结果。

查询时公开 API 的 latest 为 `v1.0.5-mod2`，附件名为 `myDV-v1.0.5-mod2.apk`。本开发包 `com.github.mytv.dv.rebuild` 与旧包独立，不能依据 tag 排序认定可覆盖升级。页面明确称“仓库最新发布”，提供发布页链接/二维码，由用户查看下载；不自动下载或启动 APK 安装器，不显示误导的“已是最新版”。将来发布兼容重建版更新包后，仍需包名、版本代码、签名与升级数据验收，再接安装链。

## 复用与验证

沿用已有 Compose Material3、OkHttp、kotlinx.serialization 和 ZXing 3.5.3，无新增依赖。只读核对 zxing/zxing 为 Apache-2.0、未归档、最近提交 2026-11-09；此证据不等于依赖漏洞审计。未找到需要引入整套应用更新框架的缺口，当前任务以现有传输、二维码和界面组件实现。

新增 5 项核心测试：匿名请求契约、404/错误区分、非法页面、畸形/超限内容、重定向与取消。新增 2 项 ViewModel 测试：重复点击去重/关闭取消、限流重试/结果清空。Android 验收覆盖实际快捷词→普通搜索→历史→返回热门页，关于版本/项目二维码/链接回调、检查中/错误/无发布/发布结果/发布二维码状态；现有配对测试覆盖二维码提取后回归。

真实账号搜索/线上搜索结果、真实 APK 下载安装与升级、真实手机扫描发布二维码尚未验收。公开 GitHub API 仅作只读查询和契约核对；自动化集成测试使用 MockWebServer，未给用户安装任何远端 APK。

最终验证：79 core + 13 ViewModel + 39 Android TV34 = 131 项通过；Debug/AndroidTest APK 构建成功，Lint 0 错误、22 警告（新增为 String.toUri 的 KTX 建议）。日志 `about-search-final-build.log`、`about-search-all-instrumentation.log`。第一次关于页初始版本可见性测试失败，修正为固定标题/二维码后两项专项测试及最终全套通过。

真实应用补充验收：在隔离模拟器启动 MainActivity，使用当前聚焦的“关于”按钮打开，确认 PackageManager 版本 2.0.0-dev (1) 与二维码可见；点击“检查发布”执行一次匿名线上 GitHub 请求，页面实际显示“仓库最新发布：v1.0.5-mod2”，与 gh 只读查询一致。证据 `about-release-runtime.xml`；未打开下载链接或安装 APK。此证据只覆盖 GitHub 发布查询，不覆盖 Douyin 账号/搜索接口。

搜索/登录弹窗的 IME 提交与加载中防重复提交、设置已选清晰度初始焦点，以及真实系统 1.5 倍字体下的标签和遥控器保存链路已补齐；范围与证据见 `DIALOG_REMOTE_INPUT.md`。
