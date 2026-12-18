package com.qingni.bs

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import androidx.fragment.app.Fragment
import java.io.File
import java.util.concurrent.Executors

private val bg = Executors.newCachedThreadPool()

private fun Fragment.runBg(task: () -> String, update: (String) -> Unit) {
    bg.execute {
        val res = try { task() } catch (e: Exception) { "错误: ${e.message}" }
        activity?.runOnUiThread { update(res) }
    }
}

/** 终端页 */
class TerminalFragment : Fragment(), Refreshable {
    private lateinit var out: TextView
    private lateinit var modeSpinner: Spinner
    private val history = mutableListOf<String>()
    private var histIdx = -1

    @SuppressLint("SetTextI18n")
    override fun onCreateView(inflater: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val modes = ShellMode.values().map { it.label }
        return requireContext().scrollable {
            section("终端执行通道") {
                addView(TextView(context).apply {
                    text = "普通用户无需额外授权；Shizuku / Root 需先在「权限」页授权"
                    textSize = 12f; setTextColor(Color.parseColor("#666666"))
                })
                modeSpinner = Spinner(context).apply {
                    adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, modes)
                }
                addView(modeSpinner)
                actions(
                    "检测权限" to {
                        modeSpinner.setSelection(Shell.bestMode().ordinal)
                        out.text = "已自动选择最高可用通道：${Shell.bestMode().label}\n" +
                            Permissions.statusLines().joinToString("\n") { "${it.first}: ${if (it.second) "是" else "否"}" }
                    },
                    "清屏" to { out.text = "" }
                )
            }
            section("交互式 Shell") {
                val input = EditText(context).apply {
                    hint = "输入命令，如: id / pm list packages / input tap 100 200"
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or
                            android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    setPadding(14, 10, 14, 10)
                    setBackgroundColor(Color.parseColor("#F1F3F4"))
                }
                addView(input)
                actions(
                    "执行" to { exec(input) },
                    "id" to { input.setText("id"); exec(input) },
                    "pm list packages" to { input.setText("pm list packages -3"); exec(input) },
                    "logcat" to { input.setText("logcat -d -t 50"); exec(input) }
                )
                out = outputBox("命令输出...")
            }
        }
    }

    private fun exec(input: EditText) {
        val cmd = input.text.toString().trim()
        if (cmd.isEmpty()) return
        history.add(cmd); histIdx = history.size
        input.setText("")
        val mode = ShellMode.values().getOrNull(modeSpinner.selectedItemPosition) ?: ShellMode.NORMAL
        out.append("$ ${Shell.bestMode().let { mode.label }}\n$ cmd\n")
        runBg({ Shell.exec(cmd, mode, 60000).combined }, { out.append("$it\n\n") })
    }

    override fun onRefresh() {
        if (::modeSpinner.isInitialized) modeSpinner.setSelection(Shell.bestMode().ordinal)
    }
}

/** 权限页 */
class PermissionFragment : Fragment(), Refreshable {
    private lateinit var box: LinearLayout
    private lateinit var info: TextView

    @SuppressLint("SetTextI18n")
    override fun onCreateView(inflater: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        return requireContext().scrollable {
            section("权限状态与授权") {
                info = outputBox()
                actions(
                    "全部文件访问" to { Permissions.requestStorage(requireActivity()) },
                    "安装未知应用" to { Permissions.requestInstallPermission(requireActivity()) },
                    "Shizuku 授权" to { Shell.requestShizukuPermission(Permissions.REQ_SHIZUKU) },
                    "悬浮窗" to { Permissions.requestOverlayPermission(requireActivity()) },
                    "刷新状态" to { refresh() }
                )
                addView(TextView(context).apply {
                    text = "说明：\n" +
                        "• Android 11+ 需开启「所有文件访问」才能读写本机全部目录；\n" +
                        "• Shizuku 需先安装 Shizuku App 并启动服务，然后在此授权；\n" +
                        "• Root 需设备已 root 且 su 可用，授权由 Magisk/KernelSU 管理；\n" +
                        "• 触摸点 / 截图 / 录屏依赖 Shizuku 或 Root 通道。"
                    textSize = 12f; setTextColor(Color.parseColor("#666666"))
                    setPadding(0, 10, 0, 0)
                })
            }
            section("设备信息") {
                box = this
                outputBox(Features.deviceInfo())
            }
        }.also { refresh() }
    }

    @SuppressLint("SetTextI18n")
    override fun onRefresh() = refresh()

