# MYDV 完整 Review 与修复（2026-11-09 夜间批次）

> 用户睡前委托：备份、预加载失效排查、收藏列表光标增强、全方位 bug 排查。
> 本文档汇总全部根因与改动。构建产物 dist/myDV-v1.0.5-mod.apk (MD5 319890f1...)。

## 0. 备份（已完成）

- 投影仪在装版本（03:19 安装，含上会话调试探针）已拉取：
  `~/Downloads/MYDV_backup/myDV_v1.0.5-mod_installed_2026-11-09_review前备份.apk`
  MD5 `bc04c234608ee453432a917e84428569`（与当时 dist 一致）
- 回滚命令（如新版本炸）：`adb -s 192.168.101.7:5555 install -r ~/Downloads/MYDV_backup/myDV_v1.0.5-mod_installed_2026-11-09_review前备份.apk`

## 1. 视频预加载"设置未生效"——根因与修复（已改码，待装机）

**根因：预加载与播放走的是两条不同的 URL 选择链，缓存 key 对不上。**

- 播放端 `n5/d4`（FEED 播放 Composable）：读清晰度设置 → 在 `Video.bitRate` 里按
  `gearName` 匹配 480/720/1080 → 取该码率 `playAddr.urlList`（douyin.com 且非 douyinvod）；
  匹配不到才 fallback 到 `Video.playAddr`。最终兜底 `urlList.first()`。
- 预加载端 `VideoPreloadHelper.getPlayUrl`：不看清晰度，直接 `Video.playAddr`，
  BitRate 只是最后 fallback。
- 两者首选来源不同（BitRate 按清晰度 vs playAddr 默认）→ 预加载缓存的数据
  播放时永远命中不了 → **预加载白干**，体感"设置没生效"。
- 附：实机日志证实预加载功能本身在跑（03:22-03:26 "Already cached" 持续输出）；
  用户当时在收藏短列表（2-3 条）反复播放，1/3/5 条设置在短列表天然无差异。

清晰度设置持久化：SharedPreferences `"video_resolution"`（"auto"/"1080p"/"720p"/"480p"），
q5/p 构造时读入、coil3/d lambda 写回——预加载直接读同一 key。

**改动**：
1. `smali/o5/d0.smali`：新增 `getVideoResolution()`（prefs 读取，null 安全回 "auto"）。
2. `smali/com/github/mytv/dv/helper/VideoPreloadHelper.smali`：
   - 新增 `selectUrlByQuality(Aweme)`：复刻播放端完整链（清晰度→gearName 匹配→
     该码率 urlList 过滤→first 兜底），全部空安全防御。
   - `getPlayUrl` 开头插入调用（用尚未占用的 v1，命中直接返回，miss 走原逻辑）。
   - `preloadNext` 加观测日志 `preloadNext count=N`（.locals 4→6，实机可 logcat 验证生效条数）。

## 2. 收藏列表光标不突出——根因与修复（已改码，待装机）

**根因（fork 排查）：上会话的"1.25f 缩放"实际落在清晰度选项卡上，视频卡片从未有缩放。**

`n5/i2` 三个分支：e=0 清晰度卡（1.25f 在这）/ e=1 视频卡A（有边框骨架，上会话 8dp 落点）/
e=2 视频卡B（**无任何聚焦反馈**）。收藏视频有实体，大概率走 e=1，但静态无法闭环，
装机一次 logcat 即可判定。

**改动**（`smali/n5/i2.smali` e=1 分支 border 调用处）：
- 聚焦判定（边框宽≥2dp 即聚焦态）时把边框颜色覆盖为**亮白**（-1L），常态保持主题色。
- 边框宽度维持上会话 8dp。8dp 白边框对比"灰色 1dp"差异显著，遥控器可视距离清晰可辨。
- 插入 `CardTrace` 日志：进收藏列表后 `adb logcat -s CardTrace` 有输出=e=1（修复已生效）；
  无输出=走 e=2（下轮给 e=2 补骨架）。
- 详见 docs/review-cursor-userpage-2026-11-09.md。

## 3. 全方位 bug 排查结论（fork 排查，详见 docs/review-bugs-2026-11-09.md）

### 已修：Bug A 返回键串页（h.d 单字段三重语义）

- 串页路径 1：收藏→点视频→FEED→抽屉切首页→按返回被劫持回收藏。
- 串页路径 2：收藏→点用户→用户页（d 被无条件覆盖）→点视频→返回链彻底错乱。
- 修复（4 处）：
  - `q5/h` 新增静态一次性标志 `modKeepSource`；
  - `e(Lq5/l)` 开头：标志为真则消费掉跳过清理；否则目标≠FEED 时 `d=null`
    （抽屉/顶栏正常切 Tab 自动清来源，路径 1 消除）；
  - `q5/g.f()`（点视频）：写 d 增加"当前≠PROFILE"保护 + 真实记录时才置标志
    （条件翻转结构，汇合点寄存器类型统一，规避 VerifyError）；
  - `q5/g.g()`（点用户）：无条件写改为"当前≠PROFILE 才写" + 同款条件置标志。
- 寄存器复核：f 用 v3（插入点前未活）、g 用 v4（588 行才首次引用赋值，安全）、
  e 用 v0（三路径汇合前统一置 int）。

### 判定为原版设计，未改（需用户拍板）

- **抽屉 5 秒自动收起**：q5/j.smali:488 `delay(5000)`——可见&&非固定&&无交互才收起，
  是原版防遮挡设计。上会话 DrawerTrace 探针抓到的正是它，结案。若嫌急可改 delay 或禁用，
  等用户决定。上会话调试探针已清理（a0/b、n5/n 还原）。
- FEED 列表重复 prepend：原版"点谁谁开头"模式，影响轻微，不动。

### 其余复核过无问题

返回链分支顺序、菜单键开抽屉、弹幕与抽屉状态无交叉、直播页顶栏独立状态。

## 4. 验证状态

- [x] apktool 构建通过，签名产物 MD5 319890f1ad275094906d46df81c882cb
- [x] 全部插桩点寄存器/汇合类型人工复核（教训一/二规避）
- [ ] **实机安装+启动验证（教训：smali 改动必须实机验证，构建成功≠运行成功）——等用户醒来一键确认**
- [ ] 收藏→播放→返回→回收藏页（路径 2 修复验证）
- [ ] FEED→抽屉切首页→返回→应双击退出而非跳收藏（路径 1 修复验证）
- [ ] 设置预加载 1/3/5 → 翻页 → `logcat -s VideoPreloadHelper` 应见 `preloadNext count=N`
- [ ] 收藏列表聚焦白色边框实机确认 + `logcat -s CardTrace` 判定分支归属

## 附：本次改动文件清单

| 文件 | 改动 |
|---|---|
| smali/o5/d0.smali | +getVideoResolution() |
| smali/com/github/mytv/dv/helper/VideoPreloadHelper.smali | +selectUrlByQuality()、getPlayUrl 插桩、preloadNext 日志、.locals 4→6 |
| smali/n5/i2.smali | e=1 边框聚焦亮白覆盖 + CardTrace 探针 |
| smali/q5/h.smali | +static modKeepSource 字段、e() 清理逻辑 |
| smali/q5/g.smali | f()/g() 条件记录来源 + 条件置标志 |
| smali/a0/b.smali、smali/n5/n.smali | 还原上会话 DrawerTrace 调试探针（git checkout） |
