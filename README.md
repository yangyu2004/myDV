# myDV (抖音 TV 版) - v1.0.5 经典版二开定制版

> **项目说明与声明**：  
> 本项目为 **myDV（抖音 TV 客户端）v1.0.5 经典版本的二次开发定制版本（二开）**。  
> 原项目地址：[mytv-android/myDV](https://github.com/mytv-android/myDV)（致敬原作者）。  
> 
> **二开背景**：  
> 官方在后续版本中进行了较大重构，但不少 TV/投影仪用户更偏爱 v1.0.5 极其纯净、轻量且直观的经典交互架构。然而原版 v1.0.5 存在菜单按键冲突、刷视频黑屏缓冲、喜欢接口失效、缺少收藏功能等痛点。本项目在完全保留 v1.0.5 经典界面与轻量架构的前提下，进行了深度逆向重构与功能补完。

---

## 🌟 二开核心定制特性

### 1. 抽屉导航按键彻底拦截（解决快进/快退冲突）
- **痛点**：原版按菜单键唤出顶部抽屉后，按左右键切换 Tab 时会透传给底层的短视频播放器，导致视频疯狂快进/快退。
- **改进**：在 Compose 界面的按键回调与抽屉状态处理中拦截事件（相关代码位于 `smali/n5/`；返回键处理见 `n5/m.smali`）。在抽屉展开时，`DPAD_LEFT` (21) 与 `DPAD_RIGHT` (22) 专职用于切换抽屉 Tab，并直接消费返回 `true`，**彻底杜绝事件透传至底层播放器**；按 `DOWN` (20)、`CENTER` (23) 或 `ENTER` (66) 确认选择并收回抽屉；按 `BACK` 仅关闭抽屉，交互逻辑符合大屏直觉。

### 2. 视频无缝预加载即切即播（消除黑屏缓冲）
- **痛点**：每次切视频都要等待短暂加载，体验卡顿。
- **改进**：在“设置”页中新增「**预加载设置**」选项：
  - 支持配置预加载数量：**1 / 3 / 5**（默认 3）。
  - 底层基于 AndroidX Media3 `SimpleCache`（200MB 空间，采用最近最少使用 Least Recently Used 自动淘汰机制）与 `CacheDataSource.Factory`，在用户播放当前视频时，多线程异步静默预下载后续 N 条短视频的数据分片，并建立统一流媒体缓存；切视频时直接命中本地零延迟磁盘缓存，实现真正的**无缝即切即播**。

### 3. 修复个人中心“喜欢”功能
- **痛点**：原版喜欢列表加载异常或错调作品接口。
- **改进**：修复 ViewModel 模式路由参数，正确走官方喜欢列表接口 `/aweme/v1/web/aweme/favorite/`，并补全 User Profile 异步获取时序，点赞喜欢内容稳定呈现。

### 4. 新增短视频“收藏”网格与播放
- **痛点**：原版个人中心仅有作品和关注，电视端最常用的收藏夹缺失。
- **改进**：完整实现官方 Web 收藏接口 `/aweme/v1/web/aweme/listcollection/` 协议解析，增加分页游标（cursor）支持；在个人中心以短视频海报网格展示，遥控器点击任意项直接全屏开播。

### 5. 剔除“粉丝”标签
- **改进**：电视与投影仪场景下粉丝列表完全无实际价值，将原位置彻底移除，由“收藏”原位替换，界面整洁聚焦。

### 6. 独立包名新旧双开共存与 Manifest 安全加固
- **改进**：默认构建为独立应用包名 `com.github.mytv.dv.v2`（桌面名称 **`myDV v2`**，`versionCode=220`、`versionName=2.2`，支持通过环境变量 `MYDV_APP_ID` / `MYDV_APP_LABEL` 自定义），同步隔离 `FileProvider`、`androidx-startup` 与自定义广播权限命名空间，安装测试时**绝不覆盖或影响设备上原有的 `com.github.mytv.dv` 旧版及登录态**；同时关闭 `android:allowBackup="false"` 并移除无用的 `REQUEST_INSTALL_PACKAGES` 权限。

---

## 📥 安装与部署

自建签名产物默认输出为 `dist/myDV-v2.2.apk`（独立包名 `com.github.mytv.dv.v2`，可与原版/旧版 `myDV` 并存双开；请勿公开二次分发原包资产或重打包 APK）：

### 安装方式：
1. **U 盘安装**：将本地构建生成的 `dist/myDV-v2.2.apk` 存入 U 盘，插到电视/投影仪上通过文件管理器安装，桌面将新增独立的 **`myDV v2`** 图标，原有 `myDV` 不受影响。
2. **ADB 远程安装**：
   ```bash
   adb connect <电视IP>:5555
   adb install -r dist/myDV-v2.2.apk
   ```

---

## 🛠️ 本地编译与构建

项目保留了逆向补丁构建脚本与工程结构，供个人学习研究在本地自行构建验证：

### 环境依赖
- **Java Runtime**：JDK 17 或以上
- **Android SDK Build-Tools**（必需；脚本会自动检测 `ANDROID_SDK_ROOT` / `ANDROID_HOME` 及常见路径中的 `zipalign` 与 `apksigner`，缺失时构建失败）
- **Python 3**（用于多 DEX 整合与二进制 AXML Manifest 补丁）
- **Apktool 2.10.0**（脚本自动缓存至 `${MYDV_CACHE_DIR:-~/.cache/mydv}/apktool_2.10.0.jar` 并强制校验官方 SHA-256）

### 构建前置
1. **基础包**：准备原版 `myDV_v1.0.5` APK 并放置为 `base/base.apk`（原包文件不入库）。
2. **签名密钥**：自行生成 keystore（不入库），脚本按以下顺序读取：
   - 密钥路径：环境变量 `MYDV_KEYSTORE`，默认 `~/.mydv-signing/mydv-release-v2.jks`
   - 密钥密码：环境变量 `MYDV_KS_PASS`，默认读取 `~/.mydv-signing/mydv.pass`
   ```bash
   keytool -genkeypair -keystore ~/.mydv-signing/mydv-release-v2.jks -alias mydv \
     -keyalg RSA -keysize 4096 -validity 10950 -storetype PKCS12
   ```

### 构建步骤
```bash
git clone https://github.com/yangyu2004/myDV.git
cd myDV

# 执行一键构建脚本（自动汇编全部 classes*.dex、加固 Manifest、注入基础包、对齐并签名校验）
./scripts/build.sh
```
签名验证通过后，构建产物将输出至：`dist/myDV-v2.2.apk`；签名或验证失败不会覆盖上一次的产物。

### 离线回归测试
Python 3.10+ 环境需安装 `requests` 和 `gmssl`（API 脚本依赖）。以下测试使用合成数据和模拟请求，不访问抖音、不读取真实签名密钥：
```bash
python3 -m unittest discover -s tests -v
```
这些测试不替代电视实机验收（模拟器冒烟可执行 `bash scripts/emulator_test.sh`，或无真机时执行 `MYDV_AUTO_AVD=1 bash scripts/emulator_test.sh` 自动拉起并回收独立 Android TV 模拟器，全程覆盖五大顶栏页与预加载设置并校验 PID 存活与 `logcat -b crash` / `myDV_CRASH` 零崩溃）。

---

## 📄 声明

1. 本仓库仅作为个人大屏无障碍交互研究、逆向兼容性分析与本地构建补丁的技术学习记录，不包含任何商业用途或变现行为。
2. 原版 `myDV` 应用并未以开源许可证授权二次开发或重打包分发（参见上游作者在 Issue #1 中的声明）。请勿将原包二进制/反编译资产或重打包 APK 用于商业用途或公开二次分发；相关应用资产、服务接口及内容权利均归各自原权利人所有。
