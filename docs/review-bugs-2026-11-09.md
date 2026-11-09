# 交互逻辑 Bug 审查（2026-11-09，只读 review）

> 范围：抽屉自动关闭、返回栈、焦点、FEED/列表互切。只读审查，未改任何文件。
> 已知修复不重复：收藏返回来源页、隐形Tab吃焦点、光标增强、方向键崩溃。

## 结论：确认 1 个真 bug（返回键串页），1 个低危疑似；「抽屉自动关闭」查明为原版 5 秒设计，非 bug。

---

## Bug A（确认，中严重度）：h.d 单字段三重语义冲突 → 返回键串页

`q5/h.d`（来源 Tab 记录，普通字段非 StateFlow）被三个写入方、两类语义共用：

| 写入方 | 场景 | 行为 |
|---|---|---|
| `q5/g.g(Author)`（原版，点用户头像） | 跳用户页 | **无条件** `h.d = 当前Tab`（smali/q5/g.smali:477） |
| `q5/g.f(Aweme)`（MOD，点视频） | 跳 FEED | 当前Tab≠FEED 时 `h.d = 当前Tab`（q5/g.smali:529） |
| `n5/m` 返回步骤4（MOD） | FEED 上按返回 | 消费后 `h.d = null`（n5/m.smali:128） |

消费方：
- `n5/m` 步骤1（n5/m.smali:90）：当前Tab==用户页(h) 且 `k.r.value` 非空 → 清搜索状态后 `当前Tab = h.d`
- `n5/j`（n5/j.smali:141）：另一处事件处理，**无条件** `当前Tab ← h.d`
- `n5/m` 步骤4（n5/m.smali:123-128）：FEED 上按返回 → 回 `h.d` 并清空

### 串页路径 1（切 Tab 残留）
收藏页 → 点视频 → FEED（h.d=收藏）→ **抽屉/顶栏切到首页** → 按返回（用户意图：退出 App）→
步骤4 条件成立（当前Tab==FEED 且 h.d=收藏 非空）→ **被劫持跳回收藏页** → 需再按一次返回回首页、再双击才退出。

### 串页路径 2（点用户覆盖点视频记录）
收藏页 → 点用户 → 用户页（h.d=收藏，g() 无条件写）→ 用户页里点视频 → FEED
（**h.d 被覆盖为「用户页」**，f() 只保护了「当前==FEED」场景）→ 返回 → 用户页 →
返回（若此时 `q5/k.r.value` 为空，步骤1 失效）→ 步骤3 直跳首页 → 返回（步骤4 触发）→
**跳回用户页** → 返回 → 首页 → …返回顺序完全错乱，且收藏页永远回不去。

### 证据
- `q5/g.smali:473-477`（g(Author) 无条件写，无 !=FEED 保护）:
  ```smali
  iget-object v1, v0, Lq5/h;->b:Li7/g0;
  invoke-virtual {v1}, Li7/g0;->getValue()Ljava/lang/Object;
  move-result-object v1
  check-cast v1, Lq5/l;
  iput-object v1, v0, Lq5/h;->d:Lq5/l;      # 无条件覆盖
  ```
- `n5/m.smali:121-129`（步骤4 只看「当前Tab==FEED && h.d 非空」，h.d 可能是任意旧值）:
  ```smali
  :cond_check_exit
  iget-object v3, v0, Lq5/h;->d:Lq5/l;
  if-eqz v3, :cond_exit_orig
  iget-object v4, v0, Lq5/h;->b:Li7/g0;
  invoke-virtual {v4, v3}, Li7/g0;->h(Ljava/lang/Object;)V   # 直接跳旧来源
  const/4 v3, 0x0
  iput-object v3, v0, Lq5/h;->d:Lq5/l;
  ```

