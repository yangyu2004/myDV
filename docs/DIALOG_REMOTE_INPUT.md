# 弹窗输入与遥控器验收

## 本轮改动

搜索框明确使用 ImeAction.Search，键盘提交与按钮共用 submitQuery；空白输入不提交。登录框明确使用密码键盘与 ImeAction.Done，键盘提交与按钮共用 submitCookie，空白及验证中状态不能提交。输入内容仍仅存在于内存 remember 状态，不新增凭据保存或日志。

搜索、登录弹窗显式请求输入框焦点；登录验证结束后再次允许输入时恢复到输入框。设置弹窗首次打开时聚焦已保存的清晰度，例如当前为 720P 时直接落到 720P，后续上下左右操作不会因草稿选择而反复抢焦点。

继续使用工程现有 Material3 弹窗、FocusRequester、KeyboardOptions 和 KeyboardActions；未引入新依赖。只读核查 AndroidX 官方仓库为 Apache-2.0、未归档。工程仍采用 Android Kotlin/Compose，已阅读的 Web 前端基线不作为切换技术栈的理由，配置表单继续由按钮打开弹窗。

## 失败证据与修复验证

修复前搜索及登录字段的 IME 动作为 Default，performImeAction 不能执行指定提交动作；三项输入场景在 dialog-remote-before-tests.log 中失败。初始输入焦点在该模拟器的默认遍历中原本可以落到字段，不将显式 FocusRequester 描述成已经证实的全设备焦点修复。

另外单独使用已保存 720P 的设置启动：节点为 Selected=true 但 Focused=false（dialog-selected-before-tests.log）。接入初始焦点后，同一测试经真实方向键 RIGHT → 确认选择 1080P，再 DOWN 到操作行、必要时 RIGHT 到保存，确认后才提交设置；草稿选择时不会提前调用保存。

新增 DialogRemoteInputTest 五项：

1. 搜索输入焦点、填写查询、IME 搜索提交。
2. 空白查询的 IME 提交不调用业务，硬件 BACK 退出键盘/弹窗并回到打开按钮焦点。
3. 合成 Cookie 的 IME 提交、验证中按钮禁用与确认键不重复提交。
4. 已选清晰度初始焦点、方向键切换、草稿与保存提交边界。
5. 清晰度、速度和弹幕透明度标签的显示、文字行边界与字体配置验证。

IME 动作通过 Compose 提供的语义入口调用，文本通过测试输入接口写入；方向、确认和返回键经 Android instrumentation 发送实际 KeyEvent。该组合验证应用对 IME 的回调契约及电视按键处理，不等同于逐键操作某一品牌的屏幕键盘，也没有使用真实 Cookie。

## 大字体验证与边界

初次字体测试仅覆盖 LocalDensity，随后尝试 DeviceConfigurationOverride.FontScale；实际 Dialog 标签仍报告 fontScale=1.0。已通过断言识别这个测试配置缺口，没有将其算作 1.5 倍验收。hasVisualOverflow 的原断言还将文本浮点尺寸与整数布局尺寸取整差异视作失败；最终逐行检查右侧/底部不超过布局尺寸 1 个物理像素，且没有省略号。

最终在专用模拟器通过系统 font_scale=1.5 启动新的 instrumentation，逐个标签确认实际 fontScale=1.5。先恢复上一版本设置布局做对照，其字体边界测试通过（dialog-layout-baseline-tests.log），因此撤回未经证实必要的 FlowRow 改动，保留原布局。原设置和历史测试加本轮五项测试共 10 项在真实系统 1.5 倍字体下通过（dialog-remote-large-font-tests.log，17.593 秒）。随后删除测试字体覆盖，系统恢复默认 1.0，再执行全量回归。

本轮覆盖 Android TV 34 模拟器的默认字体和 1.5 倍字体、上述选项及弹窗动作。没有覆盖全部页面焦点图、2 倍及更大字体、窄屏/竖屏、所有品牌遥控器或不同输入法。导航抽屉与来源卡片已有专项继续保留，不据此宣称全应用的遥控器操作均完成验收。

## 最终回归

93 core + 28 app 状态/格式 + 107 Android TV 34 = 228 项通过。默认字体下全套日志 dialog-remote-final-all-tests.log（211.035 秒）；Debug/AndroidTest 构建、单测和 Lint 日志 dialog-remote-final-build.log。Lint 0 错误、23 警告，无新增警告。字体测试没有新增依赖或修改模拟器以外的系统配置。
