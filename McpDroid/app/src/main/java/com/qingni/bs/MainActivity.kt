package com.qingni.bs

import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var container: FrameLayout
    private var currentTag = "service"
    private val tabLabels = linkedMapOf<String, TextView>()
    private val tabBars = linkedMapOf<String, View>()

    private val permListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        val granted = grantResult == PackageManager.PERMISSION_GRANTED
        Toast.makeText(this, if (granted) "Shizuku 已授权" else "Shizuku 授权被拒绝", Toast.LENGTH_SHORT).show()
        // 授权成功但镜像缺失时，自动后台重建，确保 Shizuku 通道即刻可用
        if (granted && !Rootfs.mirrorReady && Rootfs.ready) {
            Toast.makeText(this, "正在后台重建 Shizuku 环境镜像…", Toast.LENGTH_SHORT).show()
            Thread {
                try {
                    Rootfs.ensureMirror(App.ctx, force = true) { _, _ -> }
                    App.refreshRootfsState()
                    runOnUiThread { refreshCurrent() }
                } catch (_: Throwable) {}
            }.apply { isDaemon = true; start() }
        }
        refreshCurrent()
    }
    private val binderReceived = Shizuku.OnBinderReceivedListener { refreshCurrent() }
    private val binderDead = Shizuku.OnBinderDeadListener { refreshCurrent() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(D.BG)
        }
        container = FrameLayout(this).apply {
            id = View.generateViewId()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(container)

        // 细分割线 + 自定义极简底部 tab 栏
        root.addView(View(this).apply {
            setBackgroundColor(D.LINE)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        })
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(D.SURFACE)
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(54))
        }
        fun addTab(tag: String, title: String) {
            val tab = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                setOnClickListener { select(tag) }
            }
            val indicator = View(this).apply {
                background = D.round(D.TEXT, dp(1))
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(2)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    topMargin = dp(7); bottomMargin = dp(7)
                }
            }
            indicator.visibility = View.INVISIBLE
            tab.addView(indicator)
            val label = TextView(this).apply {
                text = title
                textSize = 13f
                setTextColor(D.MUTED)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            tab.addView(label)
            bar.addView(tab, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            tabBars[tag] = indicator
            tabLabels[tag] = label
        }
        addTab("service", "服务")
        addTab("tools", "工具")
        addTab("settings", "设置")
        root.addView(bar)
        setContentView(root)

        try {
            Shizuku.addRequestPermissionResultListener(permListener)
            Shizuku.addBinderReceivedListener(binderReceived)
            Shizuku.addBinderDeadListener(binderDead)
        } catch (_: Throwable) {}
        select("service")

        // 环境完整性检测：首次未安装→直接弹出安装进度弹窗；不完整→询问是否补全
        checkRootfsOnStart()
    }

    private fun dp(v: Int): Int = D.dp(this, v)

    /** 启动时按环境状态决定弹窗 */
    private fun checkRootfsOnStart() {
        when (Rootfs.status(this)) {
            Rootfs.EnvState.COMPLETE -> {
                App.refreshRootfsState()
                // 完整但镜像缺失时，静默补建镜像（不打扰用户）
                if (!Rootfs.mirrorReady) {
                    Thread {
                        Rootfs.ensure(App.ctx, onlyMissing = true) { _, _ -> }
                        App.refreshRootfsState()
                    }.apply { isDaemon = true; start() }
                }
            }
            Rootfs.EnvState.MISSING -> {
                App.rootfsState = "正在安装完整环境..."
                showInstallDialog(onlyMissing = false, canCancel = false)
            }
            Rootfs.EnvState.INCOMPLETE -> {
                App.rootfsState = "内置环境不完整"
                AlertDialog.Builder(this)
                    .setTitle("内置环境不完整")
                    .setMessage("检测到内置环境未完整安装（Python 或工具缺失）。\n\n是否继续安装缺失的部分？\n选择「取消」将保持当前状态。")
                    .setNegativeButton("取消") { _, _ ->
                        App.refreshRootfsState()
                        refreshCurrent()
                    }
                    .setPositiveButton("继续安装") { _, _ ->
                        showInstallDialog(onlyMissing = true, canCancel = false)
                    }
                    .setCancelable(false)
                    .show()
            }
        }
    }

    /** 带进度条的安装弹窗（供启动检测与设置页手动重装共用） */
    fun showInstallDialog(onlyMissing: Boolean, canCancel: Boolean, force: Boolean = false) {
        if (isFinishing || isDestroyed) return
        val padding = dp(20)
        val percentText = TextView(this).apply {
            text = "准备中 0%"
            textSize = 14f
            setTextColor(D.TEXT)
        }
        val detailText = TextView(this).apply {
            text = "正在准备内置环境..."
            textSize = 12f
            setTextColor(D.MUTED)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, padding, 0, 0)
            addView(percentText)
            addView(progressBar)
            addView(detailText)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (onlyMissing) "正在补全环境" else "正在解压，安装完整环境")
            .setMessage("首次使用需将完整 Python 与终端工具解压到本机（约 670 MB），请勿关闭应用。")
            .setView(box)
            .setCancelable(canCancel)
            .create()
        dialog.show()

        Thread {
            var result: String
            try {
                result = Rootfs.ensure(App.ctx, force = force, onlyMissing = onlyMissing) { percent, msg ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            progressBar.progress = percent
                            percentText.text = "$percent%"
                            detailText.text = msg
                            App.rootfsState = msg
                        }
                    }
                }
            } catch (t: Throwable) {
                result = "安装异常：${t.message}"
            }
            App.mark("rootfs dialog ensure done: $result")
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                try { dialog.dismiss() } catch (_: Throwable) {}
                App.refreshRootfsState()
                refreshCurrent()
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("环境安装完成")
                    .setMessage(result)
                    .setPositiveButton("知道了", null)
                    .setCancelable(true)
                    .show()
            }
        }.apply { isDaemon = true; start() }
    }

    private fun select(tag: String) {
        if (tag == currentTag && supportFragmentManager.findFragmentByTag(tag) != null) return
        currentTag = tag
        tabLabels.forEach { (t, label) ->
            val on = t == tag
            label.setTextColor(if (on) D.TEXT else D.MUTED)
            label.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            tabBars[t]?.visibility = if (on) View.VISIBLE else View.INVISIBLE
        }
        val frag: Fragment = when (tag) {
            "tools" -> ToolsFragment()
            "settings" -> SettingsFragment()
            else -> McpFragment()
        }
        supportFragmentManager.beginTransaction().replace(container.id, frag, tag).commitAllowingStateLoss()
    }

    private fun refreshCurrent() {
        val frag = supportFragmentManager.findFragmentByTag(currentTag)
        if (frag is Refreshable) frag.onRefresh()
    }

    override fun onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(permListener)
            Shizuku.removeBinderReceivedListener(binderReceived)
            Shizuku.removeBinderDeadListener(binderDead)
        } catch (_: Throwable) {}
        super.onDestroy()
    }
}

interface Refreshable { fun onRefresh() }