### 建议修法（一处改动覆盖两条路径）
在 `q5/h.e(Lq5/l)`（Tab 切换 setter，q5/h.smali:164-191）里加：
**若目标 Tab ≠ `q5/l.e`（FEED）则同时 `d = null`**。
- `f()`/`g()` 都是「先写 d，再调 e(FEED)」→ e(FEED) 不清，来源记录保留 ✓
- 所有正常切 Tab（抽屉/顶栏/返回步骤3）都经 e() → 自动清理 ✓
- `n5/m` 步骤4/`n5/j` 消费路径用 `g0.h()` 直写 b、绕过 setter → 不受影响 ✓
- 顺带修掉 g() 在 FEED 里点用户也覆盖的问题（e(h) 会清掉旧值再写新值？不——g() 是先写 d 再切用户页。若 e() 在 p1≠FEED 时清 d，g() 的写入会被 e(h) 立即清掉！**g() 需要改为先切页后写 d，或 e() 的清理条件排除用户页**。落地时二选一，建议 g() 改为「先 e(h) 再写 d」保持 f() 原顺序不变。）

---

## Bug B（低危，疑似原版设计）：FEED 列表重复 prepend 不去重

`q5/g.f` 每次点视频：`feedList = listOf(该视频) + 旧列表`（`g6/k.z0` 合并，q5/g.smali:432-441），
播放索引重置 0（e.f 置 0）。不去重 → 反复点同一视频会在 FEED 流头部重复堆积，上/下翻页会再次刷到同一视频。
判断：原版 Compose 常见 pattern（点谁谁开头），影响轻微，**建议不动**；若要修，prepend 前按 awemeId 过滤旧列表即可。

---

## 「抽屉自动关闭」：原版 5 秒设计，非 bug（上会话探针已定位到根因）

完整链路（实机日志 03:20 三次触发与代码对上）：

1. `q5/j.invokeSuspend` e=2 分支（q5/j.smali:422-544，由 `n5/d4` 播放页 Composable 构造 `remember`）：
   ```kotlin
   if (flowG.value && !p2 && !flowH.value) {
       delay(5000)                    // q5/j.smali:488  const-wide 0x1388
       if (!flowH.value) flowG.value = false   // :544  v8.setValue(FALSE)
   }
   ```
   即：可见 && 非固定模式 && 无后续交互 → **5 秒后自动隐藏**。
2. flowG 变化被 `n5/j0`（e=1）收集 → `n5/n.invoke` → pswitch_18 → `q5/h.e = FALSE`（n5/n.smali:866-877）→ 全局抽屉关闭。

**重要澄清**：`n5/n.smali` 有两个 Boolean 分支，语义完全不同：
- **pswitch_18**（文件 847 行 check-cast 处）→ `q5/h.e` = **抽屉开关**（上会话 DrawerTrace 插桩在此，位置正确 ✓）
- **pswitch_12**（文件 614 行）→ `q5/p.f(Z)` = **弹幕开关**（写 StateFlow + SharedPreferences `"danmaku_enabled"`，q5/p.smali:1353-1416）。排查弹幕问题时别再混淆。

若用户仍觉得 5 秒收起太急，可选方案（属行为变更，需用户拍板）：
- a) delay 5000 → 10000+（拖长）
- b) 抽屉展开事件重置该协程（展开即重新计时）
- c) 直接禁用此自动收起（风险：顶栏/信息条常驻遮挡播放画面，原版设计有它的道理）

---

## 检查过、确认无问题

- `n5/m` 返回链分支顺序：用户页清搜索 → 关抽屉 → 非首页回首页 → FEED 回来源 → 双击退出，逻辑自洽。
- `q5/h.f()`（菜单键开抽屉）：计数自增 + e=TRUE，正确。
- 弹幕 StateFlow（q5/p.f）与抽屉 StateFlow（q5/h.e）无交叉读写。
- 直播页（n5/o0.c）顶栏用独立 `remember{true}` 状态，与主抽屉无联动污染。

## 遗留待实机验证（承接上会话审计文档）

- 抽屉打开后焦点是否自动落 Tab 行（`n5/d0.e` 修复的潜在副作用）。
- `q5/k.r`（用户页返回步骤1 的条件）何时为空——决定串页路径 2 的触发频率，可在实机复现时用 hprof/logcat 验证。

## 附：修改建议涉及文件清单（本次未改）

| 文件 | 改动 |
|---|---|
| `smali/q5/h.smali` `e(Lq5/l)` | 加「目标≠FEED 时 d=null」（注意 g() 顺序联动，见上） |
| `smali/q5/g.smali` `g(Author)` | 改为「先 e(h) 后写 d」 |
| （可选）`smali/q5/j.smali:488` | delay 5000 调整（需用户拍板） |
