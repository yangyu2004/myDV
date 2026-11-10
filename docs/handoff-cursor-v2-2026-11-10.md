# myDV V2.0 光标增强 — 交接简报（2026-11-10 凌晨）

> 原始对话记录（50MB jsonl，Claude Code 会话）：`/Users/jiangyou/.claude/projects/-Users-jiangyou/fa61d6a1-871c-4d81-81e4-30eb5dffa5f6.jsonl`
> 本简报浓缩了全部关键结论，接手方读这份即可，不必啃原始记录。

## 一、任务

用户原话：「喜欢、作品收藏、关注历史这些核心功能都挺好的……就是点进去之后，在视频列表里移动光标时，还是不够显眼。现在只有一个变暗的效果……你得在视频框外面加粗一个显眼点的颜色，或者让它变得显眼一点。但得好看，不能乱七八糟的。」

- 当前版本已归档 **V1.5**（= git af2ced3，已装酷开C10投影仪实测）
- 把光标样式修好、构建装机验证后发布 **V2.0**

## 二、工程与构建

- 工程：`~/.gemini/antigravity/scratch/myDV/`（apktool/smali 二开，抖音TV版 myDV，包名 com.github.mytv.dv，基于官方 1.0.5）
- 构建：`bash scripts/build.sh`（一键编译+签名；密钥 `~/.mydv-signing/mydv-release-v2.jks`，密码在 `~/.mydv-signing/mydv.pass`，0600）
- 设备：酷开C10 投影仪 `adb connect 192.168.101.7:5555`（已连）
- 导航配方（验证过两次）：force-stop → `monkey -p com.github.mytv.dv -c android.intent.category.LAUNCHER 1` → sleep 9 → MENU(82) → sleep 1.2 → RIGHT(22)×3（0.6s 间隔）→ ENTER(23) → sleep 4 → 落在用户「羊羽」个人页作品 tab
- 键码：UP=19 DOWN=20 LEFT=21 RIGHT=22 ENTER=23 MENU=82 BACK=4

## 三、已确认的事实（勿重复踩坑）

1. **用户页「作品」子 tab 的网格对方向键完全无视觉响应**（三重实证：视觉模型判定无焦点状态 + 按右键像素 diff 零变化 + UP×3 像素零变化）。怀疑原因：grid item 的 clickable 是自定义 `y/s`（indication=null、interactionSource=null），可能不含 focusTarget，dpad 根本进不去网格。
2. **用户实测操作的是「喜欢」子 tab**（用户原话：「一开始我在收藏里来回切换，然后在喜欢里上下左右操作了多次」），他看到的「变暗」效果在那条链上，还没定位到。
3. 顶栏 5 个 tab = 首页/直播/搜索/用户/设置；用户页内 5 个子 tab = 作品/喜欢/收藏/关注/历史。
4. **z0 探针（Z0D）在「作品」tab 默认渲染时 0 次输出** → 作品 grid 不走 `n5/z0` 分发器。z0 的分发表：e=0/1→b.j、e=2/3→b.i、e=4→e2.m、e=5→e2.c、default→e2.l。
5. `b1/e` 构造点全项目共 10 处（搜 `Lb1/e;-><init>`）：已知 e=7（b.smali:14889，方法 b.j 内）=作品 grid item；e=8=纯展示卡；其他见 m0/i0.smali:4350(e=2)、l3/c.smali:1827(e=3)、z/g.smali:844、a0/e0.smali:313、b1/e.smali:2604(e=8自嵌套)、b1/c.smali:154(e=0)、n5/o0.smali:4626(e=4，直播页)。
6. **e2.i（n5/e2.smali:9930-10120）是焦点增强的移植蓝本**，完整模式已解码：
   - 焦点监听：`new-instance La0/z2; const/16 vN,0xb; invoke-direct {vN,v1,vN}, La0/z2;-><init>(Lf1/f1;I)V` → `Ly1/d;->t(Lt1/p;Lu6/l;)Lt1/p;`
   - 缩放：`Lx1/f;->g(Lt1/p;F)Lt1/p;`，FloatState 读 `Lf1/a3;->getValue()` → `Ljava/lang/Number;->floatValue()F`
   - 边框：`Lb1/i2;->j(JLf1/p;I)Lb1/x;`（色 `sget-wide La2/y;->b:J`，flags 0x6）
   - **Color long 禁止裸常量**（`const-wide -0x1` 会 AIOOBE 崩溃，色彩空间 ID 在低位），必须 `sget-wide La2/y;->d:J`（调色板白）或走 `a2/i0.d(J)J`
7. 之前三轮光标修改历史教训（详见记忆/工程 docs）：i2/m2 是设置页卡片不是视频卡；R8 混淆下按类名猜 UI 归属必错，要枚举全部同模式调用点+字符串实证。

