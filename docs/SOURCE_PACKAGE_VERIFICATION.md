# 源码 ZIP 独立构建验收

本轮验证交付 ZIP d2a10a9e69dcc6e44fffdb6258e100765f010d31a71389e57031c2e841e2889c。先校验 SHA-256 与 ZIP CRC，再解压到新的 work/source-package-verification/myDV-kotlin-rebuild；保留 gradlew 可执行位。新目录没有 local.properties、模块 build 目录或项目 Gradle 缓存，不拷贝原工程的任何未打包文件。

## 实际执行

使用包内 ./gradlew；首次从 services.gradle.org 下载 Gradle 8.11.1，并由 wrapper 的 distributionSha256Sum 校验。环境提供 JDK 17、ANDROID_HOME 指向现有 SDK 35、GRADLE_USER_HOME 指向已有 Maven 依赖缓存。命令包含 :core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease :app:lintDebug --no-daemon。

构建成功，耗时 2 分 21 秒，102 项任务实际执行。103 项 core + 30 项 app JVM 测试通过，零失败/错误/跳过；Debug/Unsigned Release APK 生成，Lint 0 错误、23 警告。没有在这个目录重复设备测试，也没有启动模拟器。

日志 source-package-build.log，机器结果 source-package-verification.json，DEX 清单比较 source-package-dex-inventory.json 保存在任务 work/rebuild-evidence。生产源码 77 个 Kotlin 文件的声明名抽查未见单字符类/函数名；这不是完整语法检查或阿里规范认证。

## 可复现性的准确边界

这是源码交付自包含和新目录构建验证，不是从零下载全部依赖；现有 Maven 缓存和 SDK 被复用。原始增量构建与解压后的全量构建 APK 哈希不同，不能宣称字节级可复现。

Debug 两包类集合相同（28,592 类）、方法引用总数相同；Release 两包类集合相同（28,586 类）、方法引用总数及全体字符串集合相同。Debug 多个 DEX 与签名条目不同；Release classes3.dex 与 assets/dexopt/baseline.prof 不同。类/字符串集合一致不证明所有方法字节码完全等价，差异原因没有进一步定论。本轮没有用新包替换已经过设备验证的交付 Debug APK。

后续源码 ZIP 只追加本验收文档/进度说明，业务、测试和构建文件与本次解压输入逐字节一致。若业务或构建文件再变更，应重新依据变更范围验证；不把本次结果无限沿用。
