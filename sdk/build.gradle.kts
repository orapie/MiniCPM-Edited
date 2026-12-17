import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import javax.inject.Inject
import com.android.build.api.artifact.SingleArtifact

plugins {
    alias(libs.plugins.android.library)
}

base { archivesName.set("minicpm-faster") }
val targetAbi = providers.gradleProperty("targetAbi").orElse("arm64-v8a").get()
val appMain = rootProject.file("app/src/main")

android {
    namespace = "com.example.minicpm_v_demo"
    compileSdk { version = release(36) { minorApiLevel = 1 } }
    ndkVersion = "27.0.12077973"
    buildFeatures { buildConfig = true }
    defaultConfig {
        buildConfigField("boolean", "MINICPM_EMBEDDED", "true")
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
        ndk { abiFilters.add(targetAbi) }
        externalNativeBuild.cmake {
            targets += listOf("minicpm_v_demo", "minicpm_attribution")
            arguments += listOf(
                "-DCMAKE_BUILD_TYPE=Release", "-DBUILD_SHARED_LIBS=ON",
                "-DLLAMA_BUILD_COMMON=ON", "-DLLAMA_BUILD_TOOLS=OFF",
                "-DLLAMA_OPENSSL=OFF", "-DLLAMA_CURL=OFF", "-DGGML_NATIVE=OFF",
                "-DGGML_LLAMAFILE=ON", "-DGGML_CPU_KLEIDIAI=ON"
            )
            providers.gradleProperty("llamaThreads").orNull?.let { arguments += "-DMINICPM_N_THREADS=$it" }
            providers.gradleProperty("llamaBatchSize").orNull?.let { arguments += "-DMINICPM_BATCH_SIZE=$it" }
            providers.gradleProperty("kleidiSource").orNull?.let {
                val path = rootProject.file(it)
                require(path.resolve("CMakeLists.txt").isFile) { "Invalid kleidiSource: $path" }
                arguments += "-DFETCHCONTENT_SOURCE_DIR_KLEIDIAI_DOWNLOAD=${path.invariantSeparatorsPath}"
            }
        }
    }
    externalNativeBuild.cmake {
        path = appMain.resolve("cpp/CMakeLists.txt")
        version = "4.1.2"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    androidResources { noCompress.addAll(listOf("gguf", "bin", "sqlite3", "onnx")) }
}

// Only consume the app's two generated asset directories, never its APK or manifest.
abstract class StageAssets @Inject constructor(private val fs: FileSystemOperations) : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val inputsFromApp: ConfigurableFileCollection
    @get:OutputDirectory abstract val output: DirectoryProperty
    @TaskAction fun stage() {
        fs.sync { from(inputsFromApp); into(output); duplicatesStrategy = DuplicatesStrategy.FAIL }
    }
}
val stageAssets = tasks.register<StageAssets>("stageSdkAssets") {
    dependsOn(":app:prepareDatabaseBundle", ":app:prepareProgramAssets")
    val generated = project(":app").layout.buildDirectory
    inputsFromApp.from(generated.dir("generated/databaseAssets"), generated.dir("generated/programAssets"))
    output.set(layout.buildDirectory.dir("generated/sdkAssets"))
}
// Exclude launcher/backup/network policy. Color and drawable names like
// "primary" and "ic_send" are common in hosts and only used from XML here.
abstract class StageSdkRes @Inject constructor(private val fs: FileSystemOperations) : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val source: DirectoryProperty
    @get:OutputDirectory abstract val output: DirectoryProperty
    @TaskAction fun stage() {
        fs.sync {
            from(source)
            into(output)
            exclude("mipmap*/**", "xml/**")
            filteringCharset = "UTF-8"
            filesMatching("drawable*/*") { name = "minicpm_$name" }
            filesMatching("**/*.xml") {
                filter { line: String ->
                    line.replace("<color name=\"", "<color name=\"minicpm_")
                        .replace("@color/", "@color/minicpm_")
                        .replace("@drawable/", "@drawable/minicpm_")
                }
            }
        }
    }
}
val stageRes = tasks.register<StageSdkRes>("stageSdkRes") {
    source.set(appMain.resolve("res"))
    output.set(layout.buildDirectory.dir("generated/sdkRes"))
}
androidComponents.onVariants { variant ->
    val output = variant.artifacts.get(SingleArtifact.AAR)
    val variantName = variant.name.replaceFirstChar { it.uppercase() }
    val verifyPaths = tasks.register<Exec>("verify${variantName}HostPaths") {
        group = "verification"
        val checker = rootProject.file("scripts/verify_artifact_paths.py")
        val python = providers.gradleProperty("databasePython").orElse("python3")
        inputs.files(checker, output)
        doFirst { commandLine(python.get(), checker, output.get().asFile) }
    }
    tasks.matching { it.name == "assemble$variantName" }.configureEach { dependsOn(verifyPaths) }

    variant.sources.kotlin?.addStaticSourceDirectory(appMain.resolve("java").absolutePath)
    variant.sources.res?.addGeneratedSourceDirectory(stageRes, StageSdkRes::output)
    variant.sources.assets?.addGeneratedSourceDirectory(stageAssets, StageAssets::output)
}

dependencies {
    api("com.microsoft.onnxruntime:onnxruntime-android:1.27.0")
    api(libs.androidx.core.ktx)
    api(libs.androidx.appcompat)
    api(libs.material)
    api(libs.androidx.constraintlayout)
    api(libs.androidx.lifecycle.runtime.ktx)
    api(libs.androidx.lifecycle.viewmodel.ktx)
    api(libs.androidx.activity.ktx)
    api("androidx.coordinatorlayout:coordinatorlayout:1.2.0")
    api("androidx.recyclerview:recyclerview:1.3.2")
    api("io.noties.markwon:core:4.6.2")
}
