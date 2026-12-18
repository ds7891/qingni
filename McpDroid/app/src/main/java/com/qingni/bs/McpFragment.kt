package com.qingni.bs

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment

/** 服务页：MCP Server 的唯一控制台（启动/停止、连接信息、统计、日志）。 */
class McpFragment : Fragment(), Refreshable {
    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var urlText: TextView
    private lateinit var loopText: TextView
    private lateinit var statCalls: TextView
    private lateinit var statFails: TextView
    private lateinit var statUptime: TextView
    private lateinit var statTools: TextView
    private lateinit var logText: TextView
    private lateinit var portInput: EditText
    private lateinit var tokenInput: EditText
    private var lastRunning: Boolean? = null

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            refreshLive()
            handler.postDelayed(this, 2000)
        }
    }

    @SuppressLint("SetTextI18n")
    override fun onCreateView(inflater: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val ctx = requireContext()
        return ctx.page {
            pageHeader("服务", "MCP Server · 工具由外部 AI 客户端调用")

            // 状态 + 地址
            card {
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    statusDot = ctx.dot(D.SUBTLE, 9)
                    addView(statusDot)
                    statusText = TextView(ctx).apply {
                        text = "已停止"; textSize = 17f; setTextColor(D.TEXT); typeface = Typeface.DEFAULT_BOLD
                        setPadding(ctx.dp(9), 0, 0, 0)
                    }
                    addView(statusText)
                })
                urlText = TextView(ctx).apply {
                    text = "启动后显示连接地址"
                    textSize = 13f; setTextColor(D.MUTED); typeface = D.MONO
                    setPadding(0, ctx.dp(10), 0, 0)
                    isClickable = true
                    setOnClickListener {
                        if (McpServer.isRunning) copyText("url", McpServer.connectionUrl())
                    }
                }
                addView(urlText)
                loopText = TextView(ctx).apply {
                    text = "回环地址：启动后显示"
                    textSize = 12f; setTextColor(D.SUBTLE); typeface = D.MONO
                    setPadding(0, ctx.dp(6), 0, 0)
                    isClickable = true
                    setOnClickListener {
                        if (McpServer.isRunning) copyText("loopback", McpServer.loopbackUrl())
                    }
                }
                addView(loopText)
                addView(ctx.hint("局域网地址供外部客户端接入；回环地址 127.0.0.1 供本机 / adb 转发调试。点击地址复制。"))
            }

            // 控制
            card {
                addView(ctx.cardTitle("服务控制"))
                addView(ctx.cap("监听端口"))
                portInput = ctx.input("8899", McpServer.port.toString(), numeric = true, mono = true)
                addView(portInput)
                addView(ctx.cap("访问口令（可选，建议设置）"))
                tokenInput = ctx.input("留空则不校验")
                addView(tokenInput)
                buttonRow(
                    ctx.btn("启动服务", primary = true) {
                        val p = portInput.text.toString().toIntOrNull() ?: McpServer.DEFAULT_PORT
                        val t = tokenInput.text.toString()
                        if (android.os.Build.VERSION.SDK_INT >= 33 &&
                            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2001)
                        }
                        McpService.start(requireContext(), p, t)
                        refreshLive()
                    },
                    ctx.btn("停止", primary = false) {
                        McpService.stop(requireContext())
                        refreshLive()
                    }
                )
                addView(ctx.hint("启动后以前台服务保活，退到后台连接不断。"))
            }

            // 统计
            card {
                addView(ctx.cardTitle("统计"))
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    fun statCell(title: String): TextView {
                        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                        val v = TextView(ctx).apply {
                            text = "0"; textSize = 20f; setTextColor(D.TEXT); typeface = D.MONO
                        }
                        col.addView(v)
                        col.addView(TextView(ctx).apply {
                            text = title; textSize = 11f; setTextColor(D.SUBTLE)
                            setPadding(0, ctx.dp(3), 0, 0)
                        })
                        addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                        return v
                    }
                    statCalls = statCell("累计调用")
                    statFails = statCell("失败")
                    statUptime = statCell("运行时长")
                    statTools = statCell("工具数")
                })
            }

            // 日志
            card {
                addView(ctx.cardTitle("调用日志", "清空") {
                    McpServer.clearLogs()
                    refreshLive()
                })
                logText = TextView(ctx).apply {
                    text = "暂无调用"
                    textSize = 11.5f; setTextColor(D.MUTED); typeface = D.MONO
                    setLineSpacing(ctx.dp(3).toFloat(), 1f)
                }
                addView(logText)
            }

            // 客户端配置
            card {
                addView(ctx.cardTitle("客户端配置"))
                val cfg = TextView(ctx).apply {
                    text = clientConfig()
                    textSize = 11.5f; setTextColor(D.TEXT); typeface = D.MONO
                    background = D.round(D.BG, ctx.dp(9), D.LINE, ctx.dp(1))
                    setPadding(ctx.dp(12), ctx.dp(10), ctx.dp(12), ctx.dp(10))
                    setLineSpacing(ctx.dp(2).toFloat(), 1f)
                }
                addView(cfg)
                buttonRow(
                    ctx.btn("复制配置", primary = true) { copyText("config", cfg.text.toString()) },
                    ctx.btn("复制地址", primary = false) {
                        if (McpServer.isRunning) copyText("url", McpServer.connectionUrl())
                    }
                )
                addView(ctx.hint("填入 Claude Desktop / Cursor / WorkBuddy 等客户端的 MCP 服务器配置即可。"))
            }
        }
    }

    private fun clientConfig(): String {
        val url = if (McpServer.isRunning) McpServer.connectionUrl()
        else "http://<手机IP>:${McpServer.port}/mcp"
        val tokenLine = if (McpServer.token.isNotEmpty()) ",\n      \"X-Auth-Token\": \"${McpServer.token}\"" else ""
        return "{\n  \"mcpServers\": {\n    \"qingni\": {\n      \"url\": \"$url\"$tokenLine\n    }\n  }\n}"
    }

    @SuppressLint("SetTextI18n")
    private fun refreshLive() {
        if (!::statusText.isInitialized) return
        val on = McpServer.isRunning
        if (lastRunning != on) {
            lastRunning = on
            statusDot.background = D.round(if (on) D.GREEN else D.SUBTLE, requireContext().dp(5))
            statusText.text = if (on) "运行中" else "已停止"
            statusText.setTextColor(if (on) D.GREEN else D.TEXT)
        }
        urlText.text = if (on) McpServer.connectionUrl() else "启动后显示连接地址"
        urlText.setTextColor(if (on) D.TEXT else D.SUBTLE)
        loopText.text = if (on) "回环：${McpServer.loopbackUrl()}" else "回环地址：启动后显示"
        loopText.setTextColor(if (on) D.MUTED else D.SUBTLE)

        statCalls.text = McpServer.totalCalls.toString()
        statFails.text = McpServer.failedCalls.toString()
        statUptime.text = if (on && McpServer.startTime > 0) {
            val s = (System.currentTimeMillis() - McpServer.startTime) / 1000
            if (s < 60) "${s}s" else if (s < 3600) "${s / 60}m" else "${s / 3600}h"
        } else "—"
        statTools.text = McpServer.listTools().length().toString()

        val logs = McpServer.recentLogs(12)
        logText.text = if (logs.isEmpty()) "暂无调用" else logs.joinToString("\n") { l ->
            "${l.time}  ${if (l.ok) "✓" else "✗"}  ${l.name}  ${l.costMs}ms"
        }
    }

    override fun onResume() {
        super.onResume()
        if (::portInput.isInitialized && McpServer.isRunning) {
            portInput.setText(McpServer.port.toString())
            tokenInput.setText(McpServer.token)
        }
        refreshLive()
        handler.post(ticker)
    }

    override fun onPause() { super.onPause(); handler.removeCallbacks(ticker) }
    override fun onDestroyView() { handler.removeCallbacks(ticker); super.onDestroyView() }
    override fun onRefresh() = refreshLive()
}
