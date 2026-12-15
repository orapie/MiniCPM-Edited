package com.example.minicpm_v_demo

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.minicpm_v_demo.harness.HarnessFacade
import com.example.minicpm_v_demo.harness.attribution.AttributionFeatureFlags
import com.example.minicpm_v_demo.harness.attribution.AttributionModelStore
import com.example.minicpm_v_demo.harness.data.HarnessDataPaths
import com.example.minicpm_v_demo.harness.data.database.DatabaseIdentity
import com.example.minicpm_v_demo.harness.data.database.DatabaseRuntime
import com.example.minicpm_v_demo.harness.rag.RagMode
import com.example.minicpm_v_demo.harness.session.ChatSessionStore
import com.example.minicpm_v_demo.harness.session.MemoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Check the actual TextView during native decoding, using the selected route and isolated stores. */
@RunWith(AndroidJUnit4::class)
class RoleplayStreamingUiDeviceTest {
    @Test fun visibleReplyGrowsWhileModelBIsGenerating() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val legacy = AttributionFeatureFlags(context).useLegacyRoleplayRoute
        assumeTrue(LlamaEngine.modelFile(context, LlamaEngine.getSelectedModel(context)).isFile)
        assumeTrue(legacy || AttributionModelStore(context).getSelectedModelFiles().llmFile.isFile)
        val paths = HarnessDataPaths(File(context.cacheDir, "stream-test-${UUID.randomUUID()}"))
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
        fun awaitUi(condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 180_000L
            while (SystemClock.elapsedRealtime() < deadline) {
                var done = false
                instrumentation.runOnMainSync { done = condition() }
                if (done) return
                SystemClock.sleep(25)
            }
            error("Timed out waiting for chat UI")
        }
        try {
            val send = activity.findViewById<View>(R.id.btn_send)
            val chat = activity.findViewById<RecyclerView>(R.id.recycler_chat)
            val harness = field("harness").get(activity) as HarnessFacade
            awaitUi { send.isEnabled && field("ragOrchestrator").get(activity) != null }
            val store = ChatSessionStore(paths, DatabaseIdentity.from(DatabaseRuntime.requireBundle()))
            var start = 0L
            instrumentation.runOnMainSync {
                field("sessionStore").set(activity, store)
                field("memoryStore").set(activity, MemoryStore(paths))
                field("ragTurnTraceWriter").set(activity, null)
                field("currentSession").set(activity, null)
                field("currentCharacterId").set(activity, "luo_ji")
                field("currentStoryCutoff").set(activity, "evt-125")
                field("currentRagMode").set(activity, RagMode.CHARACTER_RAG)
                activity.findViewById<EditText>(R.id.et_input).setText("丁仪进入冬眠后，打算什么时候醒来、最想亲眼看到什么？")
                start = SystemClock.elapsedRealtime()
                send.performClick()
                check(!send.isEnabled)
            }
            val frames = mutableListOf<String>()
            var firstMs: Long? = null
            var finalText = ""
            awaitUi {
                val last = chat.findViewHolderForAdapterPosition(chat.adapter!!.itemCount - 1)?.itemView
                val text = last?.findViewById<TextView>(R.id.tv_ai_text)
                val stop = last?.findViewById<View>(R.id.btn_stop_generating)
                if (text == null || !text.isShown || text.text.isBlank()) return@awaitUi false
                val visible = text.text.toString()
                if (harness.state.value is LlamaState.Generating && stop?.isShown == true) {
                    check("<think>" !in visible && "</think>" !in visible)
                    if (firstMs == null) firstMs = SystemClock.elapsedRealtime() - start
                    if (frames.lastOrNull() != visible) frames += visible
                }
                if (!send.isEnabled || stop?.isShown != false) return@awaitUi false
                finalText = visible
                true
            }
            Log.i("STREAM_UI", "legacy=$legacy frames=${frames.size} first_ms=$firstMs " +
                "complete_ms=${SystemClock.elapsedRealtime() - start} final_chars=${finalText.length}")
            assertTrue("No growing text during native decoding",
                frames.zipWithNext().any { (a, b) -> b.length > a.length && b.startsWith(a) })
            val saved = requireNotNull(store.loadRecentSession()).turns.single()
            assertEquals(finalText, saved.assistantText)

            // Stop the next turn after at least one visible fragment. The draft must not become history.
            instrumentation.runOnMainSync {
                activity.findViewById<EditText>(R.id.et_input).setText("请先说出你的名字，再用一句话和我打招呼。")
                send.performClick()
                check(!send.isEnabled)
            }
            awaitUi {
                val row = chat.findViewHolderForAdapterPosition(chat.adapter!!.itemCount - 1)?.itemView
                val stop = row?.findViewById<View>(R.id.btn_stop_generating)
                val text = row?.findViewById<TextView>(R.id.tv_ai_text)
                if (send.isEnabled) error("Second turn ended before Stop could be pressed")
                if (stop?.isShown != true || text?.isShown != true || text.text.isBlank()) return@awaitUi false
                stop.performClick()
            }
            awaitUi { send.isEnabled && harness.state.value is LlamaState.ModelReady }
            assertEquals(listOf(saved), store.loadRecentSession()?.turns)
            assertEquals(1, MemoryStore(paths).listRecords().size)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
            paths.rootDir.deleteRecursively()
        }
    }
}
