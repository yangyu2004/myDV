# 登录链路迁移与验收边界

## 当前实现

`SessionRepository` 在手动输入或手机推送后先补全浏览器会话，再请求当前用户；验证成功才加密保存 Cookie。恢复会话也执行相同补全与验证。失败不会覆盖已有保存值。

`BrowserSessionBootstrapper` 负责：

- 缺少 s_v_web_id 时生成 verify_ 指纹；缺少 ttwid 时请求旧版使用的 union/register 接口。
- 使用登录 Cookie 访问抖音首页，吸收响应 Set-Cookie 更新/删除，并从页面 JSON 字段补 msToken、odin_tt 和 user_unique_id。
- user_unique_id 保存在内存 webId 元数据中，传入请求 webid 参数，不混入 Cookie 请求头；进程重启后重新提取。
- 限制最多五次同源重定向，拒绝跨 host/port/scheme 跳转；注册 ttwid 的独立站点请求不携带账号 Cookie。
- 共享 HttpTransport 实现可取消异步请求、有界读取和错误脱敏。真实账号、远端注册与服务接受性尚未验证。

旧版每次请求调用的 msToken report 流程包含一段固定的历史不透明 payload。本阶段没有直接复制该 payload；当前通过首页 Set-Cookie 和页面字段获取/更新令牌。持续会话中的服务端拒绝重试、令牌 report 等效路径仍需核实，不能宣称完整令牌刷新已完成。

## 手机扫码配对

电视登录页“手机扫码登录”按钮启动一次临时服务并显示二维码。手机在同一局域网扫码后，通过页面按钮打开输入弹窗，再发送 Cookie。随机 256-bit 配对凭证在 URL fragment 中，不进入初次 HTTP URL；浏览器打开后移除地址栏 fragment，并在提交体中带凭证。

服务限定 128 KiB 请求体，验证 JSON 类型、Origin 和配对凭证；同一服务只接受一次有效提交；页面读到成功响应后发送回执，服务收到回执或最多等待 2 秒后停止监听。关闭弹窗、应用转入后台、ViewModel 清理或五分钟过期也会结束会话。手机页面明确区分“已收到”和“账号验证成功”。

局域网 HTTP 传输未加密，因此入口与手机页面均说明仅用于可信局域网；这与 Android Keystore 的静态存储加密是不同边界。后续若需要不可信网络配对，应改为可校验身份的 TLS/端到端通道。

## 依赖选择

2026-11-10 只读核查 GitHub：ktorio/ktor、zxing/zxing 均未归档，许可证 Apache-2.0，最近推送分别为 2026-11-09T22:18:53Z、2026-11-09T06:59:34Z。本工程固定 Ktor CIO 3.1.2 与 ZXing core 3.5.3，已验证 JVM、Android 打包及 Android 运行；维护活跃不代表已完成依赖漏洞审计。

Ktor 提供成熟 HTTP 解析与协程生命周期，代价是新增传递依赖和 APK 体积；ZXing 仅生成 QR bitmap，无相机权限需求。旧版服务使用未鉴权常开接口，重建版改为显式临时配对会话。未复用手写 HTTP 解析器。

## 已运行验证

- BrowserSessionBootstrapperTest：注册请求无账号 Cookie、网页与响应标识提取、同源跳转、跨源拒绝、跳转上限、取消。
- CookiePairingServerTest：合法提交及关闭端口、错误凭证/跨站/非法 Cookie 拒绝、超限拒绝、静态页不含配对凭证、过期、主动关闭。
- SessionRepositoryTest 与请求工厂测试：补全后验证/持久化、webid 进入签名参数而不进入 Cookie。
- PairingAndroidTest：二维码 UI 和 Ktor 在 Android TV 34 回环地址接收合成 Cookie。

正式 MainActivity 的二维码解码、套接字提交、验证与加密持久化，以及关闭弹窗/后台停止监听已通过模拟器集成测试；实体手机浏览器、物理局域网、旋转配对全链路和真实 Cookie 登录仍待验收。测试使用合成数据，没有开放宿主机局域网监听或使用真实账号。

会话验证与持久化的取消、最新操作优先、退出排序及失败提示已补齐，见 SESSION_LIFECYCLE.md。范围为生产共用的单仓库实例，不代表多进程协调或真实账号持续会话已验收。

搜索/登录弹窗的 IME 提交与加载中防重复提交、设置已选清晰度初始焦点，以及真实系统 1.5 倍字体下的标签和遥控器保存链路已补齐；范围与证据见 `DIALOG_REMOTE_INPUT.md`。

## 响应 Cookie 删除优先级

本次登录补全过程（包括同源重定向）记录由 OkHttp 解析且匹配当前响应 URL 的 Set-Cookie 名称。服务端明确删除或设置空 msToken/odin_tt 后，本次 HTML 字段不能重新补回；后续响应显式设置的新值仍生效。不匹配 Path/domain 的指令不影响页面补缺，记录也不跨登录尝试共享。已有非空令牌仍优先于 HTML，webId 提取规则不变。

新增五项合成 HTTP/会话持久化测试；修复前四项失败，修复后 bootstrap 共 11 项通过。覆盖删除、清空、重定向、后续响应覆盖、路径不匹配、独立尝试以及验证成功才持久化。完整 core 98 项与 app JVM 28 项通过，Debug APK 和 Lint 通过（0 错误、23 警告）；本次没有重跑 Android 设备测试，上一检查点为 107 项通过。

旧版 o5/a0.k 也只从 HTML 补缺失令牌；o5/a0.l 的 web/report 流程仍未实现等效替代。本次修复不代表真实服务的令牌刷新或长期会话已验收。

正式 MainActivity 的手动登录、加密会话重开恢复、失败重试、导航退出与未提交凭据清理已纳入入口集成测试。测试只替换 HTTP 响应，保留生产签名/解析/存储，真实服务仍待验；正式入口的合成数据进程恢复已通过，见 FORMAL_PROCESS_RESTORATION.md，见 `MAIN_ENTRY_VERIFICATION.md`。

扫码提交回执的竞争修复、正式入口新增场景与当前验证结果见 `PAIRING_RECEIPT_VERIFICATION.md`。

正式 MainActivity 的登录→播放→作者→两次后台进程结束→失败重试→原卡片焦点已通过；修复了作者返回时详情弹窗被错误恢复的问题，见 `FORMAL_PROCESS_RESTORATION.md`。真实账号与实体设备仍待验。

匿名当前首页返回 JS 验证内容，不能由 HTTP 200 推断令牌补全成功；旧版每请求 report 与当前登录期令牌补全仍有差异。现场证据、可安装开发包与真实账号验收步骤见 `REAL_SERVICE_ACCEPTANCE.md`。
