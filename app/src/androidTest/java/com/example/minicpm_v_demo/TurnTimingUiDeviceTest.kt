package com.example.minicpm_v_demo

import android.content.Intent
import android.util.Log
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.minicpm_v_demo.harness.attribution.AttributionFeatureFlags
import com.example.minicpm_v_demo.harness.rag.RagMode
import com.example.minicpm_v_demo.harness.session.ChatSessionStore
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Drives one real MainActivity turn while TURN_TIMING is collected from logcat. */
@RunWith(AndroidJUnit4::class)
class TurnTimingUiDeviceTest {
    @Test
    fun submitChineseCharacterRagSuite() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val route = InstrumentationRegistry.getArguments().getString("roleplayRoute") ?: "legacy"
        require(route == "legacy" || route == "compact") { "roleplayRoute must be legacy or compact" }
        val flags = AttributionFeatureFlags(context)
        val previous = flags.useLegacyRoleplayRoute
        flags.setUseLegacyRoleplayRoute(route == "legacy")
        try {
            submitSuite(instrumentation, route)
        } finally {
            flags.setUseLegacyRoleplayRoute(previous)
        }
    }

    private fun submitSuite(instrumentation: android.app.Instrumentation, route: String) {
        val context = instrumentation.targetContext
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val activity = instrumentation.startActivitySync(intent) as MainActivity

        val input = activity.findViewById<EditText>(R.id.et_input)
        val send = activity.findViewById<android.view.View>(R.id.btn_send)

        assertTrue("model did not become ready", waitUntil(120_000) {
            onMain(instrumentation) {
                input.isEnabled && send.isEnabled &&
                    activity.findViewById<android.view.View>(R.id.database_status).visibility != android.view.View.VISIBLE
            }
        })

        val ragModeField = MainActivity::class.java.getDeclaredField("currentRagMode")
            .apply { isAccessible = true }
        instrumentation.runOnMainSync {
            ragModeField.set(activity, RagMode.CHARACTER_RAG)
        }

        // Reset explicit history between cases. Each route manages its native context as it does in the app.
        val clearChatUiMethod = MainActivity::class.java.getDeclaredMethod("clearChatUI")
            .apply { isAccessible = true }
        val currentSessionField = MainActivity::class.java.getDeclaredField("currentSession")
            .apply { isAccessible = true }
        val sessionStoreField = MainActivity::class.java.getDeclaredField("sessionStore")
            .apply { isAccessible = true }
        val cases = listOf(
            QuestionCase("q01_identity", "你是谁？"),
            QuestionCase("q02_profession", "你以前在大学教什么？"),
            QuestionCase("q03_relationship_zhuang", "庄颜对你意味着什么？"),
            QuestionCase("q04_axioms", "叶文洁提出的宇宙社会学公理是什么？"),
            QuestionCase("q05_walldfacer", "你为什么会成为面壁者？"),
            QuestionCase("q06_relationship_shi", "史强是一个怎样的人？"),
            QuestionCase("q07_dark_forest", "你对黑暗森林法则怎么看？"),
            QuestionCase("q08_unknown", "你知道我的手机密码吗？"),
            QuestionCase("q09_hypothetical", "如果庄颜离开你，你会怎么做？"),
            QuestionCase("q10_concise_goal", "用一句话说明你现在最重要的目标。"),
        )

        cases.forEach { case ->
            instrumentation.runOnMainSync {
                (sessionStoreField.get(activity) as ChatSessionStore).clearRecentSession()
                currentSessionField.set(activity, null)
                clearChatUiMethod.invoke(activity)
            }

            Log.i(CASE_TAG, "case_id=${case.id} event=case_start route=$route question=${case.question}")
            instrumentation.runOnMainSync {
                input.setText(case.question)
                send.performClick()
            }

            assertTrue("${case.id}: turn did not enter busy state", waitUntil(10_000) {
                onMain(instrumentation) { !send.isEnabled }
            })
            assertTrue("${case.id}: turn did not finish within eight minutes", waitUntilStable(480_000, 750) {
                onMain(instrumentation) { input.isEnabled && send.isEnabled }
            })
            Log.i(CASE_TAG, "case_id=${case.id} event=case_end")
        }
    }

    private fun onMain(
        instrumentation: android.app.Instrumentation,
        block: () -> Boolean,
    ): Boolean {
        var result = false
        instrumentation.runOnMainSync { result = block() }
        return result
    }

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(250)
        }
        return condition()
    }

    private fun waitUntilStable(timeoutMs: Long, stableMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        var stableSince = 0L
        while (System.currentTimeMillis() < deadline) {
            if (condition()) {
                if (stableSince == 0L) stableSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - stableSince >= stableMs) return true
            } else {
                stableSince = 0L
            }
            Thread.sleep(100)
        }
        return false
    }

    private data class QuestionCase(val id: String, val question: String)

    companion object {
        private const val CASE_TAG = "TURN_TIMING_CASE"
    }
}
