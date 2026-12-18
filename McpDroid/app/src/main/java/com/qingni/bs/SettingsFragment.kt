package com.qingni.bs

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment

/** 设置页：授权、运行通道与内置环境状态（所有业务能力仍只通过 MCP 工具调用）。 */
class SettingsFragment : Fragment(), Refreshable {

    private lateinit var channelText: TextView
    private lateinit var permText: TextView
    private lateinit var envStateText: TextView
    private lateinit var envInfoText: TextView

    @SuppressLint("SetTextI18n")
    override fun onCreateView(inflater: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val ctx = requireContext()
        return ctx.page {
            pageHeader("设置", "权限、运行通道与内置环境")

            // 运行通道
            card {
                addView(ctx.cardTitle("运行通道"))
                channelText = TextView(ctx).apply {
                    text = "检测中…"; textSize = 12.5f; setTextColor(D.MUTED)
                    setLineSpacing(ctx.dp(3).toFloat(), 1f)
                }
                addView(channelText)
                buttonRow(
                    ctx.btn("重新检测", primary = false) { detectChannels() },
                    ctx.btn("Shizuku 授权", primary = false) {
                        Shell.requestShizukuPermission(Permissions.REQ_SHIZUKU)
                    }
                )
                buttonRow(
                    ctx.btn("重建 Shizuku 镜像", primary = false) { rebuildMirror() },
                    ctx.btn("刷新", primary = true) { detectChannels() }
                )
                addView(ctx.hint("Shizuku 为 shell 用户，无法读取 App 私有目录，必须先将内置环境镜像到 /data/local/tmp。镜像缺失时 Shizuku 通道不可用，点「重建 Shizuku 镜像」即可恢复。"))
            }

            // 权限
            card {
                addView(ctx.cardTitle("应用权限"))
                permText = TextView(ctx).apply {
                    textSize = 12.5f; setTextColor(D.MUTED)
                    setLineSpacing(ctx.dp(3).toFloat(), 1f)
                }
                addView(permText)
                buttonRow(
                    ctx.btn("全部文件访问", primary = false) { Permissions.requestStorage(requireActivity()) },
                    ctx.btn("安装未知应用", primary = false) { Permissions.requestInstallPermission(requireActivity()) }
                )
                buttonRow(
                    ctx.btn("悬浮窗", primary = false) { Permissions.requestOverlayPermission(requireActivity()) },
                    ctx.btn("刷新状态", primary = true) { refreshPerms() }
                )
            }

            // 内置环境
            card {
                addView(ctx.cardTitle("内置环境"))
                envStateText = TextView(ctx).apply {
                    text = App.rootfsState; textSize = 12.5f; setTextColor(D.TEXT)
                }
                addView(envStateText)
                envInfoText = TextView(ctx).apply {
                    text = "读取中…"; textSize = 12f; setTextColor(D.MUTED); typeface = D.MONO
                    setPadding(0, ctx.dp(8), 0, 0)
                    setLineSpacing(ctx.dp(3).toFloat(), 1f)
                }
                addView(envInfoText)
                buttonRow(
                    ctx.btn("刷新", primary = false) { refreshEnv() },
                    ctx.btn("重新安装完整环境", primary = true) {
                        (activity as? MainActivity)?.showInstallDialog(onlyMissing = false, canCancel = true, force = true)
                    }
                )
                addView(ctx.hint("内置 rootfs 含完整 Python 3.14、pip 与 500+ 命令行工具，作为 MCP 工具 python_exec / shell_exec 的底座。"))
            }

            // 关于
            card {
                addView(ctx.cardTitle("关于"))
                addView(TextView(ctx).apply {
                    text = "清逆  ·  ${BuildConfig.VERSION_NAME}\n${BuildConfig.APPLICATION_ID}"
                    textSize = 12.5f; setTextColor(D.MUTED); typeface = D.MONO
                    setLineSpacing(ctx.dp(3).toFloat(), 1f)
                })
                addView(ctx.hint("清逆是一个 MCP 工具载体：APK 解包/重打包/重签名、终端、Python、网页抓取、截图与触摸等全部能力，均以 MCP 工具形式暴露给外部 AI 客户端调用。"))
                buttonRow(
                    ctx.btn("加入官方交流群", primary = true) { openGroup(GROUP_URL) },
                    ctx.btn("通知群", primary = false) { openGroup(NOTICE_URL) }
                )
            }
        }
    }

