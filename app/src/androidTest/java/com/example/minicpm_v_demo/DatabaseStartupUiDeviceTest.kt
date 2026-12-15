package com.example.minicpm_v_demo

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.minicpm_v_demo.harness.data.AssetBootstrapper
import com.example.minicpm_v_demo.harness.data.database.DatabaseRuntime
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Hold the process task open and then fail it, without touching any installed files or messages. */
@RunWith(AndroidJUnit4::class)
class DatabaseStartupUiDeviceTest {
    @Test fun plainChatStaysEnabledAndFailedStartupRetriesOnceInProcess() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(LlamaEngine.modelFile(context, LlamaEngine.getSelectedModel(context)).isFile)
        assertTrue(AssetBootstrapper.awaitStartup(120_000))
        val task = AssetBootstrapper::class.java.getDeclaredField("startup").apply { isAccessible = true }
        val result = DatabaseRuntime::class.java.getDeclaredField("installation").apply { isAccessible = true }
        val original = task.get(AssetBootstrapper)
        val ready = checkNotNull(DatabaseRuntime.installation)
        val expectedFingerprint = DatabaseRuntime.requireBundle().manifest.datasetFingerprint
        val waiting = CompletableDeferred<Unit>()
        fun awaitUi(condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 60_000
            while (SystemClock.elapsedRealtime() < deadline) {
                var done = false
                instrumentation.runOnMainSync { done = condition() }
                if (done) return
                SystemClock.sleep(50)
            }
            error("Timed out waiting for database UI")
        }
        var launched: MainActivity? = null
        try {
            task.set(AssetBootstrapper, waiting)
            result.set(DatabaseRuntime, null)
            val activity = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            launched = activity
            val send = activity.findViewById<View>(R.id.btn_send)
            val status = activity.findViewById<TextView>(R.id.database_status)
            awaitUi { send.isEnabled }
            instrumentation.runOnMainSync {
                assertEquals(activity.getString(R.string.database_preparing), status.text.toString())
                activity.findViewById<View>(R.id.btn_character).performClick()
                assertSame(waiting, task.get(AssetBootstrapper))
            }
            waiting.complete(Unit)
            awaitUi { status.isEnabled && status.text.toString() == activity.getString(R.string.database_retry) }
            instrumentation.runOnMainSync {
                assertTrue(send.isEnabled)
                status.performClick()
                val retry = task.get(AssetBootstrapper)
                assertNotSame(waiting, retry)
                activity.findViewById<View>(R.id.btn_character).performClick()
                assertSame(retry, task.get(AssetBootstrapper))
            }
            awaitUi { status.visibility != View.VISIBLE && send.isEnabled }
            assertEquals(expectedFingerprint, DatabaseRuntime.requireBundle().manifest.datasetFingerprint)
        } finally {
            waiting.complete(Unit)
            instrumentation.runOnMainSync { launched?.finish() }
            instrumentation.waitForIdleSync()
            task.set(AssetBootstrapper, original)
            result.set(DatabaseRuntime, ready)
        }
    }
}
