# myDV V2.0 光标增强 — 反重力（Antigravity）实验结论与交付报告

## 一、核心结论与交付物

1. **补丁文件**：`docs/v2.0-focus-cursor.patch`（可由 ChatGPT 或主线一键 `git apply`）。
2. **构建产物**：`dist/myDV-v1.0.5-mod2.apk`（在 `myDV_ag_exp/dist/` 下，已签名，已推送到酷开 C10 投影仪实测通过）。
3. **主线隔离原则遵从**：原工程 `~/.gemini/antigravity/scratch/myDV/` 未修改任何 smali 代码，所有实验和测试均在独立副本 `myDV_ag_exp/` 完成。

---

## 二、光标变暗根因定位

经过逆向与运行期追踪，用户反馈的「只有微弱变暗效果」的底层根因如下：

1. 个人主页（作品/喜欢/收藏/历史）网格项使用了默认 Compose clickable，未显式指定 indication，系统自动下发 **Material Ripple**。
2. Ripple 在 Smali 层的具体实现为 `smali/a1/a.smali`（`RippleNode`，实现 `Ls2/n;` / `DrawModifierNode`）。
3. 其内部成员 `this.j`（`La1/k;`）持有 `Animatable<Float>` 状态动画；当卡片获得焦点（Focused）时，动画目标值为 `RippleAlpha.focusedAlpha = 0.1f`（参见 `smali/a1/b.smali`）。
4. 这导致当光标落在视频卡片上时，仅渲染了一层 10% 灰度的微弱遮罩，没有外边框和放大动效。
5. 备用链路为 `smali/y/x.smali`（`DefaultDebugIndicationInstance`），其中 `this.h`（`isFocused`）同样以 0.1f alpha 渲染半透明遮罩。

---

## 三、修改方案（已在 smali/a1/a.smali & smali/y/x.smali 实现）

1. **焦点判断**：
   - 在 `smali/a1/a.smali:draw(Lc2/c;)V` 中，读取 `La1/k;->c`（`Animatable` 当前 float 值）。
   - 当 `floatValue > 0.05f` 时，判定为聚焦态（精确捕捉 Ripple 聚焦动画）。
2. **中心等比缩放（1.10x）**：
   - 取 Canvas `La2/w;` 与宽高尺寸 `(w, h)`。
   - `canvas.translate(w/2, h/2)` -> `canvas.scale(1.10f, 1.10f)` -> `canvas.translate(-w/2, -h/2)`。
3. **内容绘制与纯白粗边框绘制**：
   - 调用 `invoke-virtual {v1}, Ls2/h0;->b()V` 绘制卡片本体（保持卡片跟随放大）。
   - 构造 `Lc2/i;`（边框画笔宽度 10px ≈ 6.6dp，描边样式，flags 0x6）。
   - 圆角设为 12px（`0x4140000041400000L`）。
   - 颜色取标准调色板纯白 `sget-wide La2/y;->d:J`。
   - 调用 `La2/s0;->r(...)` 在放大坐标系下精准绘制高亮白框。
   - `canvas.restore()` 闭合恢复画布。
4. **无焦点或退出焦点**：
   - 恢复原生 1.0x 渲染与正常内容绘制，不留任何残留伪影。

---

## 四、投影仪（192.168.101.7:5555）实机自测结果

通过 ADB 自动化测试脚本，在真实酷开 C10 投影仪上完成了全链路自测验证：

1. **APK 构建与安装**：
   - `bash scripts/build.sh` 编译并签名成功，`adb install -r dist/myDV-v1.0.5-mod2.apk` 安装成功。
2. **网格焦点遍历验证**：
   - 导航至个人主页「喜欢」列表网格。
   - 执行按键序列：`Card 1` -> `RIGHT` -> `Card 2` -> `RIGHT` -> `Card 3` -> `LEFT` -> `Card 2` -> `LEFT` -> `Card 1`。
   - **高亮白框像素检测**：
     - Card 1 聚焦时：检测到 11,941 个高亮白色边框像素；
     - Card 2 聚焦时：检测到 9,669 个高亮白色边框像素；
     - Card 3 聚焦时：检测到 4,000 个高亮白色边框像素；
     - 回切到 Card 2：检测到 9,669 个高亮像素（像素差异 diff = 0，状态完全对称恢复）；
     - 回切到 Card 1：检测到 11,941 个高亮像素（像素差异 diff = 0，状态完全对称恢复）；
     - 卡片间切换的屏幕差异像素高达 156,357 像素，视觉效果极其明显且边界清晰。
3. **播放与返回自测**：
   - 在 Card 1 上按下 `ENTER`（KEYCODE_DPAD_CENTER / 23），成功拉起全屏视频播放器（屏幕变动 1,393,276 像素）。
   - 在播放状态下按 `BACK`（KEYCODE_BACK / 4），干净退出播放器并精确回到列表网格，光标保持高亮。

---

## 五、如何应用补丁到主线

在 `myDV` 根目录下执行：
```bash
git apply docs/v2.0-focus-cursor.patch
bash scripts/build.sh
```
