# MiniCPM Faster Android SDK 封装与交接

交接基线为 MiniCPM-Edited-faster，App 版本名 2.6。SDK 文件使用 faster 分支标识，每次交付以 SHA256SUMS.txt 标识具体二进制。本文中的相对路径均从解压后的根目录计算。

## 1. 拿到包后先做什么

- 接入方直接取 `sdk-demo/libs/minicpm-faster-arm64-v8a.aar`。拷到普通宿主的 `app/libs/`，照抄 `sdk-demo/build.gradle.kts` 的 dependencies 以及 ABI 和 noCompress 设置。不要同时引入旧版 AAR 或相同包名的源码模块。
- 负责维护 SDK 的同事保留整个交接 ZIP。它包含构建所需的 Android 源码、知识库、原生依赖、Gradle Wrapper、校验脚本及独立 Demo。原始小说、离线知识库制作工具、测试集、签名文件和构建缓存不在交接 ZIP 中。完整开发和原 App 测试请用原 faster 工程。
- 在 Windows 上解压到较短的英文目录。运行 `Get-FileHash .\sdk-demo\libs\minicpm-faster-arm64-v8a.aar -Algorithm SHA256`，与解压目录的 SHA256SUMS.txt 对比。外层 sdk-release 目录的同名文件另含 ZIP 本身的校验值。

## 2. 配置与一键复现

使用 JDK 21、Python 3.12、Android SDK Platform 36.1、NDK 27.0.12077973、SDK CMake 4.1.2。构建机已装 Build Tools 36.0.0、36.1.0、37.0.0。Wrapper 锁定 Gradle 9.5.0，AGP 9.3.2，Java 源码兼容级别 11。Python 打包脚本只用标准库。首次构建需能访问 Gradle 和 Maven 仓库，并在 Android Studio 的 SDK Manager 安装及接受相关组件许可。

在根目录打开 PowerShell。请预先将 `JAVA_HOME` 指向 JDK 21。下面的示例使用 Android SDK 的默认安装目录。

```powershell
& "$env:JAVA_HOME\bin\java.exe" -version
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
python --version
python .\scripts\package_faster_sdk.py
```

Python 不在 PATH 时可使用 Windows 的 `py -3.12 .\scripts\package_faster_sdk.py`。已有 Wrapper、JDK 和 Maven 依赖缓存时可加 `--offline`。脚本先校验 SDK 自带的 KleidiAI v1.24.0 源码包，再解压到本工程的 .gradle 缓存。无需旧版端侧工程。工具链与依赖缓存未打入交接包。

打包时会扫描 AAR、示例 APK 和交接 ZIP 中的本机路径。发现本机目录时，请修正生成来源后重新打包。只有命令退出码为 0 且最后打印 **SDK_VERIFIED** 才可交付。脚本更新 sdk-demo/libs 中的同名 AAR 和 sdk-release 中的固定文件，发版前另存上次交付。失败时不要把遗留的旧文件当成本次结果。

| 输出 | 用法 |
| --- | --- |
| `sdk-release/minicpm-faster-arm64-v8a.aar` | 给 Android 宿主集成 |
| `sdk-release/MiniCPM-faster-handoff.zip` | 给接班同事，包含可重编译源码与 AAR |
| `sdk-release/verification.json` | 数据集指纹、资源清单、二进制校验值、ABI 和验证边界 |
| `sdk-release/SHA256SUMS.txt` | 交付文件的 SHA-256 |
| `sdk-demo/build/outputs/apk/debug/MiniCpmFasterDemo-debug.apk` | 供本地安装测试，非正式发布包 |

## 3. 从端侧 App 到 SDK 的实际改动

1. 根工程 settings.gradle.kts 保留 :app 并加入 :sdk。根 build.gradle.kts 和 gradle/libs.versions.toml 为两个模块使用同版 AGP。:app 继续用 com.android.application，:sdk 使用 com.android.library。两者共享源码，SDK 不能单独抽走 sdk/ 目录编译。
2. sdk/build.gradle.kts 从 app/src/main/java 引入 Kotlin，复用 app/src/main/cpp/CMakeLists.txt 和根目录 llama.cpp-omni。保持 com.example.minicpm_v_demo 命名空间与 JNI 名称，编译主引擎 minicpm_v_demo 和归因引擎 minicpm_attribution。SDK 不含 applicationId、签名、桌面入口或独立 Application 注册。
3. :app:prepareDatabaseBundle 通过 scripts/prepare_database_bundle.py 校验 database 并生成 database_startup_v1.bin。:app:prepareProgramAssets 导出 prompts。:sdk:stageSdkAssets 仅同步这两项输出，不需要先生成原 APK。禁止把 raw_data 或整个 database 手动复制进 assets。更新知识库时应同时更新 manifest、指纹及索引。
4. :sdk:stageSdkRes 排除启动图标、备份与网络配置 XML，为当前 XML 中的颜色与 drawable 加 minicpm_ 前缀。主布局共享名改为 minicpm_activity_main。sdk/src/main/AndroidManifest.xml 只为两页设置主题，两个 Activity 和下载服务均不对外导出。宿主保留自己的主题、图标、Application 与 Launcher。
5. app 和 sdk 分别设置 BuildConfig.MINICPM_EMBEDDED 为 false 和 true。MiniCpmStorage.kt 让 APK 保持原目录，让 SDK 的模型、数据库、模板和会话进入宿主 filesDir/minicpm_faster/。SDK 隐藏会改变整个应用语言的按钮，聊天页退出时保留共享引擎。宿主若需要回收内存，在生成结束后调用 unloadModel()。旧 AAR 保存在 filesDir/models 下的权重需迁移或重新下载。
6. sdk/src/main/java/com/example/minicpm_v_demo/MiniCPMSdk.kt 提供显式初始化、数据库就绪检查、模型与推理接口、对话页和模型页入口。sdk/consumer-rules.pro 保留两个 JNI 桥及 ONNX Runtime 类名。
7. scripts/package_faster_sdk.py 运行 :sdk:assembleRelease 与 :app:compileDebugKotlin，检查 AAR 后拷贝给独立的 sdk-demo，再用 -p sdk-demo assembleDebug 构建宿主。Demo 只依赖文件 AAR 与外部 Maven 坐标。最后校验宿主和 ZIP 并生成报告。

