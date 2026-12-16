package com.example.minicpm_v_demo.harness.data

import com.example.minicpm_v_demo.miniCpmRoot

import android.content.Context
import com.example.minicpm_v_demo.harness.data.database.DatabaseInstallResult
import com.example.minicpm_v_demo.harness.data.database.DatabaseRuntime
import android.util.Log
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** 在后台准备运行目录与程序模板，再交由 DatabaseRuntime 安装并发布当前数据包。 */
object AssetBootstrapper {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var startup: Deferred<Unit>? = null

    /** Activity recreation joins the process job. Only a failed attempt may be restarted. */
    @Synchronized
    fun startAsync(context: Context, retry: Boolean = false): Deferred<Unit> {
        startup?.let {
            if (!it.isCompleted || !retry || DatabaseRuntime.installation is DatabaseInstallResult.Ready) return it
        }
        val application = context.applicationContext
        return scope.async<Unit> {
            val start = System.nanoTime()
            try {
                bootstrap(application)
                val elapsed = (System.nanoTime() - start) / 1_000_000
                DatabaseRuntime.installation?.let { Log.i("DatabaseInstallation", "${it.toLogLine()} elapsed_ms=$elapsed") }
            } catch (error: Exception) {
                Log.e("AssetBootstrapper", "Failed to initialize database assets", error)
            }
        }.also { startup = it }
    }

    /** Blocking compatibility entry for instrumented tests only. */
    fun awaitStartup(timeoutMillis: Long): Boolean {
        val attempt = startup ?: return false
        return runBlocking { withTimeoutOrNull(timeoutMillis) { attempt.await(); true } ?: false }
    }

    fun bootstrap(context: Context): HarnessDataPaths {
        val paths = HarnessDataPaths.from(context.applicationContext)
        paths.ensureRuntimeDirs()
        // Explicit program-resource allowlist. Knowledge is installed only by
        // DatabaseBundleInstaller, never copied from the old Harness tree.
        val programAssets = listOf(
            "prompts/roleplay_system.prompt",
            "prompts/final_prompt_rewriter_system.prompt",
            "prompts/compact_roleplay_system.prompt",
        )
        programAssets.forEach { relative ->
            val target = File(context.miniCpmRoot, "program/$relative")
            check(target.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
            context.assets.open(relative).use { input -> target.outputStream().use { input.copyTo(it) } }
        }
        DatabaseRuntime.initialize(context)
        return paths
    }

}
