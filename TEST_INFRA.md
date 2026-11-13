# E2E Test Infra: myDV 投影仪端稳定性修复与解码器策略升级

## Test Philosophy
- Opaque-box, requirement-driven, and hardware-aware.
- Methodology: Category-Partition + BVA + Pairwise + Workload Testing + ADB Real-Device Automation.

## Feature Inventory & Test Mapping
| # | Feature | Source | Tier 1 (Unit/Feature) | Tier 2 (Boundary/Error) | Tier 3 (Integration/Pairwise) | Tier 4 (Real-World ADB) |
|---|---------|--------|:---------------------:|:-----------------------:|:-----------------------------:|:-----------------------:|
| 1 | 写操作防掉登与重试 | R1 | ✓ (5 tests) | ✓ (5 tests) | ✓ (2 tests) | ✓ (ADB 双击点赞/长按收藏) |
| 2 | 会话注销读复核 | R1 | ✓ (5 tests) | ✓ (5 tests) | ✓ (2 tests) | ✓ (会话留存验证) |
| 3 | POST 签名与参数校验 | R1 | ✓ (5 tests) | ✓ (5 tests) | ✓ (2 tests) | ✓ (网络请求正常响应) |
| 4 | WebView 旧内核加固 | R2 | ✓ (5 tests) | ✓ (5 tests) | ✓ (2 tests) | ✓ (ADB 导航至扫码窗口) |
| 5 | 自适应内存/磁盘缓存 | R2 | ✓ (5 tests) | ✓ (5 tests) | ✓ (2 tests) | ✓ (实机播放 dumpsys meminfo) |
| 6 | 双流模型区分 | R3 | ✓ (5 tests) | ✓ (5 tests) | ✓ (2 tests) | ✓ (流切换播放) |
| 7 | 解码策略与选流 | R3 | ✓ (5 tests) | ✓ (5 tests) | ✓ (2 tests) | ✓ (策略切换) |
| 8 | MediaCodecList 动态探测 | R3 | ✓ (5 tests) | ✓ (5 tests) | ✓ (2 tests) | ✓ (海思芯片特性匹配) |
| 9 | 软解优先注入 | R3 | ✓ (5 tests) | ✓ (5 tests) | ✓ (2 tests) | ✓ (软解模式播放) |
| 10 | 解码异常即时降级 | R3 | ✓ (5 tests) | ✓ (5 tests) | ✓ (2 tests) | ✓ (降级 Toast 验证) |
| 11 | 8秒首帧看门狗降级 | R3 | ✓ (5 tests) | ✓ (5 tests) | ✓ (2 tests) | ✓ (超时自动降级) |
| 12 | 解码策略设置 UI | R3 | ✓ (5 tests) | ✓ (5 tests) | ✓ (2 tests) | ✓ (遥控呼出设置并选中) |
| 13 | 参数化打包 (v243) | R4 | ✓ (5 tests) | ✓ (3 tests) | ✓ (1 test) | ✓ (aapt badging 校验) |
| 14 | 覆盖升级保护凭据 | R4 | ✓ (5 tests) | ✓ (3 tests) | ✓ (1 test) | ✓ (install -r 校验) |
| 15 | ADB 遥控按键模拟 | R4 | ✓ (5 tests) | ✓ (5 tests) | ✓ (3 tests) | ✓ (点赞/收藏/切视频全流程) |

## Test Architecture
- **Unit & Local Integration Tests**:
  - Command: `export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home && ./gradlew :core:test :app:testDebugUnitTest`
- **Build & Packaging Verification**:
  - Command: `export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home && ./gradlew :app:assembleRelease -Pmydv.versionCode=243 -Pmydv.versionName=2.4.3`
  - Certification check: `keytool -printcert -jarfile app/build/outputs/apk/release/app-release.apk`
- **ADB Real-Device E2E Suite**:
  - Target: `192.168.101.7:5555`
  - Install: `adb -s 192.168.101.7:5555 install -r app/build/outputs/apk/release/app-release.apk`
  - Validation script: automated keyevent execution and dumpsys inspection.
