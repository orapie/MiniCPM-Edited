# MiniCPM-Edited

[English](README.md) · **简体中文** · [快速上手](#快速上手) · [角色对话](#角色对话) · [开发导航](#开发导航) · [测试](#测试) · [排障](#排障)

MiniCPM-Edited 在 Android 设备上运行本地 GGUF 文本模型。可以直接聊天、查询内置的《三体Ⅱ：黑暗森林》知识包，也可以选一个角色，在角色当时的知识范围内展开对话。检索和生成都在设备上完成。APK 包含知识包和检索编码器，聊天模型需要另行下载。

本文对应 [faster 分支](https://github.com/orapie/MiniCPM-Edited/tree/faster)，应用版本 **2.6**（`versionCode 18`）。[35874ac](https://github.com/orapie/MiniCPM-Edited/commit/35874acdc168906e3ed1a411425e8f29f533f800) 引入默认的紧凑角色路由，[d73f7c8](https://github.com/orapie/MiniCPM-Edited/commit/d73f7c88e40fce09a2506e9fc09aae93afabc385) 增加流式回复、知识库启动索引和模型下载错误处理。

## 快速上手

**第一次运行只需准备模型 B。** 先在普通对话中确认能连续看到文字，再验证检索，最后配置模型 A。这样可以分清问题出在推理、知识包还是角色路由。

### 1. 准备环境

| 组件 | 项目配置 |
| --- | --- |
| 开发工具 | Android Studio，或 Android SDK 命令行工具。用 JDK 21 运行 Gradle Daemon |
| 构建工具 | 仓库自带 Gradle Wrapper 9.5.0，Android Gradle Plugin 9.3.2 |
| Android SDK | 安装 Android SDK Platform **36.1** 和 Platform-Tools。`targetSdk 36`，`minSdk 24`（Android 7.0） |
| 原生工具链 | 在 SDK Manager 中勾选 Show Package Details，选择 NDK `27.0.12077973` 和 CMake `4.1.2` |
| 数据脚本 | Python 3，默认命令为 `python3`。校验已提交的知识包无需重新训练或导出 BGE |
| 设备 | 默认构建 `arm64-v8a`，支持 4 KB 和 16 KB 内存页。x86_64 模拟器需单独指定 ABI |

版本依据见 [应用构建配置](app/build.gradle.kts)、[版本目录](gradle/libs.versions.toml)、[Gradle JVM 配置](gradle/gradle-daemon-jvm.properties) 和 [CMake 配置](app/src/main/cpp/CMakeLists.txt)。

### 2. 克隆并构建

以下命令在 Bash 中运行。用 Android Studio 打开克隆后的仓库根目录，等待 Gradle 同步。仅用命令行时，将 `ANDROID_HOME` 指向 SDK，或在本机 `local.properties` 中设置 `sdk.dir`。确保 `adb` 在 `PATH` 中。

```bash
git clone --branch faster https://github.com/orapie/MiniCPM-Edited.git
cd MiniCPM-Edited
python3 scripts/prepare_database_bundle.py --source database --check
bash ./gradlew :app:verifyDebugDatabaseAssets
```

- 第三条命令只读检查现有数据，成功时输出 `VALID dataset=three_body_2` 和指纹。最后一条会先执行 `:app:assembleDebug`，再检查 APK 中的知识包、启动索引和提示模板。通过时会输出 `APK_VALID`。
- `llama.cpp-omni/` 已随仓库提交。首次构建需要联网下载 Gradle 和 Maven 依赖，ARM64 构建还会从 GitHub 获取 KleidiAI。无需初始化 Git 子模块。
- Windows 可用 `gradlew.bat`，Python 命令为 `python` 时可运行 `gradlew.bat :app:verifyDebugDatabaseAssets -PdatabasePython=python`。也可将该属性设为 Python 可执行文件的绝对路径。
- App 和 SDK 的 `assembleDebug`、`assembleRelease` 会检查 APK 或 AAR 中是否含有本机路径。可用 `python3 scripts/verify_artifact_paths.py <包文件>` 单独复查。检查失败后文件仍在本地，修复并重新构建后再分发。
- 产物为 `app/build/outputs/apk/debug/MiniCPM-Edited-debug.apk`，资源清单位于 `app/build/reports/database/apk_inventory.json`。

### 3. 安装到设备

在手机上开启 USB 调试并确认授权，或启动模拟器。以下命令假设只连接了一台设备，多台设备时用 `adb -s SERIAL` 选择目标。

```bash
adb devices -l
adb shell getprop ro.product.cpu.abi
```

若第二条输出 `x86_64`，先运行 `bash ./gradlew :app:verifyDebugDatabaseAssets -PtargetAbi=x86_64` 再安装。后续构建和测试沿用相同参数。不同 ABI 的 APK 输出路径相同。桌面名称为 **MiniCPM**，包名为 `com.example.minicpm_v_demo`。

确认 ABI 一致后，安装并启动应用。

```bash
adb install -r -t app/build/outputs/apk/debug/MiniCPM-Edited-debug.apk
adb shell am start -n com.example.minicpm_v_demo/.MainActivity
```

### 4. 跑通第一轮对话

| 顺序 | 操作 | 验证结果 |
| --- | --- | --- |
| ① 普通对话 | 在 **模型管理 → 模型 B** 选择 MiniCPM5-1B，下载完成后点 **加载模型**。回到聊天页，将 **RAG 模式** 设为 **关闭**，发送“请用三句话介绍太阳系”。 | 模型就绪即可发送。回复在同一个气泡内逐步出现，知识库可以继续在后台准备。 |
| ② 资料检索 | 等顶部“知识库准备中”提示消失，切换到 **资料检索**，询问“面壁计划是什么？” | 在回复的来源和 Prompt 中检查检索片段。一次检索可以没有命中。 |
| ③ 角色对话 | 在 **模型 A** 中选一个已下载的模型，首次可与 B 共用同一个 GGUF。关闭 **使用旧版角色对话路由**，选择 **角色 + 资料** 和罗辑。 | 先问“你是谁？”，再问“丁仪进入冬眠后，打算什么时候醒来、最想亲眼看到什么？”。查看 `compact_route` 日志，区分固定回答、A 成功和回退。 |

生成时可以停止回复，也可以向上翻阅记录。返回底部或再次发送消息会恢复自动跟随。角色回答会先显示草稿，完整输出经检查后可能被替换或重试一次。会话只记录允许保存的最终文本。

## 模型与对话模式

[模型目录](app/src/main/java/com/example/minicpm_v_demo/ModelInfo.kt) 定义 7 个 Q4_K_M 文本模型。模型 A 和 B 分别保存所选 ID，共用下载文件，各有独立的 JNI 推理上下文。共用文件可以节省存储，双模型同时加载仍会增加内存占用。

| 系列 | 界面显示的规模 | 配置和日志使用的 ID |
| --- | --- | --- |
| MiniCPM5 | 1B、2B | `minicpm5-0.9b`、`minicpm5-2b` |
| Llama 3.2 Instruct | 1B、3B | `llama-3.2-1b-instruct`、`llama-3.2-3b-instruct` |
| Qwen3.5 | 0.8B、2B、4B | `qwen3-0.6b`、`qwen3.5-2b`、`qwen3.5-4b` |

1B MiniCPM5 和 0.8B Qwen3.5 保留了历史 ID。排查时按 ID 查目录，按 `ggufFileName` 确认权重。App 通过 HTTPS 从 ModelScope 下载，支持并行下载、单独取消和断点续传。临时文件为 `<filesDir>/models/<id>/<文件名>.tmp`。删除共享文件会同时影响两个模型列表。

| 模式 | 处理过程 | B 默认生成上限 |
| --- | --- | --- |
| 关闭 `OFF` | 用户输入直接交给 B，普通聊天可在知识库加载期间使用 | 512 tokens |
| 资料检索 `RAG` | BGE 编码问句，检索片段作为参考加入 B 的用户消息 | 384 tokens |
| 角色 + 资料 `CHARACTER_RAG` | 结合角色身份、对话历史、知识边界和外部检索结果，按选定路由处理 | 256 tokens |

## 角色对话

内置角色为罗辑、史强、章北海、丁仪和庄颜。知识包默认角色是罗辑，默认剧情截止点为 `evt-125`。恢复对话时沿用会话的截止点，切换角色时读取角色卡的截止点并开启新对话。RAG 模式弹窗还提供角色图谱开关，便于对照角色知识对回答的影响。

### 设置与实际行为

**关闭旧版路由后，即使“启用双 Agent”呈灰色且未勾选，新路由仍会在需要生成时请求 A。** 灰色开关显示旧版路由保存的偏好。下面的设置只影响角色模式。

| 使用旧版角色对话路由 | 启用双 Agent | 角色模式的行为 |
| --- | --- | --- |
| 关闭（默认） | 灰色，任意状态 | 使用 `compileCompact`。固定回答和知识门控可直接返回，其余生成回合需要 A。 |
| 开启 | 关闭 | 使用 `compile`，由 Kotlin 准备提示，B 生成回答。 |
| 开启 | 开启 | 使用 `compile`，满足归因条件时由 A 标注参考片段归属，Kotlin 校验后交给 B。 |

### 默认路由如何生成回答

```mermaid
flowchart TD
    Q["本轮问题、角色与历史"] --> R["检索并按角色和剧情截止点筛选"]
    R --> G{"能否直接回答或触发知识门控？"}
    G -->|能| F["返回固定台词"]
    G -->|否| M{"A 的权重是否就绪？"}
    M -->|否| D["提示配置模型 A"]
    M -->|是| A["A 选择证据、标注归属、解析指代"]
    A --> V{"输出是否通过校验？"}
    V -->|通过| K["Kotlin 按 ID 取回原文"]
    V -->|超时或无效| C["最多保留一条角色卡事实"]
    K --> B["B 根据角色设定和本轮消息生成"]
    C --> B
    B --> S["流式显示草稿，检查最终回复"]
```

- A 返回受约束的 JSON，`evidence` 选择整条证据或句组，`attribution` 标注人物和来源关系，`referent` 处理追问指代。Kotlin 校验本轮指纹与 ID，并从原始候选中取回文本。
- B 的 `system` 保留稳定的角色设定，`user` 包含玩家原问、选中的原文和必要的历史。相同前缀可复用 KV 缓存。流式输出从 B 有可见文字时开始，首字前仍需等待检索、A 和 B 的输入处理。
- A 默认超时为 **15 秒**。超时或输出无效时，Kotlin 从候选中最多保留一条角色卡事实（`relevant_profile` 或 `card_relationship`）。没有这类事实时，B 仍收到角色设定和原问。缺少 A 权重时，界面会提供“配置模型 A”入口。

## 开发导航

从 [MainActivity.handleUserInput](app/src/main/java/com/example/minicpm_v_demo/MainActivity.kt) 开始读一轮请求。它固定本轮会话、数据包、角色和模型，随后选择普通聊天、`compile` 或 `compileCompact`，最后把生成结果交给界面和会话存储。

| 想改什么 | 从哪里开始 |
| --- | --- |
| 流式气泡、停止、自动滚动 | [MainActivity](app/src/main/java/com/example/minicpm_v_demo/MainActivity.kt) 的 `showDraft`、`generateStreamingResponse`、`generateStreamingRoleplay`，以及 [ChatAdapter](app/src/main/java/com/example/minicpm_v_demo/ChatAdapter.kt) |
| 模型目录、开关、下载 | [ModelInfo](app/src/main/java/com/example/minicpm_v_demo/ModelInfo.kt)、[ModelManagerActivity](app/src/main/java/com/example/minicpm_v_demo/ModelManagerActivity.kt)、[ModelDownloadService](app/src/main/java/com/example/minicpm_v_demo/ModelDownloadService.kt)、[ModelDownloadChecks](app/src/main/java/com/example/minicpm_v_demo/ModelDownloadChecks.kt) |
| 新旧路由、A 的输入与校验 | [AttributionFeatureFlags](app/src/main/java/com/example/minicpm_v_demo/harness/attribution/AttributionFeatureFlags.kt)、[AndroidRagOrchestrator](app/src/main/java/com/example/minicpm_v_demo/harness/rag/AndroidRagOrchestrator.kt)、[CompactRoleplay](app/src/main/java/com/example/minicpm_v_demo/harness/attribution/CompactRoleplay.kt)、[LocalAttributionRewriteService](app/src/main/java/com/example/minicpm_v_demo/harness/attribution/LocalAttributionRewriteService.kt) |
| 角色知识、提示词、输出检查 | [角色逻辑](app/src/main/java/com/example/minicpm_v_demo/harness/character/) 中的 `CharacterPromptCompiler`、`RoleplayAnswerabilityGate`、`RoleplayOutputGuard` 和 `RoleplayGenerationCoordinator`，以及 [提示模板](app/src/main/assets/prompts/) |
| 检索、历史和追问 | [RagSearchService](app/src/main/java/com/example/minicpm_v_demo/harness/rag/RagSearchService.kt)、[VectorIndex](app/src/main/java/com/example/minicpm_v_demo/harness/rag/VectorIndex.kt)、[上下文压缩](app/src/main/java/com/example/minicpm_v_demo/harness/context/)、[会话与记忆](app/src/main/java/com/example/minicpm_v_demo/harness/session/) |
| 模型推理、预填充、KV 缓存 | [A 引擎](app/src/main/java/com/example/minicpm_v_demo/AttributionLlamaEngine.kt)、[B 引擎](app/src/main/java/com/example/minicpm_v_demo/LlamaEngine.kt)、[JNI 桥接](app/src/main/cpp/)、[llama.cpp-omni](llama.cpp-omni/) |
| 启动耗时、数据安装与修复 | [AssetBootstrapper](app/src/main/java/com/example/minicpm_v_demo/harness/data/AssetBootstrapper.kt)、[DatabaseBundleInstaller](app/src/main/java/com/example/minicpm_v_demo/harness/data/database/DatabaseBundleInstaller.kt)、[ApkDatabaseStartup](app/src/main/java/com/example/minicpm_v_demo/harness/data/database/ApkDatabaseStartup.kt) |

修改 A 的协议时，同时检查 [紧凑路由模板](app/src/main/assets/prompts/compact_roleplay_system.prompt)、`CompactRoleplayCodec` 和 `CompactRoleplayTest`。模型 B 的角色设定来自 [角色模板](app/src/main/assets/prompts/roleplay_system.prompt)。旧版归因保留 [独立模板](app/src/main/assets/prompts/final_prompt_rewriter_system.prompt)。

### 更新知识包

[database/](database/) 是 APK 的知识数据输入。[manifest.json](database/manifest.json) 记录受控文件、摘要、默认角色和截止点。当前包使用 BGE ONNX 查询编码器和 512 维向量索引。SQLite 用于离线构建与审计，手机上按内存索引检索。召回的场景还要经过角色和时间范围筛选才能进入回复。

1. 按 [知识包维护说明](database/README.md) 修改角色卡、剧情或审核事实。只有需要重建源库时才进入 [离线构建工具](three_body_2_kb_builder/README.md)。
2. 从仓库根目录执行以下命令。第一条会改写生成文件和清单，日常构建可跳过。
3. 核对 `git diff --stat -- database`、新增文件和 APK 清单。提交源数据及匹配的导出文件，避免手工修改 `app/build/` 中的副本。

```bash
python3 scripts/prepare_database_bundle.py --source database
python3 scripts/prepare_database_bundle.py --source database --check
bash ./gradlew :app:verifyDebugDatabaseAssets
git status --short -- database
```

Gradle 将受控文件打包到 `assets/database/`，并生成 `assets/database_startup_v1.bin`。应用启动时在后台安装或复用知识包。清单、文件摘要和授权检查通过后，可直接读取匹配的 APK 启动索引。修改二进制格式时，同步更新 [Python 写入逻辑](scripts/prepare_database_bundle.py) 和 Kotlin 的 `ApkDatabaseStartup.decode`。

设备上的 `<filesDir>/database/` 存放活动知识包，`program/prompts/` 存放模板，`harness/sessions/` 和 `harness/memory/` 存放会话与记忆。会话按数据集 ID 和指纹隔离，追问还受角色和截止点约束。

## 测试

### 本机快速检查

在仓库根目录运行，覆盖流式草稿、紧凑路由、启动索引、并发下载状态和 APK 资源检查。无需连接手机。

```bash
bash ./gradlew :app:testDebugUnitTest \
  --tests '*RoleplayStreamingTest' --tests '*CompactRoleplayTest' \
  --tests '*ApkDatabaseStartupTest' --tests '*ModelDownloadControllerTest'
python3 -m unittest discover -s scripts/tests -p 'test_verify_database_apk.py'
```

完整 JVM 回归使用 `bash ./gradlew :app:testDebugUnitTest`，报告位于 `app/build/reports/tests/testDebugUnitTest/index.html`。

**本地回归记录（`d73f7c8`）** 上面的 14 项 JVM 快测和 3 项 Python 测试通过。全量 JVM 共 205 项，16 项失败，分布在 `AndroidRagOrchestratorTest`（8）、`DatabaseRetrievalTest`（5）、`DatabaseSessionIsolationTest`（2）和 `VectorIndexTest`（1）。对比变更时请检查具体失败用例，后续版本以新报告为准。

### 设备测试

建议使用专用模拟器或测试机。全量设备测试可能卸载应用或清除本地状态，`TurnTimingUiDeviceTest` 会清除最近会话。保留聊天和模型的设备上避免直接运行 `connectedAndroidTest`。

先按快速上手安装同一版本的 Debug APK。下面只安装测试 APK，运行隔离目录内的知识包安装、复用和修复测试。

```bash
bash ./gradlew :app:assembleDebugAndroidTest
adb install -r -t app/build/outputs/apk/androidTest/debug/MiniCPM-Edited-debug-androidTest.apk
adb shell am instrument -w \
  -e class com.example.minicpm_v_demo.harness.data.database.ApkStartupDeviceTest \
  com.example.minicpm_v_demo.test/androidx.test.runner.AndroidJUnitRunner
```

替换 `-e class` 后的完整类名可单独检查其他功能。

| 测试类 | 前提与观察点 |
| --- | --- |
| `com.example.minicpm_v_demo.RoleplayStreamingUiDeviceTest` | 事先下载选中的 B，新路由还需 A。检查生成时气泡是否增长、最终文本是否与存档一致，日志标签为 `STREAM_UI`。 |
| `com.example.minicpm_v_demo.DatabaseStartupUiDeviceTest` | 事先下载选中的 B。检查知识库准备期间能否聊天、失败后能否在应用内重试。 |

缺少所选权重时，以上 UI 测试可能跳过。检查测试输出中的跳过记录。比较新旧路由时，为 `TurnTimingUiDeviceTest` 显式传入 `-e roleplayRoute compact` 或 `-e roleplayRoute legacy`。该测试默认走旧版，与应用默认值不同。

## 排障

```bash
adb logcat -s TURN_TIMING:I DatabaseInstallation:I AssetBootstrapper:E MainActivity:I ModelDownloadService:E
```

| 现象 | 优先检查 |
| --- | --- |
| 构建找不到 SDK、NDK 或 Python | 检查 `sdk.dir`、SDK 36.1 的小版本、NDK 和 CMake 精确版本。Android Studio 找不到 Python 时传入 `-PdatabasePython=<Python 可执行文件路径>`。 |
| 安装提示 `NO_MATCHING_ABIS` 或 `UPDATE_INCOMPATIBLE` | 前者核对设备 ABI 并重建，后者检查安装包签名。卸载会丢失应用私有模型和会话。 |
| 下载出现证书错误或页面内容异常 | 在手机上完成校园网或公共 Wi-Fi 认证，或切换到可信网络，点 **重试下载**。下载器会检查 GGUF 文件头并尝试续传，保留 TLS 校验。 |
| 知识库准备时间长或失败 | 分别查看 `DatabaseInstallation` 的 `elapsed_ms` 和 `Database retrieval ready` 的 `bind_ms`。失败时点顶部提示重试。出现 `RETAINED_PREVIOUS` 时核对实际使用的数据指纹。 |
| A 开关灰色，或者 A 没有输出 | 确认处于 **角色 + 资料**。看 `event=compact_route` 的 `status`、`reason`、`agent_calls` 和 `evidence`。`fixed` 可以零调用，`fallback` 表示采用回退，`unavailable` 时检查 A 的文件。 |
| 首字慢、出现 `agent_a_timeout` | 按同一 `trace_id` 对照检索、`model_a_service_total`、B 的预填充和生成。保持 B、问题、角色不变，换小一档 A 对比。冷启动与缓存命中分开记录。 |

判断 A 的结果是否被采用，先按 `trace_id` 找到 `event=compact_route`。`status=success` 表示选择结果通过校验。`agent_calls=1` 只表示调用过 A，即使发生 `reason=agent_a_timeout` 也可能为 1。`evidence` 统计最终选中的证据条数，与检索候选数分开记录。

`ui_first_visible_text` 衡量从点击发送到首次显示非空文本，`turn_total` 衡量整轮耗时。`model_b_ttft` 只覆盖 B 的部分流程。`model_b_system_prefill`、`model_b_user_prefill` 和 `model_b_generation` 用于拆分 B 的时间。各阶段存在包含关系，直接相加会重复计时。部分模型会将系统提示延后到用户消息一起预填充。

## 协作与发布

- 提交前说明修改的模式和路由、复现步骤、执行过的测试及结果。性能对比还需记录设备、ABI、A/B 模型 ID、数据指纹、缓存状态和同轮计时。分享日志前移除对话、完整提示词和临时下载链接。
- 原生推理默认 4 线程、批大小 512。可在构建命令加 `-PllamaThreads=4 -PllamaBatchSize=512` 做对照。测试其他 llama.cpp 源码时，在本机 `local.properties` 中给 `llama.src.dir` 填绝对路径。
- 构建发布包用 `bash ./gradlew :app:assembleRelease` 或 `bash ./gradlew :app:bundleRelease`。签名配置读取用户级 `~/.gradle/gradle.properties` 中的 `MINICPMV_KEYSTORE`、`MINICPMV_KEYSTORE_PASSWORD`、`MINICPMV_KEY_ALIAS`、`MINICPMV_KEY_PASSWORD`。未配置有效密钥库路径时生成未签名产物。覆盖安装需使用相同签名，密钥和密码请保留在仓库之外。
- 扩展阅读包括 [RAG 与日志说明](docs/RAG/RAG_Logic.md)、[角色回归样例](docs/double_agent/roleplay_eval/cases.jsonl) 和 [历史测试结果](docs/double_agent/roleplay_eval/results.md)。旧文档中的双 Agent 开关及计时数据对应当时的实现，当前默认路由见[角色对话](#角色对话)。
