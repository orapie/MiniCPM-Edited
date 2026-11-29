package com.example.minicpm_v_demo.harness

import android.util.Log

/**
 * Emits one machine-readable timing line per turn stage.
 *
 * Keep [traceId] stable for the whole request so `adb logcat -s TURN_TIMING:I`
 * can reconstruct the complete on-device latency timeline.
 */
object TurnTimingLogger {
    const val TAG = "TURN_TIMING"

    fun elapsedMillis(startedAtNanos: Long): Long =
        ((System.nanoTime() - startedAtNanos).coerceAtLeast(0L)) / 1_000_000L

    fun stage(
        traceId: String?,
        stage: String,
        elapsedMillis: Long,
        details: String = "",
    ) {
        if (traceId.isNullOrBlank()) return
        val suffix = details.trim().takeIf(String::isNotEmpty)?.let { " $it" }.orEmpty()
        // android.util.Log is a throwing stub in plain JVM unit tests.
        runCatching {
            Log.i(TAG, "trace_id=$traceId stage=$stage elapsed_ms=$elapsedMillis$suffix")
        }
    }

    fun event(traceId: String?, event: String, details: String = "") {
        if (traceId.isNullOrBlank()) return
        val suffix = details.trim().takeIf(String::isNotEmpty)?.let { " $it" }.orEmpty()
        runCatching {
            Log.i(TAG, "trace_id=$traceId event=$event$suffix")
        }
    }

    inline fun <T> measure(
        traceId: String?,
        stage: String,
        details: String = "",
        block: () -> T,
    ): T {
        val startedAt = System.nanoTime()
        return try {
            block()
        } finally {
            stage(traceId, stage, elapsedMillis(startedAt), details)
        }
    }
}