    private fun refresh() {
        if (!::info.isInitialized) return
        info.text = Permissions.statusLines().joinToString("\n") { "${it.first}: ${if (it.second) "✅ 已授权" else "❌ 未授权"}" }
    }
}

/** APK 工具页 */
class ApkFragment : Fragment() {
    @SuppressLint("SetTextI18n")
    override fun onCreateView(inflater: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val dir = Features.outputDir().absolutePath
        return requireContext().scrollable {
            section("选择 APK / 目录") {
                val apkPath = field("APK 路径", "/sdcard/.../target.apk")
                val outDir = field("解包目录", "$dir/unpacked", "$dir/unpacked")
                val repackOut = field("重打包输出", "$dir/repacked.apk", "$dir/repacked.apk")
                actions(
                    "选择 APK" to { requireContext().pickPath(onPicked = { apkPath.setText(it) }) },
                    "选择解包目录" to { requireContext().pickPath("/storage/emulated/0", true) { outDir.setText(it) } },
                    "路径" to { requireContext().promptPath(default = dir) { outDir.setText(it) } }
                )
                val result = outputBox()
                actions(
                    "查看信息" to { runBg({ ApkTools.info(apkPath.text.toString()) }, { result.text = it }) },
                    "解包" to { runBg({ ApkTools.unpack(apkPath.text.toString(), outDir.text.toString()) }, { result.text = it }) },
                    "重打包" to { runBg({ ApkTools.repack(outDir.text.toString(), repackOut.text.toString()) }, { result.text = it }) }
                )
            }
            section("重签名（v1 + v2，JKS/keystore）") {
                val ksPath = field("签名文件路径", "/sdcard/.../sign.jks")
                val storePass = field("keystore 密码", "留空则与别名密码相同")
                val alias = field("别名 (alias)")
                val keyPass = field("别名密码", "MT 管理器创建的签名通常与此相同")
                val inApk = field("待签名 APK", "$dir/repacked.apk", "$dir/repacked.apk")
                val outApk = field("签名后输出", "$dir/signed.apk", "$dir/signed.apk")
                val result = outputBox()
                actions(
                    "选择签名文件" to { requireContext().pickPath(onPicked = { ksPath.setText(it) }) },
                    "选择待签 APK" to { requireContext().pickPath(onPicked = { inApk.setText(it) }) }
                )
                action("执行重签名") {
                    val kp = keyPass.text.toString()
                    val sp = storePass.text.toString().ifBlank { kp }
                    runBg({
                        ApkTools.sign(inApk.text.toString(), ksPath.text.toString(), sp,
                            alias.text.toString(), kp, outApk.text.toString())
                    }, { result.text = it })
                }
                actions(
                    "安装签名 APK" to {
                        val mode = Shell.bestMode()
                        runBg({ ApkTools.install(outApk.text.toString(), mode).combined }, { result.text = it })
                    },
                    "查看签名信息" to { runBg({ ApkTools.info(outApk.text.toString()) }, { result.text = it }) }
                )
                addView(TextView(context).apply {
                    text = "提示：MT 管理器创建的 .jks 一般 keystore 密码 = 别名密码，可留空自动复用。\n" +
                        "签名实现已通过官方 apksigner v1/v2 校验。"
                    textSize = 12f; setTextColor(Color.parseColor("#666666"))
                    setPadding(0, 8, 0, 0)
                })
            }
        }
    }
}

