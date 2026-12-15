package com.example.minicpm_v_demo.harness.data.database

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.minicpm_v_demo.harness.data.AssetBootstrapper
import com.example.minicpm_v_demo.harness.rag.AndroidRagOrchestrator
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ApkStartupDeviceTest {
    @Test fun freshReuseAndRepairUseRealApkInIsolatedDirectory() {
        assertTrue(AssetBootstrapper.awaitStartup(120_000))
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(app.cacheDir, "startup-${UUID.randomUUID()}").canonicalFile
        val installer = DatabaseBundleInstaller(root)
        val source = ApkDatabaseBundleSource(app.assets)
        val template = File(app.filesDir, "program/prompts/roleplay_system.prompt")
        fun install(action: DatabaseInstallAction): DatabaseBundleHandle {
            val start = SystemClock.elapsedRealtime()
            val result = installer.install(source) as DatabaseInstallResult.Ready
            val installed = SystemClock.elapsedRealtime()
            assertEquals(action, result.action)
            assertEquals(DatabaseRuntime.requireBundle().validated.authorizedFacts, result.bundle.validated.authorizedFacts)
            AndroidRagOrchestrator.fromBundle(result.bundle, template).use {
                assertEquals(result.bundle.validated.characterIds, it.availableCharacters().map { card -> card.npcId }.toSet())
            }
            Log.i("DbStartupTest", "action=$action install_ms=${installed - start} total_ms=${SystemClock.elapsedRealtime() - start}")
            return result.bundle
        }
        try {
            install(DatabaseInstallAction.INSTALLED)
            val bundle = install(DatabaseInstallAction.UNCHANGED)
            val index = bundle.paths.resolve(bundle.manifest.paths.getValue("vector_index"))
            RandomAccessFile(index, "rw").use {
                val byte = it.read()
                it.seek(0)
                it.write(byte xor 1)
            }
            assertTrue(runCatching { AndroidRagOrchestrator.fromBundle(bundle, template).close() }.isFailure)
            install(DatabaseInstallAction.REPAIRED)
        } finally {
            root.deleteRecursively()
        }
    }
}
