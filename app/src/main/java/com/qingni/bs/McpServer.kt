package com.qingni.bs

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 手机端 MCP Server（Streamable HTTP / JSON-RPC 2.0）。
 * 支持 initialize / tools/list / tools/call，将终端、Shizuku、文件、APK、日志等能力暴露给外部 MCP 客户端。
 */
object McpServer {

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    var port = 8899
    var token = ""
        private set

    val isRunning: Boolean get() = running.get()

    fun start(port: Int = this.port, token: String = ""): String {
        if (running.get()) return "MCP 服务已在运行 :${this.port}"
        this.port = port
        this.token = token
        try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress("0.0.0.0", port))
            serverSocket = ss
            running.set(true)
            pool.execute {
                while (running.get()) {
                    try {
                        val client = ss.accept()
                        pool.execute { handle(client) }
                    } catch (_: Exception) {
                        break
                    }
                }
            }
            return "MCP 服务已启动：http://0.0.0.0:$port/mcp" +
                    (if (token.isNotEmpty()) "（需 X-Auth-Token）" else "")
        } catch (e: Exception) {
            running.set(false)
            return "启动失败：${e.message}"
        }
    }

    fun stop(): String {
        running.set(false)
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
        return "MCP 服务已停止"
    }

    private fun handle(socket: Socket) {
        socket.soTimeout = 30000
        try {
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0) ?: "GET"
            val path = parts.getOrNull(1) ?: "/"
            val headers = mutableMapOf<String, String>()
            var line: String?
            while (reader.readLine().also { line = it } != null && line!!.isNotEmpty()) {
                val i = line!!.indexOf(':')
                if (i > 0) headers[line!!.substring(0, i).trim().lowercase()] = line!!.substring(i + 1).trim()
            }
            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            val body = if (contentLength > 0) {
                val sb = StringBuilder()
                var remain = contentLength
                while (remain > 0) {
                    val buf = CharArray(remain.coerceAtMost(8192))
                    val n = reader.read(buf, 0, buf.size)
                    if (n < 0) break
                    sb.append(buf, 0, n)
                    remain -= n
                }
                sb.toString()
            } else ""

            val authOk = token.isEmpty() || headers["x-auth-token"] == token || path.contains("token=$token")
            if (!authOk) {
                write(socket, 401, "{\"error\":\"unauthorized\"}")
                return
            }

            when {
                path.startsWith("/health") -> write(socket, 200, "{\"status\":\"ok\",\"service\":\"McpDroid\"}")
                method == "POST" && (path.startsWith("/mcp") || path == "/") ->
                    write(socket, 200, jsonRpc(body))
                method == "GET" && path.startsWith("/mcp") ->
                    write(socket, 200, "{\"message\":\"MCP Streamable HTTP: POST JSON-RPC to /mcp\"}")
                else -> write(socket, 404, "{\"error\":\"not found\"}")
            }
        } catch (_: Exception) {
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun write(socket: Socket, code: Int, body: String) {
        val data = body.toByteArray(Charsets.UTF_8)
        val out: OutputStream = socket.getOutputStream()
        val header = ("HTTP/1.1 $code ${if (code == 200) "OK" else "Error"}\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${data.size}\r\n" +
                "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
        out.write(header)
        out.write(data)
        out.flush()
    }

    private fun jsonRpc(body: String): String {
        return try {
            val req = JSONObject(body)
            val id = req.opt("id")
            val method = req.optString("method", "")
            val params = req.optJSONObject("params") ?: JSONObject()
            if (method.startsWith("notifications/")) return ""
            val result = when (method) {
                "initialize" -> JSONObject().apply {
                    put("protocolVersion", "2025-03-26")
                    put("capabilities", JSONObject().put("tools", JSONObject()))
                    put("serverInfo", JSONObject().put("name", "McpDroid").put("version", BuildConfig.VERSION_NAME))
                }
                "ping" -> JSONObject()
                "tools/list" -> JSONObject().put("tools", toolDefinitions())
                "tools/call" -> {
                    val name = params.optString("name", "")
                    val args = params.optJSONObject("arguments") ?: JSONObject()
                    callTool(name, args)
                }
                else -> throw IllegalArgumentException("未知方法: $method")
            }
            JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString()
        } catch (e: Exception) {
            JSONObject().put("jsonrpc", "2.0").put("id", JSONObject.NULL)
                .put("error", JSONObject().put("code", -32603).put("message", e.message ?: "error")).toString()
        }
    }

    private fun textResult(text: String, isError: Boolean = false) = JSONObject().apply {
        put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
        if (isError) put("isError", true)
    }

    private fun toolDefinitions(): JSONArray {
        val tools = JSONArray()
        fun add(name: String, desc: String, props: Map<String, String>, required: List<String> = emptyList()) {
            val schema = JSONObject().put("type", "object")
            val p = JSONObject()
            props.forEach { (k, v) -> p.put(k, JSONObject().put("type", v)) }
            schema.put("properties", p)
            schema.put("required", JSONArray(required))
            tools.put(JSONObject().put("name", name).put("description", desc).put("inputSchema", schema))
        }
        add("shell_exec", "执行 shell 命令，mode 可选 normal/shizuku/root",
            mapOf("command" to "string", "mode" to "string"), listOf("command"))
        add("device_info", "获取设备信息与当前权限状态", emptyMap())
        add("shizuku_tap", "模拟点击屏幕坐标（需 Shizuku/Root）",
            mapOf("x" to "integer", "y" to "integer"), listOf("x", "y"))
        add("shizuku_swipe", "模拟滑动（需 Shizuku/Root）",
            mapOf("x1" to "integer", "y1" to "integer", "x2" to "integer", "y2" to "integer", "duration" to "integer"),
            listOf("x1", "y1", "x2", "y2"))
        add("shizuku_keyevent", "发送按键事件（需 Shizuku/Root）",
            mapOf("code" to "integer"), listOf("code"))
        add("screenshot", "截图保存到指定路径（需 Shizuku/Root）",
            mapOf("path" to "string"), listOf("path"))
        add("screenrecord", "录屏指定秒数（需 Shizuku/Root）",
            mapOf("path" to "string", "seconds" to "integer"), listOf("path"))
        add("file_list", "列出目录内容", mapOf("path" to "string"), listOf("path"))
        add("file_read", "读取文本文件内容", mapOf("path" to "string", "limit" to "integer"), listOf("path"))
        add("file_write", "写入文本文件", mapOf("path" to "string", "content" to "string"), listOf("path", "content"))
        add("apk_info", "查看 APK 信息（包名/版本/签名）", mapOf("path" to "string"), listOf("path"))
        add("apk_unpack", "解包 APK 到目录", mapOf("apk" to "string", "outDir" to "string"), listOf("apk", "outDir"))
        add("apk_repack", "重打包目录为 APK（对齐）", mapOf("srcDir" to "string", "outApk" to "string"), listOf("srcDir", "outApk"))
        add("apk_sign", "用 JKS 签名重签 APK（v1+v2）",
            mapOf("apk" to "string", "keystore" to "string", "storePass" to "string",
                "alias" to "string", "keyPass" to "string", "outApk" to "string"),
            listOf("apk", "keystore", "storePass", "alias", "keyPass", "outApk"))
        add("apk_install", "安装 APK（Shizuku/Root 可静默安装）",
            mapOf("path" to "string", "mode" to "string"), listOf("path"))
        add("logcat_read", "读取 logcat 日志", mapOf("lines" to "integer", "filter" to "string"))
        add("logcat_clear", "清空 logcat", emptyMap())
        add("python_exec", "执行 Python 代码（使用 APK 内置完整 CPython）",
            mapOf("code" to "string", "mode" to "string"), listOf("code"))
        add("python_pip", "使用内置 pip 安装 Python 包",
            mapOf("package" to "string"), listOf("package"))
        add("python_version", "查看内置 Python 版本与环境", emptyMap())
        add("env_info", "查看内置 rootfs 环境与可用命令清单", emptyMap())
        add("build_apk", "构建源码目录中的 Android 项目（需设备具备 gradle/JDK 环境）",
            mapOf("sourceDir" to "string", "task" to "string", "mode" to "string"), listOf("sourceDir"))
        return tools
    }

    private fun modeOf(s: String?): ShellMode = when (s?.lowercase()) {
        "shizuku" -> ShellMode.SHIZUKU
        "root" -> ShellMode.ROOT
        else -> ShellMode.NORMAL
    }

    private fun callTool(name: String, a: JSONObject): JSONObject = try {
        val out = when (name) {
            "shell_exec" -> {
                val cmd = a.optString("command")
                val r = Shell.exec(cmd, modeOf(a.optString("mode")), 60000)
                "exit=${r.exitCode}\n${r.combined}"
            }
            "device_info" -> Features.deviceInfo() + "\n" +
                Permissions.statusLines().joinToString("\n") { "${it.first}: ${if (it.second) "是" else "否"}" }
            "shizuku_tap" -> Features.tap(a.getInt("x"), a.getInt("y"), Shell.bestMode()).combined.ifBlank { "ok" }
            "shizuku_swipe" -> Features.swipe(a.getInt("x1"), a.getInt("y1"), a.getInt("x2"), a.getInt("y2"),
                a.optInt("duration", 300), Shell.bestMode()).combined.ifBlank { "ok" }
            "shizuku_keyevent" -> Features.keyevent(a.getInt("code"), Shell.bestMode()).combined.ifBlank { "ok" }
            "screenshot" -> {
                val p = a.optString("path").ifBlank { File(Features.outputDir(), "shot_${System.currentTimeMillis()}.png").absolutePath }
                val r = Features.screenshot(p, Shell.bestMode())
                if (r.ok) "已保存: $p" else r.combined
            }
            "screenrecord" -> {
                val p = a.optString("path").ifBlank { File(Features.outputDir(), "rec_${System.currentTimeMillis()}.mp4").absolutePath }
                val r = Features.startScreenRecord(p, a.optInt("seconds", 10), Shell.bestMode())
                if (r.ok) "录屏已启动: $p" else r.combined
            }
            "file_list" -> {
                val f = File(a.getString("path"))
                if (!f.exists()) "目录不存在"
                else (f.listFiles()?.sortedBy { it.name }?.joinToString("\n") {
                    "${if (it.isDirectory) "D" else "F"}\t${it.length()}\t${it.absolutePath}"
                } ?: "非目录或无法读取").ifBlank { "(空目录)" }
            }
            "file_read" -> {
                val f = File(a.getString("path"))
                val limit = a.optInt("limit", 65536)
                if (!f.exists()) "文件不存在" else f.readText(Charsets.UTF_8).take(limit)
            }
            "file_write" -> {
                val f = File(a.getString("path"))
                f.parentFile?.mkdirs()
                f.writeText(a.getString("content"), Charsets.UTF_8)
                "已写入: ${f.absolutePath}"
            }
            "apk_info" -> ApkTools.info(a.getString("path"))
            "apk_unpack" -> ApkTools.unpack(a.getString("apk"), a.getString("outDir"))
            "apk_repack" -> ApkTools.repack(a.getString("srcDir"), a.getString("outApk"))
            "apk_sign" -> ApkTools.sign(a.getString("apk"), a.getString("keystore"),
                a.getString("storePass"), a.getString("alias"), a.getString("keyPass"), a.getString("outApk"))
            "apk_install" -> {
                val r = ApkTools.install(a.getString("path"), modeOf(a.optString("mode")))
                "exit=${r.exitCode}\n${r.combined}"
            }
            "logcat_read" -> Features.readLogcat(a.optInt("lines", 200), a.optString("filter")).combined
            "logcat_clear" -> Features.clearLogcat().let { "已清空 logcat (exit=${it.exitCode})" }
            "python_exec" -> PythonTools.run(a.getString("code"), modeOf(a.optString("mode"))).combined
            "python_pip" -> PythonTools.pipInstall(a.getString("package"), modeOf(a.optString("mode"))).let {
                "exit=${it.exitCode}\n${it.combined}"
            }
            "python_version" -> PythonTools.version() + "\n" + PythonTools.pipList()
            "env_info" -> "rootfs: ${Rootfs.PREFIX} (ready=${Rootfs.ready})\n" +
                "Shizuku 镜像: ${Rootfs.MIRROR} (ready=${Rootfs.mirrorReady})\n" +
                "状态: ${App.rootfsState}\n" +
                "Python: ${Rootfs.python()}\n" +
                "工具数: ${Rootfs.toolList().size}\n" +
                "工具清单: ${Rootfs.toolList().joinToString("  ")}"
            "build_apk" -> BuildTools.build(a.getString("sourceDir"), a.optString("task", "assembleDebug"),
                modeOf(a.optString("mode"))).combined
            else -> throw IllegalArgumentException("未知工具: $name")
        }
        textResult(out)
    } catch (e: Exception) {
        textResult("错误: ${e.message}", isError = true)
    }
}