/** 特色能力页（Shizuku / Root + 日志 + Python） */
class FeatureFragment : Fragment() {
    @SuppressLint("SetTextI18n")
    override fun onCreateView(inflater: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val dir = Features.outputDir().absolutePath
        return requireContext().scrollable {
            section("触摸 / 按键（需 Shizuku 或 Root）") {
                val x = field("X 坐标", "100", "100")
                val y = field("Y 坐标", "200", "200")
                val result = outputBox()
                val privileged = { Features.requirePrivileged(Shell.bestMode()) }
                actions(
                    "点击 (tap)" to {
                        val err = privileged(); if (err != null) result.text = err else
                            runBg({ Features.tap(x.text.toString().toInt(), y.text.toString().toInt(), Shell.bestMode()).combined.ifBlank { "点击成功" } }, { result.text = it })
                    },
                    "Home 键" to {
                        val err = privileged(); if (err != null) result.text = err else
                            runBg({ Features.keyevent(3, Shell.bestMode()).combined.ifBlank { "已发送 Home" } }, { result.text = it })
                    },
                    "返回键" to {
                        val err = privileged(); if (err != null) result.text = err else
                            runBg({ Features.keyevent(4, Shell.bestMode()).combined.ifBlank { "已发送 Back" } }, { result.text = it })
                    }
                )
                val sx1 = field("滑动起点 X,Y", "100,600", "100,600")
                val sx2 = field("滑动终点 X,Y", "100,200", "100,200")
                action("滑动 (swipe)") {
                    val err = privileged(); if (err != null) result.text = err else {
                        val p1 = sx1.text.toString().split(",").mapNotNull { it.trim().toIntOrNull() }
                        val p2 = sx2.text.toString().split(",").mapNotNull { it.trim().toIntOrNull() }
                        if (p1.size == 2 && p2.size == 2)
                            runBg({ Features.swipe(p1[0], p1[1], p2[0], p2[1], 300, Shell.bestMode()).combined.ifBlank { "滑动成功" } }, { result.text = it })
                        else result.text = "坐标格式应为 x,y"
                    }
                }
            }
            section("截图 / 录屏（需 Shizuku 或 Root）") {
                val path = field("输出路径", "$dir/shot.png", "$dir/shot.png")
                val result = outputBox()
                actions(
                    "截图" to {
                        val err = Features.requirePrivileged(Shell.bestMode())
                        if (err != null) result.text = err else
                            runBg({ Features.screenshot(path.text.toString(), Shell.bestMode()).let { if (it.ok) "截图已保存: ${path.text}" else it.combined } }, { result.text = it })
                    },
                    "录屏 10s" to {
                        val err = Features.requirePrivileged(Shell.bestMode())
                        if (err != null) result.text = err else
                            runBg({ Features.startScreenRecord(path.text.toString().replace(".png", ".mp4"), 10, Shell.bestMode()).combined }, { result.text = "录屏已启动：$it" })
                    },
                    "停止录屏" to { runBg({ Features.stopScreenRecord(Shell.bestMode()).combined }, { result.text = it }) }
                )
            }
            section("验证与日志（logcat）") {
                val filter = field("过滤关键字", "可留空，如 AndroidRuntime")
                val logOut = outputBox()
                actions(
                    "读取日志" to { runBg({ Features.readLogcat(200, filter.text.toString()).combined }, { logOut.text = it }) },
                    "清空日志" to { runBg({ Features.clearLogcat().let { "已清空 (exit=${it.exitCode})" } }, { logOut.text = it }) }
                )
                val pkg = field("目标包名", "验证已装 APK 能否启动", "com.qingni.bs")
                action("尝试启动并抓日志") {
                    runBg({
                        val r = ApkTools.launch(pkg.text.toString(), Shell.bestMode())
                        "启动结果(exit=${r.exitCode}): ${r.combined}\n\n" +
                            Features.readLogcat(80, pkg.text.toString()).combined
                    }, { logOut.text = it })
                }
            }
            section("内置完整 Python 环境") {
                val code = field("Python 代码", "print('hello McpDroid')", "print('hello McpDroid')")
                val pipPkg = field("pip 安装包名", "如: requests / numpy / scipy")
                val result = outputBox("Python: ${PythonTools.version()}\n脚本库: ${PythonTools.ensureScriptsDir().absolutePath}")
                actions(
                    "运行 Python" to { runBg({ PythonTools.run(code.text.toString()).combined }, { result.text = it }) },
                    "版本 / 环境" to { runBg({ PythonTools.version() + "\n" + PythonTools.run(PythonTools.builtinScripts["env_check.py"]!!).combined }, { result.text = it }) },
                    "pip list" to { runBg({ PythonTools.pipList() }, { result.text = it }) },
                    "导出脚本库" to { result.text = "已导出到 ${PythonTools.ensureScriptsDir().absolutePath}" }
                )
                action("pip install（联网安装任意库）") {
                    runBg({ PythonTools.pipInstall(pipPkg.text.toString()).combined }, { result.text = it })
                }
            }
            section("内置工具集与终端环境") {
                val envOut = outputBox("初始化中：${App.rootfsState}")
                actions(
                    "环境状态" to {
                        runBg({
                            val tools = Rootfs.toolList()
                            buildString {
                                appendLine(App.rootfsState)
                                appendLine("PREFIX: ${Rootfs.PREFIX}")
                                appendLine("就绪: ${Rootfs.ready}（普通模式）")
                                appendLine("Shizuku 镜像: ${Rootfs.MIRROR} 就绪=${Rootfs.mirrorReady}")
                                appendLine("内置命令数: ${tools.size}")
                                appendLine("部分命令: " + tools.take(80).joinToString(" "))
                            }
                        }, { envOut.text = it })
                    },
                    "重新解压环境" to { runBg({ Rootfs.ensure(requireContext(), force = true) }, { envOut.text = it }) },
                    "列出全部工具" to { runBg({ Rootfs.toolList().joinToString("  ") }, { envOut.text = it }) },
                    "测试命令" to { runBg({ Shell.exec("python3 --version; bash --version | head -1; git --version; curl --version | head -1; jq --version; busybox | head -1", ShellMode.NORMAL, 20000).combined }, { envOut.text = it }) }
                )
            }
        }
    }
}