## 4. 接入和能力边界

宿主要求 minSdk 24 及以上，当前交付只含 arm64-v8a。示例使用 compileSdk 36.1 和 targetSdk 36。普通文件 AAR 不会自动拉取 Maven 依赖，具体版本以 sdk-demo/build.gradle.kts 为准，包括 ONNX Runtime Android 1.27.0、AndroidX、Material 和 Markwon。保留 bin、onnx、sqlite3、gguf 不压缩。宿主不要占用资产路径 database/、prompts/ 和 database_startup_v1.bin，其他同名布局、字符串及 SharedPreferences 键也需检查。

**复用完整端侧对话流程**。在宿主 Activity 中导入 `com.example.minicpm_v_demo.MiniCPMSdk`，调用 `MiniCPMSdk.initialize(applicationContext)`。模型管理按钮使用 `startActivity(MiniCPMSdk.modelManagerIntent(this))`，聊天按钮使用 `startActivity(MiniCPMSdk.chatIntent(this))`。示例见 sdk-demo/src/main/java/com/example/fasterhost/HostActivity.kt。下载流程会使用网络、通知、唤醒锁及数据同步前台服务。应在用户可见时启动，按宿主策略处理通知授权。AAR 已带 BGE ONNX 嵌入模型及 SQLite 数据库，生成文本用的 GGUF 需另行下载或放入 `filesDir/minicpm_faster/models/<模型ID>/<GGUF文件名>`。

**自定义界面**。调用 `MiniCPMSdk.createHarness(applicationContext)` 得到 HarnessFacade。用 availableModels、setSelectedModel、isSelectedModelDownloaded 和 startDownloadService 管理模型。下载进度见 ModelDownloadController.statuses。先等 state 为 LlamaState.Initialized，确认已下载后在协程调用 loadSelectedModel()。ModelReady 后收集 sendUserPrompt 返回的 Flow，或用 sendChatPrompt 发送系统和用户消息。调用 cancelGeneration 停止生成。一个进程共享引擎，避免多个界面同时加载或生成，日常退出无需 destroy()。

数据库初始化独立于模型加载。协程可用 `MiniCPMSdk.ensureDatabaseReady(applicationContext)`，检查返回结果的 action，RETAINED_PREVIOUS 表示沿用了上一个有效数据集。失败可传 retry = true。兼容接口 awaitInitialization 是阻塞调用，只能在后台线程使用。直接调用 HarnessFacade 的生成方法不会自动执行 MainActivity 中的角色选择、RAG、归因改写和会话保存。需要完整流程时请使用对话页。

## 5. 验收与排错

- 自动检查覆盖 AAR CRC、入口类、消费者规则、清单、8 个 ARM64 ELF 库、数据库逐文件比对、启动索引和提示词。Demo 校验唯一桌面入口、10 个 ARM64 库、每项资源字节和关键资源压缩方式。Debug 宿主通过不代表已测试宿主开启 R8 后的 Release 或真机推理。
- 仅验证已交付的 AAR 时，在解压目录运行 `.\gradlew.bat -p sdk-demo assembleDebug`。构建 SDK 原始 AAR 可运行 `.\gradlew.bat :sdk:assembleRelease "-PdatabasePython=python"`，输出位于 sdk/build/outputs/aar/minicpm-faster-release.aar。手动 Gradle 命令默认由 CMake 获取 KleidiAI，离线优先使用一键脚本。
- 真机验收使用 ARM64 手机安装 Demo，首次启动检查知识库状态，下载模型并加载，测试普通中文对话、停止、角色检索、返回宿主再进入、重启后数据库复用。使用双模型时另测 Agent A 下载和启用。记录手机、系统、模型、日志和结论。本次未接入设备，以上用例待实测。
- 找不到 Java 或 SDK 时先检查 JAVA_HOME、ANDROID_HOME 和 SDK Manager。数据库校验失败先查 prepareDatabaseBundle 输出，避免跳过校验。缺少类时对比 Demo 的 dependencies，缺少 .so 时核对 ABI 和最终 APK 的 lib/arm64-v8a。数据库问题查看 DatabaseInstallation 和 AssetBootstrapper 日志。
- 升级端侧时同步检查两个模块的 CMake 参数、依赖、Manifest、资源名和输出目录。新增 Kotlin 直接引用 R.color 或 R.drawable、添加 res/xml 文件，或改了 AGP 生成目录时，需要相应调整 stageSdkRes 或验收脚本。若知识库格式或原生库清单有计划地变化，先复核变化再更新检查项。每次发版保留报告与 SHA-256。