## 三点五、codex 静态分析结论（已验收，2026-11-10 00:40）

> codex 派单（只读）产出，总管已核验插入点原文。原始过程日志：`~/.zongguan/logs/20261110-003057-81082-codex.log`

1. **「喜欢/收藏」与「作品」共用 b1/e e=7 分支**（smali/b1/e.smali:1473-2836）——与实机探针吻合（切入「喜欢」时 BJENT/BENT 输出，Z0D×0 不矛盾：b.j 有 z0 分发器之外的直接调用路径）。
2. **「变暗」效果根因 = Material Ripple 聚焦态**：`smali/a1/b.smali:104-112` toString 实证 `RippleAlpha(draggedAlpha=0.16, focusedAlpha=0.1, hoveredAlpha=0.08, pressedAlpha=0.1)`——用户看到的变暗就是 focusedAlpha=0.1 的 ripple，确实弱。
3. **增强插入点 = b1/e.smali:2505 之后**（e=7 分支 item modifier 链）。验收证据：2492-2498 行 `iget-wide v12, v15, Lb1/b0;->G:J`（边框色来自配置对象 G 字段）→ `Lb1/i2;->j(JLf1/p;I)Lb1/x;` 边框构造 → 2505 后接 alpha 修饰。改法：在此处覆盖边框色为显眼色（必须走 `sget-wide La2/y;->b/d:J`，禁裸 long）+ 参照 e2.i 蓝本加 `Lx1/f;->g` 缩放。
4. 参考锚点：`Lb1/r2;->a/b`（卡片内容包装链 b1/o2.smali:195/3124）、`a2/s0.k(Lc2/e;JFJI)V` + `a2/y.c(JF)J`（颜色×alpha 合成）、y1/b0.smali:234（现成焦点回调枚举 ordinal 分支）。

## 四、还欠什么

1. 定位「喜欢/收藏」子 tab 列表的真实渲染链（「变暗」效果在哪个方法）——**最新进展（00:35 左右）**：焦点链已打通：顶栏展开时按 DOWN = 收起顶栏+焦点落子标签行「作品」（放大+粉底可见）→ RIGHT×1 = 焦点移「喜欢」→ ENTER = 成功切入「喜欢」列表（网格整体换内容，s4→s5 diff 102 万像素）。切入瞬间探针仅 BENT×2 + BJENT×2 输出（Z0D/E2 系列/I2/CardTrace 全零）→ **「喜欢」列表渲染不走 z0、不走 e2.*、不走 i2，走的是 b.e/b.j 附近（BENT/BJENT 探针所在地）**。设备现停在「喜欢」tab、焦点仍在子标签行，下一步该按 DOWN 进网格做方向键 A/B。截图 /tmp/like_s0~s5.png。注意：两轮 logcat 均已停，需重开 `adb -s 192.168.101.7:5555 logcat -T 1`。
2. 移植 e2.i 焦点模式（scale≈1.12 + 白粗边框 6dp）到目标列表 item；若作品 grid 也要修，可能还得补 focusable。
3. 清理全部探针（`git diff` 可查，tag 名清单：BENT/BIENT/BJENT/E2CENT/E2LENT/E2MENT/Z0D/E2P×8/E2KENT/E2F/I2F/I2D/I2DF/17个z2霰弹/CardTrace/D0TAB/KFEED/VGATE/D4PLR/M2SET）。
4. 杀掉 nohup logcat（**pid 79217**，写 /tmp/mydv_probe_nav2.log）。
5. 构建 V2.0 → 装机像素验证 → versionName 升级 → commit（结尾加 `Co-Authored-By: Claude Code <noreply@anthropic.com>`）→ tag v2.0 + push → APK 备份 `~/Downloads/MYDV_backup/`。
6. 待用户拍板（勿自作主张）：①GitHub Release v1.0.5-mod2 换新 APK；②历史 Cookie filter-repo 强推。

## 五、红线

- 密码/key/客户真名不进任何简报；旧签名密钥+历史 Cookie 备份 `~/Downloads/MYDV_backup/myDV_pre-cleanup_2026-11-09/` 勿外传。
- 对外发布（GitHub Release/强推）必须先问用户。
- smali 插桩规矩：插在方法入口无条件位置、用死寄存器、const-string 只能 v0-v15、return-object 用于引用、别按类名猜归属。

## 六、相关文件

- 截图：/tmp/like_s0~s3.png（s2=顶栏展开、s3=按DOWN后）、/tmp/ab_A/ab_B.png（右键A/B，零差异）
- logcat：/tmp/mydv_probe_nav2.log（探针输出都在里面）
- 工程记忆：`~/.claude/projects/-Users-jiangyou/memory/mydv-mod-project.md`（全史）
