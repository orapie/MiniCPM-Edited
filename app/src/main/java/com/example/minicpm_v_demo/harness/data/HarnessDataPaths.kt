package com.example.minicpm_v_demo.harness.data

import com.example.minicpm_v_demo.miniCpmRoot

import android.content.Context
import java.io.File

/** 集中维护应用私有目录中的会话、记忆、设置和诊断路径。 */
data class HarnessDataPaths(val rootDir: File) {
    val sessionsDir: File get() = File(rootDir, "sessions")
    val memoryDir: File get() = File(rootDir, "memory")
    val settingsDir: File get() = File(rootDir, "settings")
    /** Developer-only, content-free RAG selection traces. */
    val diagnosticsDir: File get() = File(rootDir, "diagnostics")
    val ragTurnTraceFile: File get() = File(diagnosticsDir, "rag_turn_trace.jsonl")

    fun ensureRuntimeDirs() {
        listOf(rootDir, sessionsDir, memoryDir, settingsDir, diagnosticsDir).forEach { directory ->
            check(directory.isDirectory || directory.mkdirs() || directory.isDirectory) {
                "Failed to create Harness directory: ${directory.absolutePath}"
            }
        }
    }

    companion object {
        fun from(context: Context): HarnessDataPaths =
            HarnessDataPaths(File(context.miniCpmRoot, "harness"))
    }
}
