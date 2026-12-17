# MiniCPM-Edited

**English** · [简体中文](README.zh-CN.md) · [Quick start](#quick-start) · [Character chat](#character-chat) · [Code map](#code-map) · [Tests](#tests) · [Troubleshooting](#troubleshooting)

MiniCPM-Edited runs GGUF text models on Android. Chat directly, search the bundled knowledge pack for *The Dark Forest*, or talk to a character whose knowledge is limited to a point in the story. Retrieval and generation run on the device. The APK includes the knowledge pack and query encoder. Download the chat weights separately in the app.

This guide covers the [faster branch](https://github.com/orapie/MiniCPM-Edited/tree/faster), app **2.6** (`versionCode 18`). [35874ac](https://github.com/orapie/MiniCPM-Edited/commit/35874acdc168906e3ed1a411425e8f29f533f800) introduced the default compact roleplay route. [d73f7c8](https://github.com/orapie/MiniCPM-Edited/commit/d73f7c88e40fce09a2506e9fc09aae93afabc385) added streaming replies, a startup index for the knowledge pack, and model download error handling.

## Quick start

**Start with Agent B alone.** Verify that plain chat streams a reply, then try retrieval, then configure Agent A. This sequence isolates problems with inference, the knowledge pack, and character routing.

### 1. Set up the toolchain

| Component | Project settings |
| --- | --- |
| Development environment | Android Studio or Android SDK command-line tools. Use JDK 21 for the Gradle daemon. |
| Build tools | Included Gradle Wrapper 9.5.0 and Android Gradle Plugin 9.3.2 |
| Android SDK | Install Android SDK Platform **36.1** and Platform-Tools. `targetSdk 36`, `minSdk 24` (Android 7.0). |
| Native tools | In SDK Manager, enable Show Package Details and select NDK `27.0.12077973` and CMake `4.1.2`. |
| Data scripts | Python 3, invoked as `python3` by default. The checked-in knowledge pack includes the exported BGE model. |
| Device | The default `arm64-v8a` build supports 4 KB and 16 KB memory pages. Select the ABI explicitly for an x86_64 emulator. |

See the [app build script](app/build.gradle.kts), [version catalog](gradle/libs.versions.toml), [Gradle JVM settings](gradle/gradle-daemon-jvm.properties), and [native build settings](app/src/main/cpp/CMakeLists.txt).

### 2. Clone and build

The commands below use Bash. After cloning, open the repository root in Android Studio and let Gradle sync. For a command-line setup, set `ANDROID_HOME` or put `sdk.dir` in your local `local.properties`. Add `adb` to your `PATH`.

```bash
git clone --branch faster https://github.com/orapie/MiniCPM-Edited.git
cd MiniCPM-Edited
python3 scripts/prepare_database_bundle.py --source database --check
bash ./gradlew :app:verifyDebugDatabaseAssets
```

- The read-only check prints `VALID dataset=three_body_2` and a fingerprint. The Gradle task runs `:app:assembleDebug` and checks the knowledge files, startup index, and prompt templates in the resulting APK. Look for `APK_VALID`.
- The repository includes `llama.cpp-omni/` directly. No submodule setup is needed. The initial build downloads Gradle and Maven dependencies. ARM64 builds also fetch KleidiAI from GitHub.
- On Windows, use `gradlew.bat`. If Python is available as `python`, run `gradlew.bat :app:verifyDebugDatabaseAssets -PdatabasePython=python`. The property also accepts an absolute path to the interpreter.
- App and SDK `assembleDebug` and `assembleRelease` builds check the resulting APK or AAR for local build paths. To check an existing artifact, run `python3 scripts/verify_artifact_paths.py <package>`. A failed check leaves the local file in place. Rebuild it before distribution.
- Find the APK at `app/build/outputs/apk/debug/MiniCPM-Edited-debug.apk` and the asset inventory at `app/build/reports/database/apk_inventory.json`.

### 3. Install the app

Enable USB debugging and authorize the computer, or start an emulator. The examples assume one connected device. Use `adb -s SERIAL` to select a device when several are attached.

```bash
adb devices -l
adb shell getprop ro.product.cpu.abi
```

If the ABI is `x86_64`, run `bash ./gradlew :app:verifyDebugDatabaseAssets -PtargetAbi=x86_64` before installation. Keep the same flag on later builds and tests. Both ABIs write to the same APK path. The launcher label is **MiniCPM** and the application ID is `com.example.minicpm_v_demo`.

Once the ABI matches, install and launch the app.

```bash
adb install -r -t app/build/outputs/apk/debug/MiniCPM-Edited-debug.apk
adb shell am start -n com.example.minicpm_v_demo/.MainActivity
```

### 4. Verify a first conversation

The sample prompts are in Chinese to match the bundled knowledge pack.

| Step | Try this | What to check |
| --- | --- | --- |
| 1. Plain chat | In **Model Management → Agent B**, select MiniCPM5-1B, download it, then tap **Load Model**. Set the RAG mode to **Off** and send “请用三句话介绍太阳系。” | Text should appear incrementally in a single bubble. You can chat as soon as B is ready, while the knowledge pack loads in the background. |
| 2. Retrieval | Wait for the knowledge pack status to clear. Select **RAG** and ask “面壁计划是什么？” | Inspect the sources and prompt under the reply when available. A search may return no matches. |
| 3. Character chat | Under **Agent A**, select a downloaded model. You can reuse B’s GGUF file. Leave **Use legacy roleplay routing** off, select **Character + RAG**, and choose Luo Ji. | Ask “你是谁？” and then “丁仪进入冬眠后，打算什么时候醒来、最想亲眼看到什么？”. Check `compact_route` to distinguish a fixed reply, a successful A call, and a fallback. |

Stop a reply at any time or scroll up to read earlier messages. Scrolling back to the bottom or sending another message resumes automatic scrolling. Character replies stream as drafts. The output guard can replace a draft or request one retry. Only final text approved for persistence enters the session.

## Models and modes

The [model catalog](app/src/main/java/com/example/minicpm_v_demo/ModelInfo.kt) lists seven Q4_K_M text models. Agents A and B store separate selections and use independent JNI inference contexts. They share downloaded files, so using one GGUF saves disk space. Running both models still requires additional memory.

| Family | Sizes in the UI | IDs in settings and logs |
| --- | --- | --- |
| MiniCPM5 | 1B, 2B | `minicpm5-0.9b`, `minicpm5-2b` |
| Llama 3.2 Instruct | 1B, 3B | `llama-3.2-1b-instruct`, `llama-3.2-3b-instruct` |
| Qwen3.5 | 0.8B, 2B, 4B | `qwen3-0.6b`, `qwen3.5-2b`, `qwen3.5-4b` |

MiniCPM5-1B and Qwen3.5 0.8B retain their historical IDs. Use the ID to locate the directory and `ggufFileName` to identify the weights. Downloads use HTTPS from ModelScope and support concurrent transfers, individual cancellation, and resuming from `<filesDir>/models/<id>/<filename>.tmp`. Deleting shared weights affects both agents.

| Mode | Input to the reply pipeline | Default B output limit |
| --- | --- | --- |
| Off (`OFF`) | B receives the user’s question directly. This works during knowledge pack startup. | 512 tokens |
| RAG (`RAG`) | BGE encodes the question. Retrieved passages go into B’s user message. | 384 tokens |
| Character + RAG (`CHARACTER_RAG`) | The selected route combines character identity, conversation history, knowledge boundaries, and filtered references. | 256 tokens |

## Character chat

The pack includes Luo Ji, Shi Qiang, Zhang Beihai, Ding Yi, and Zhuang Yan. Defaults are Luo Ji and story cutoff `evt-125`. Restoring a session restores its cutoff. Switching characters starts a new conversation at the cutoff defined by the new card. The RAG mode dialog also lets you toggle the character knowledge graph for comparison.

### Which agents run?

**With legacy routing off, the compact route requests A for generated replies even if the disabled “Enable dual agents” switch looks off.** That switch displays the saved legacy preference. These routing settings apply only to character chat.

| Use legacy roleplay routing | Enable dual agents | Behavior |
| --- | --- | --- |
| Off (default) | Disabled, either position | `compileCompact` returns fixed or gated replies directly. Remaining turns need A. |
| On | Off | `compile` prepares B’s messages in Kotlin. B generates the reply. |
| On | On | `compile` can ask A to attribute eligible references. Kotlin validates the result before B generates a reply. |

### Default route

```mermaid
flowchart TD
    Q["Question, character and history"] --> R["Retrieve and filter by character and cutoff"]
    R --> G{"Fixed answer or knowledge boundary?"}
    G -->|Yes| F["Return a fixed reply"]
    G -->|No| M{"A weights available?"}
    M -->|No| D["Offer Agent A setup"]
    M -->|Yes| A["A selects evidence and resolves references"]
    A --> V{"Valid result?"}
    V -->|Yes| K["Kotlin retrieves original text by ID"]
    V -->|Timeout or invalid| C["Keep at most one character card fact"]
    K --> B["B generates in character"]
    C --> B
    B --> S["Stream the draft and check the final reply"]
```

- A returns constrained JSON. `evidence` selects passages or sentence groups, `attribution` identifies participants and sources, and `referent` resolves follow-ups. Kotlin checks the input fingerprint and IDs before retrieving the original text.
- B’s `system` message carries a stable character description. The `user` message carries the original question, selected text, and relevant history. Matching prefixes can reuse the KV cache. Retrieval, A, and B’s input processing can all contribute to the wait for visible text.
- A has a **15-second** default timeout. On timeout or invalid output, Kotlin keeps at most one character card fact (`relevant_profile` or `card_relationship`). With none available, B still receives the character description and question. Missing A weights trigger a setup prompt.

## Code map

Start with [MainActivity.handleUserInput](app/src/main/java/com/example/minicpm_v_demo/MainActivity.kt). It binds the session, dataset, character, and models to the turn, dispatches to plain chat, `compile`, or `compileCompact`, then sends the result to the UI and session store.

| Task | Entry points |
| --- | --- |
| Stream replies, stop generation, control scrolling | `showDraft`, `generateStreamingResponse`, and `generateStreamingRoleplay` in [MainActivity](app/src/main/java/com/example/minicpm_v_demo/MainActivity.kt), plus [ChatAdapter](app/src/main/java/com/example/minicpm_v_demo/ChatAdapter.kt) |
| Change models, settings, or downloads | [ModelInfo](app/src/main/java/com/example/minicpm_v_demo/ModelInfo.kt), [ModelManagerActivity](app/src/main/java/com/example/minicpm_v_demo/ModelManagerActivity.kt), [ModelDownloadService](app/src/main/java/com/example/minicpm_v_demo/ModelDownloadService.kt), [ModelDownloadChecks](app/src/main/java/com/example/minicpm_v_demo/ModelDownloadChecks.kt) |
| Trace routing, A’s inputs, and validation | [AttributionFeatureFlags](app/src/main/java/com/example/minicpm_v_demo/harness/attribution/AttributionFeatureFlags.kt), [AndroidRagOrchestrator](app/src/main/java/com/example/minicpm_v_demo/harness/rag/AndroidRagOrchestrator.kt), [CompactRoleplay](app/src/main/java/com/example/minicpm_v_demo/harness/attribution/CompactRoleplay.kt), [LocalAttributionRewriteService](app/src/main/java/com/example/minicpm_v_demo/harness/attribution/LocalAttributionRewriteService.kt) |
| Adjust character knowledge, prompts, or output checks | `CharacterPromptCompiler`, `RoleplayAnswerabilityGate`, `RoleplayOutputGuard`, and `RoleplayGenerationCoordinator` in the [character package](app/src/main/java/com/example/minicpm_v_demo/harness/character/), plus [prompt templates](app/src/main/assets/prompts/) |
| Debug retrieval, history, or follow-ups | [RagSearchService](app/src/main/java/com/example/minicpm_v_demo/harness/rag/RagSearchService.kt), [VectorIndex](app/src/main/java/com/example/minicpm_v_demo/harness/rag/VectorIndex.kt), [context compression](app/src/main/java/com/example/minicpm_v_demo/harness/context/), [sessions and memory](app/src/main/java/com/example/minicpm_v_demo/harness/session/) |
| Profile inference, prefill, or KV cache reuse | [A engine](app/src/main/java/com/example/minicpm_v_demo/AttributionLlamaEngine.kt), [B engine](app/src/main/java/com/example/minicpm_v_demo/LlamaEngine.kt), [JNI bridges](app/src/main/cpp/), [llama.cpp-omni](llama.cpp-omni/) |
| Inspect startup, installation, or repair | [AssetBootstrapper](app/src/main/java/com/example/minicpm_v_demo/harness/data/AssetBootstrapper.kt), [DatabaseBundleInstaller](app/src/main/java/com/example/minicpm_v_demo/harness/data/database/DatabaseBundleInstaller.kt), [ApkDatabaseStartup](app/src/main/java/com/example/minicpm_v_demo/harness/data/database/ApkDatabaseStartup.kt) |

When changing A’s output schema, check the [compact prompt](app/src/main/assets/prompts/compact_roleplay_system.prompt), `CompactRoleplayCodec`, and `CompactRoleplayTest` together. B’s identity comes from the [roleplay template](app/src/main/assets/prompts/roleplay_system.prompt). Legacy attribution uses a [separate template](app/src/main/assets/prompts/final_prompt_rewriter_system.prompt).

### Update the knowledge pack

[database/](database/) supplies the APK’s knowledge data. Its [manifest](database/manifest.json) lists controlled files, digests, and the default character and cutoff. The pack uses a BGE ONNX query encoder and a 512-dimensional vector index. SQLite supports offline builds and audits. On-device retrieval searches an in-memory index. Character and timeline filters determine which retrieved scenes may inform a reply.

1. Follow the [pack maintenance guide](database/README.md) to change character cards, story data, or reviewed facts. Use the [offline builder](three_body_2_kb_builder/README.md) when rebuilding the source database.
2. Run the following from the repository root. The first command rewrites generated exports and the manifest. Skip it for an ordinary build.
3. Review `git diff --stat -- database`, newly created files, and the APK inventory. Commit the source changes with their matching exports. Gradle regenerates the copies under `app/build/`.

```bash
python3 scripts/prepare_database_bundle.py --source database
python3 scripts/prepare_database_bundle.py --source database --check
bash ./gradlew :app:verifyDebugDatabaseAssets
git status --short -- database
```

Gradle packages controlled files under `assets/database/` and generates `assets/database_startup_v1.bin`. On startup, the app installs or reuses the pack in the background. A matching APK index can be used after manifest, digest, and authorization checks. Keep the [Python writer](scripts/prepare_database_bundle.py) and Kotlin’s `ApkDatabaseStartup.decode` in sync when changing the binary format.

Under the app’s private `<filesDir>`, `database/` holds the active pack, `program/prompts/` holds templates, and `harness/sessions/` and `harness/memory/` store conversations and memory. Dataset ID and fingerprint isolate sessions. Character and cutoff also constrain follow-up context.

## Tests

### Quick local checks

Run these from the repository root without a device. They cover draft streaming, compact routing, the startup index, concurrent download state, and APK asset verification.

```bash
bash ./gradlew :app:testDebugUnitTest \
  --tests '*RoleplayStreamingTest' --tests '*CompactRoleplayTest' \
  --tests '*ApkDatabaseStartupTest' --tests '*ModelDownloadControllerTest'
python3 -m unittest discover -s scripts/tests -p 'test_verify_database_apk.py'
```

Run the full JVM suite with `bash ./gradlew :app:testDebugUnitTest`. The report is at `app/build/reports/tests/testDebugUnitTest/index.html`.

**Local baseline at `d73f7c8`**  The 14 focused JVM tests and three Python tests above passed. The full JVM run had 16 failures in 205 tests across `AndroidRagOrchestratorTest` (8), `DatabaseRetrievalTest` (5), `DatabaseSessionIsolationTest` (2), and `VectorIndexTest` (1). Compare individual failing cases when evaluating a change. Use a fresh report for later revisions.

### Device tests

Use a dedicated emulator or test phone. A full connected run can uninstall the app or clear local state. `TurnTimingUiDeviceTest` clears the recent session. Avoid running `connectedAndroidTest` on a device with chats or models you need to keep.

First install the matching debug app as described in the quick start. These commands install the test APK and run the pack installation, reuse, and repair checks in an isolated directory.

```bash
bash ./gradlew :app:assembleDebugAndroidTest
adb install -r -t app/build/outputs/apk/androidTest/debug/MiniCPM-Edited-debug-androidTest.apk
adb shell am instrument -w \
  -e class com.example.minicpm_v_demo.harness.data.database.ApkStartupDeviceTest \
  com.example.minicpm_v_demo.test/androidx.test.runner.AndroidJUnitRunner
```

Replace the fully qualified name following `-e class` to run a different test.

| Test class | Requirements and observations |
| --- | --- |
| `com.example.minicpm_v_demo.RoleplayStreamingUiDeviceTest` | Download the selected B model and, for compact routing, A. Checks that text grows during generation and matches the persisted reply. Look for `STREAM_UI`. |
| `com.example.minicpm_v_demo.DatabaseStartupUiDeviceTest` | Download the selected B model. Checks chat availability during startup and in-app retry after a failed attempt. |

Missing weights can cause these UI tests to skip. Inspect the runner output for skipped tests. For route comparisons, pass `-e roleplayRoute compact` or `-e roleplayRoute legacy` explicitly to `TurnTimingUiDeviceTest`. The test defaults to legacy routing, while the app defaults to compact routing.

## Troubleshooting

```bash
adb logcat -s TURN_TIMING:I DatabaseInstallation:I AssetBootstrapper:E MainActivity:I ModelDownloadService:E
```

| Symptom | Where to look |
| --- | --- |
| SDK, NDK, or Python missing | Check `sdk.dir`, the SDK 36.1 minor version, and the exact NDK and CMake revisions. If Android Studio cannot find Python, pass `-PdatabasePython=<python-executable>`. |
| `NO_MATCHING_ABIS` or `UPDATE_INCOMPATIBLE` | Check the device ABI and rebuild for it, or check signing key compatibility, respectively. Uninstalling removes private weights and chats. |
| Certificate or unexpected content error | Complete campus or public Wi-Fi sign-in on the device, or switch to a trusted network and tap **Retry download**. The downloader checks the GGUF header and attempts to resume with TLS verification enabled. |
| Pack startup is slow or fails | Compare `DatabaseInstallation`’s `elapsed_ms` with `Database retrieval ready`’s `bind_ms`. Tap the failure banner to retry. For `RETAINED_PREVIOUS`, check the active fingerprint. |
| A’s switch is disabled or A appears idle | Confirm **Character + RAG**, then check `status`, `reason`, `agent_calls`, and `evidence` in `event=compact_route`. A `fixed` reply can skip A. `fallback` indicates a conservative selection. For `unavailable`, check A’s weights. |
| Long wait or `agent_a_timeout` | Compare retrieval, `model_a_service_total`, B’s prefill, and generation for one `trace_id`. Try a smaller A with the same B, question, and character. Separate cold requests from cache hits. |

To check whether the app used A’s output, find `event=compact_route` for the turn’s `trace_id`. A `status=success` result passed validation. You can see `agent_calls=1` even with `reason=agent_a_timeout`. The `evidence` field counts the items selected for delivery, separately from the retrieval candidate count.

`ui_first_visible_text` measures time from Send to the first nonempty text shown. `turn_total` covers the entire turn. `model_b_ttft` covers only part of B’s work. Use `model_b_system_prefill`, `model_b_user_prefill`, and `model_b_generation` for the breakdown. Some timers include others, so adding every line double-counts work. Some models defer system prefill until the user message arrives.

## Contributing and releases

- Describe the mode, route, reproduction steps, and test results with each change. For performance comparisons include the device, ABI, both model IDs, dataset fingerprint, cache state, and timings for the same turn. Remove conversations, full prompts, and temporary download links before sharing logs.
- Native inference defaults to four threads and a batch size of 512. Use `-PllamaThreads=4 -PllamaBatchSize=512` as build-time parameters for comparisons. To try another llama.cpp source tree, set `llama.src.dir` to its absolute path in your local `local.properties`.
- Build a release with `bash ./gradlew :app:assembleRelease` or `bash ./gradlew :app:bundleRelease`. Signing reads `MINICPMV_KEYSTORE`, `MINICPMV_KEYSTORE_PASSWORD`, `MINICPMV_KEY_ALIAS`, and `MINICPMV_KEY_PASSWORD` from user-level `~/.gradle/gradle.properties`. Without a valid keystore path the build produces an unsigned artifact. Use the existing signing key for in-place updates and keep credentials outside the repository.
- Further reading includes [RAG diagnostics](docs/RAG/RAG_Logic.md), [roleplay cases](docs/double_agent/roleplay_eval/cases.jsonl), and [historical results](docs/double_agent/roleplay_eval/results.md). The older guides describe the routing and timings at the time of those experiments. See [Character chat](#character-chat) for current defaults.
