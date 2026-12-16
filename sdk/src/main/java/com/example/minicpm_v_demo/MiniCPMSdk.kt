package com.example.minicpm_v_demo

import android.content.Context
import android.content.Intent
import com.example.minicpm_v_demo.harness.HarnessFacade
import com.example.minicpm_v_demo.harness.data.AssetBootstrapper
import com.example.minicpm_v_demo.harness.data.database.DatabaseInstallResult
import com.example.minicpm_v_demo.harness.data.database.DatabaseRuntime

/** Public SDK entry points. All facades share the process's native engines. */
object MiniCPMSdk {
    @JvmStatic
    fun initialize(context: Context) {
        AssetBootstrapper.startAsync(context.applicationContext)
    }

    /** Blocking compatibility API. Call off the main thread after initialize. */
    @JvmStatic
    fun awaitInitialization(timeoutMillis: Long): Boolean =
        AssetBootstrapper.awaitStartup(timeoutMillis) &&
            DatabaseRuntime.installation is DatabaseInstallResult.Ready

    /** Suspends until installation ends. A failed install can be retried explicitly. */
    suspend fun ensureDatabaseReady(context: Context, retry: Boolean = false): DatabaseInstallResult.Ready {
        AssetBootstrapper.startAsync(context.applicationContext, retry).await()
        return when (val result = DatabaseRuntime.installation) {
            is DatabaseInstallResult.Ready -> result
            is DatabaseInstallResult.Unavailable -> error(result.reason)
            null -> error("MiniCPM asset bootstrap failed")
        }
    }

    @JvmStatic
    fun createHarness(context: Context): HarnessFacade {
        initialize(context)
        return HarnessFacade.getInstance(context.applicationContext)
    }

    /** Start from an Activity to use the complete roleplay, retrieval and session flow. */
    @JvmStatic
    fun chatIntent(context: Context) = Intent(context, MainActivity::class.java)

    @JvmStatic
    fun modelManagerIntent(context: Context) = Intent(context, ModelManagerActivity::class.java)
}