/** 浏览器 + MCP + 构建页 */
class MoreFragment : Fragment(), Refreshable {
    private lateinit var web: WebView
    private lateinit var urlInput: EditText
    private lateinit var mcpStatus: TextView

    @SuppressLint("SetTextI18n", "JavascriptInterface")
    override fun onCreateView(inflater: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        return requireContext().scrollable {
            section("内置浏览器") {
                urlInput = field("网址", "https://", "https://www.baidu.com")
                actions(
                    "打开" to { load(urlInput.text.toString()) },
                    "后退" to { if (web.canGoBack()) web.goBack() },
                    "刷新" to { web.reload() },
                    "首页" to { load("https://www.baidu.com") }
                )
                web = WebView(requireContext()).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            url?.let { urlInput.setText(it) }
                        }
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 620)
                }
                addView(web)
                load("https://www.baidu.com")
            }
            section("MCP 服务（JSON-RPC 2.0）") {
                val portInput = field("监听端口", "8899", "8899")
                val tokenInput = field("访问口令（可选）", "留空则不校验")
                mcpStatus = outputBox("状态: ${if (McpServer.isRunning) "运行中 :${McpServer.port}" else "未启动"}")
                actions(
                    "启动 MCP 服务" to {
                        val r = McpServer.start(portInput.text.toString().toIntOrNull() ?: 8899, tokenInput.text.toString())
                        mcpStatus.text = "$r\n\nPOST /mcp 支持 initialize / tools/list / tools/call"
                    },
                    "停止" to { mcpStatus.text = McpServer.stop() },
                    "工具清单" to {
                        val names = listOf("shell_exec", "device_info", "shizuku_tap", "shizuku_swipe",
                            "shizuku_keyevent", "screenshot", "screenrecord", "file_list/read/write",
                            "apk_info/unpack/repack/sign/install", "logcat_read/clear", "python_exec", "build_apk")
                        mcpStatus.text = names.joinToString("\n")
                    }
                )
                addView(TextView(context).apply {
                    text = "局域网设备可通过 http://<手机IP>:端口/mcp 调用；设置口令后请求需带 X-Auth-Token 头。"
                    textSize = 12f; setTextColor(Color.parseColor("#666666"))
                })
            }
            section("从源码构建 APK") {
                val src = field("源码目录", "/sdcard/.../AndroidProject")
                val task = field("Gradle 任务", "assembleDebug", "assembleDebug")
                val result = outputBox()
                actions(
                    "选择源码目录" to { requireContext().pickPath("/storage/emulated/0", true) { src.setText(it) } },
                    "环境检测" to { runBg({ BuildTools.detect(src.text.toString()) }, { result.text = it }) },
                    "开始构建" to {
                        result.text = "构建中，请稍候...\n"
                        runBg({ BuildTools.build(src.text.toString(), task.text.toString(), Shell.bestMode()).combined },
                            { result.append("\n$it") })
                    },
                    "查找产物" to { runBg({ BuildTools.findOutputs(src.text.toString()).joinToString("\n").ifBlank { "未找到 APK" } }, { result.text = it }) }
                )
                addView(TextView(context).apply {
                    text = "说明：完整 Gradle + JDK + Android SDK 构建需在手机 Termux 环境或 PC/云端完成；此页负责编排构建、查询产物并联合「APK」页完成重签名。"
                    textSize = 12f; setTextColor(Color.parseColor("#666666"))
                })
            }
        }
    }

    private fun load(url: String) {
        val u = if (url.startsWith("http")) url else "https://$url"
        web.loadUrl(u)
    }

    override fun onRefresh() {
        if (::mcpStatus.isInitialized)
            mcpStatus.text = "状态: ${if (McpServer.isRunning) "运行中 :${McpServer.port}" else "未启动"}"
    }

    fun handleBack(): Boolean {
        if (::web.isInitialized && web.canGoBack()) { web.goBack(); return true }
        return false
    }
}
