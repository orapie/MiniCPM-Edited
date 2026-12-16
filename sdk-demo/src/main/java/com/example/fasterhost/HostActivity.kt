package com.example.fasterhost

import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.example.minicpm_v_demo.MiniCPMSdk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class HostActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sdk = MiniCPMSdk.createHarness(applicationContext)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val status = TextView(this).apply { text = "正在校验本地知识库…" }
        val retry = Button(this).apply { text = "重试初始化" }
        fun prepare(retryInstall: Boolean) {
            retry.visibility = Button.GONE
            lifecycleScope.launch {
                try {
                    val ready = MiniCPMSdk.ensureDatabaseReady(applicationContext, retryInstall)
                    status.text = "知识库 ${ready.bundle.manifest.datasetId} · ${ready.action}"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    status.text = "知识库初始化失败，${e.message}"
                    retry.visibility = Button.VISIBLE
                }
            }
        }
        retry.setOnClickListener { prepare(true) }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 3, pad, pad)
            addView(TextView(context).apply { text = "MiniCPM Faster"; textSize = 26f })
            addView(TextView(context).apply {
                text = "首次使用请先下载模型。可选模型共 ${sdk.availableModels().size} 个。"
                setPadding(0, pad, 0, pad)
            })
            addView(status)
            addView(retry)
            addView(Button(context).apply {
                text = "管理模型"
                setOnClickListener { startActivity(MiniCPMSdk.modelManagerIntent(this@HostActivity)) }
            })
            addView(Button(context).apply {
                text = "打开对话与角色检索"
                setOnClickListener { startActivity(MiniCPMSdk.chatIntent(this@HostActivity)) }
            })
        })
        prepare(false)
    }
}