    companion object {
        private const val GROUP_URL =
            "https://qun.qq.com/universal-share/share?ac=1&authKey=XiLOdvbUeOD8MG2FhGjmmREJE0%2BEYjTIA8kGNgoPvORW9Ad5x3se1Meda4DT9CUT&busi_data=eyJncm91cENvZGUiOiIxMTAzNTAyNjQ5IiwidG9rZW4iOiJVVW1uWHpDTmlsNjNVK2d1bE5iYjQ5NXBiejR4em1mQitIVnBqU2o1WmFPb0ZyNEcrQ201SEZFVEVTZHpBWDFaIiwidWluIjoiMzc3NDcyNDI3MiJ9&data=3IL07U0ncISR-ZV4xzzaAY8ZXC8uH1-JydsVHsy0e4xjFobTl_wLMsNShjTwax9q4K49sV0M3J21Od5RYOb3Cg&svctype=4&tempid=h5_group_info"
        // 通知群：暂与主群相同，拿到独立链接后替换此处即可
        private const val NOTICE_URL = GROUP_URL
    }

    /** 用系统浏览器打开群链接 */
    private fun openGroup(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (_: Throwable) {
        }
    }

    /** 重建 Shizuku/Root 环境镜像（带进度提示） */
    private fun rebuildMirror() {
        if (!::channelText.isInitialized) return
        channelText.text = "正在重建 Shizuku 镜像…"
        runAsync({
            Rootfs.ensureMirror(requireContext(), force = true) { _, msg -> Unit }
        }) {
            channelText.text = it
            detectChannels()
        }
    }

    private fun detectChannels() {
        if (!::channelText.isInitialized) return
        channelText.text = "检测中…"
        runAsync({
            buildString {
                val sz = Shell.isShizukuAvailable()
                val granted = Shell.isShizukuGranted()
                val root = Shell.isRootAvailable()
                appendLine("普通用户    可用")
                appendLine("Shizuku     服务${if (sz) "已连接" else "未连接"} / 授权${if (granted) "已授予" else "未授予"}")
                appendLine("Shizuku 镜像 ${if (Rootfs.mirrorReady) "就绪" else "缺失 → 点「重建」"}")
                appendLine("Shizuku 可用 ${if (Shell.isShizukuReady()) "是" else "否"}")
                append("Root        ${if (root) "可用" else "不可用"}")
            }
        }) { channelText.text = it }
    }

    private fun refreshPerms() {
        if (!::permText.isInitialized) return
        permText.text = Permissions.statusLines().joinToString("\n") { (name, ok) ->
            "${if (ok) "已授权" else "未授权"}    $name"
        }
    }

    private fun refreshEnv() {
        if (!::envInfoText.isInitialized) return
        if (::envStateText.isInitialized) envStateText.text = App.rootfsState
        envInfoText.text = "读取中…"
        runAsync({
            val py = PythonTools.version().lineSequence().firstOrNull()?.trim() ?: "Python 不可用"
            val tools = Rootfs.toolList().size
            "Python      $py\n" +
                "命令数      $tools\n" +
                "普通模式    ${Rootfs.PREFIX} (${if (Rootfs.ready) "就绪" else "未就绪"})\n" +
                "Shizuku 镜像 ${Rootfs.MIRROR} (${if (Rootfs.mirrorReady) "就绪" else "未就绪"})"
        }) { envInfoText.text = it }
    }

    private fun reinitEnv() {
        if (!::envStateText.isInitialized) return
        envStateText.text = "正在重新解压内置环境…"
        runAsync({ Rootfs.ensure(requireContext(), force = true) { _, msg -> activity?.runOnUiThread { envStateText.text = msg } } }) {
            envStateText.text = it
            refreshEnv()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPerms()
        refreshEnv()
        detectChannels()
    }

    override fun onRefresh() {
        refreshPerms()
        detectChannels()
    }
}
