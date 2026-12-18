package com.qingni.bs

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 清逆 MCP Server —— Streamable HTTP / JSON-RPC 2.0。
 *
 * 对外暴露终端、Shizuku、文件、APK、Python、日志等能力，供外部 AI 客户端调用。
 * 支持会话标识、协议版本协商、CORS 预检、Bearer/Token 鉴权、调用日志与统计。
 */
object McpServer {

    const val DEFAULT_PORT = 8899
    const val PROTOCOL_VERSION = "2025-03-26"
    private const val PATH = "/mcp"

    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    var port = DEFAULT_PORT
        private set
    var token = ""
        private set
    var sessionId: String = UUID.randomUUID().toString().replace("-", "")
        private set
    var startTime = 0L
        private set

    data class CallLog(val time: String, val name: String, val ok: Boolean, val costMs: Long, val preview: String)
    private val logs = Collections.synchronizedList(mutableListOf<CallLog>())
    var totalCalls = 0
        private set
    var failedCalls = 0
        private set

    val isRunning: Boolean get() = running.get()

    /** 取本机局域网 IPv4（跳过回环与 169.254 链路本地地址） */
    fun localIp(): String {
        try {
            val enums = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
            while (enums.hasMoreElements()) {
                val ni = enums.nextElement()
                if (!ni.isUp || ni.isLoopback || ni.isVirtual) continue
                val ips = ni.inetAddresses
                while (ips.hasMoreElements()) {
                    val addr = ips.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress ?: continue
                        if (!host.startsWith("169.254")) return host
                    }
                }
            }
        } catch (_: Exception) {}
        return "127.0.0.1"
    }

    /** 供外部客户端直接复制的完整连接地址（局域网 IP） */
    fun connectionUrl(): String = "http://${localIp()}:$port$PATH"

    /** 本机回环地址（127.0.0.1，配合 adb 端口转发或本机调试使用） */
    fun loopbackUrl(): String = "http://127.0.0.1:$port$PATH"

    fun start(port: Int = this.port, token: String = ""): String {
        if (running.get()) return "MCP 服务已在运行：${connectionUrl()}"
        this.port = port
        this.token = token
        this.sessionId = UUID.randomUUID().toString().replace("-", "")
        try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress("0.0.0.0", port))
            serverSocket = ss
            startTime = System.currentTimeMillis()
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
            return "MCP 服务已启动：${connectionUrl()}" +
                    (if (token.isNotEmpty()) "（需 X-Auth-Token / Bearer）" else "")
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

    fun clearLogs() { logs.clear() }

    fun recentLogs(n: Int = 40): List<CallLog> = logs.toList().takeLast(n).asReversed()

    fun statsText(): String {
        val up = if (startTime > 0) (System.currentTimeMillis() - startTime) / 1000 else 0
        return buildString {
            appendLine("状态：${if (isRunning) "运行中" else "未启动"}")
            appendLine("地址：${connectionUrl()}")
            appendLine("回环：${loopbackUrl()}")
            appendLine("端口：$port　会话：${sessionId.take(12)}…")
            appendLine("协议：$PROTOCOL_VERSION　鉴权：${if (token.isEmpty()) "无" else "已启用"}")
            appendLine("累计调用：$totalCalls　失败：$failedCalls　运行时长：${up}s")
        }.trimEnd()
    }

    private fun handle(socket: Socket) {
        socket.soTimeout = 60000
        try {
            val input: InputStream = socket.getInputStream()
            // 按字节读请求行 + 头（避免 BufferedReader 预读把 body 吞掉）
            val headBuf = ByteArrayOutputStream()
            val tail = ByteArray(4)
            var tlen = 0
            while (tlen < 4 && headBuf.size() < 65536) {
                val b = input.read()
                if (b < 0) return
                headBuf.write(b)
                tail[tlen] = b.toByte()
                tlen++
                if (tlen == 4 && tail[0] == 13.toByte() && tail[1] == 10.toByte()
                    && tail[2] == 13.toByte() && tail[3] == 10.toByte()) break
                if (tlen == 4) {
                    // 滑动窗口保留最近 3 字节
                    tail[0] = tail[1]; tail[1] = tail[2]; tail[2] = tail[3]
                    tlen = 3
                }
            }
            val lines = String(headBuf.toByteArray(), Charsets.ISO_8859_1).split("\r\n")
            val requestLine = lines.firstOrNull() ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0) ?: "GET"
            val rawPath = parts.getOrNull(1) ?: "/"
            val path = rawPath.substringBefore("?")
            val query = rawPath.substringAfter("?", "")
            val headers = mutableMapOf<String, String>()
            for (ln in lines.drop(1)) {
                if (ln.isEmpty()) continue
                val i = ln.indexOf(':')
                if (i > 0) headers[ln.substring(0, i).trim().lowercase()] = ln.substring(i + 1).trim()
            }
            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            // 关键修复：按字节读取 body（content-length 是字节数），中文参数不会错位
            val body = if (contentLength > 0) {
                val buf = ByteArray(contentLength)
                var off = 0
                while (off < contentLength) {
                    val n = input.read(buf, off, contentLength - off)
                    if (n < 0) break
                    off += n
                }
                String(buf, 0, off, Charsets.UTF_8)
            } else ""

            // CORS 预检
            if (method == "OPTIONS") {
                write(socket, 204, "")
                return
            }

            // 鉴权：X-Auth-Token / Authorization: Bearer / ?token=
            val bearer = headers["authorization"]?.removePrefix("Bearer ")?.trim() ?: ""
            val queryToken = query.split("&").firstOrNull { it.startsWith("token=") }?.removePrefix("token=") ?: ""
            val supplied = headers["x-auth-token"] ?: bearer.ifEmpty { queryToken }
            if (token.isNotEmpty() && supplied != token) {
                write(socket, 401, "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32001,\"message\":\"unauthorized\"}}")
                return
            }

            when {
                path.startsWith("/health") ->
                    write(socket, 200, "{\"status\":\"ok\",\"service\":\"清逆MCP\",\"running\":${isRunning}}")

                method == "POST" && (path == PATH || path == "/" || path.startsWith(PATH)) -> {
                    val reqMethod = try { JSONObject(body).optString("method", "") } catch (_: Exception) { "" }
                    // notifications/* 属单向通知，按规范返回 202 无正文
                    if (reqMethod.startsWith("notifications/")) {
                        write(socket, 202, "", sessionHeaders())
                    } else {
                        val resp = jsonRpc(body)
                        write(socket, 200, resp, sessionHeaders())
                    }
                }

                method == "GET" && (path == PATH || path.startsWith(PATH)) ->
                    write(socket, 200, "{\"message\":\"清逆 MCP Streamable HTTP：向 $PATH POST JSON-RPC 2.0\",\"url\":\"${connectionUrl()}\"}", sessionHeaders())

                else -> write(socket, 404, "{\"error\":\"not found\"}")
            }
        } catch (t: Throwable) {
            // 任何 Throwable（含 OOM/Error）都回一个明确错误，避免 socket 静默关闭导致客户端断流
            try {
                write(socket, 500, "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32603,\"message\":\"服务端错误: ${(t.message ?: t.javaClass.simpleName).replace("\"", "'").take(300)}\"}}")
            } catch (_: Throwable) {}
        } finally {
            try { socket.close() } catch (_: Throwable) {}
        }
    }

    private fun sessionHeaders() = mapOf(
        "Mcp-Session-Id" to sessionId,
        "MCP-Protocol-Version" to PROTOCOL_VERSION
    )

    private fun write(socket: Socket, code: Int, body: String, extra: Map<String, String> = emptyMap()) {
        val data = body.toByteArray(Charsets.UTF_8)
        val reason = when (code) {
            200 -> "OK"; 202 -> "Accepted"; 204 -> "No Content"
            401 -> "Unauthorized"; 404 -> "Not Found"; 405 -> "Method Not Allowed"
            else -> "Error"
        }
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $code $reason\r\n")
        sb.append("Content-Type: application/json; charset=utf-8\r\n")
        sb.append("Content-Length: ${data.size}\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
        sb.append("Access-Control-Allow-Headers: Content-Type, Authorization, Mcp-Session-Id, MCP-Protocol-Version, X-Auth-Token\r\n")
        sb.append("Access-Control-Expose-Headers: Mcp-Session-Id, MCP-Protocol-Version\r\n")
        extra.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        sb.append("Connection: close\r\n\r\n")
        val out: OutputStream = socket.getOutputStream()
        out.write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (data.isNotEmpty()) out.write(data)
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
                "initialize" -> {
                    val asked = params.optString("protocolVersion", "")
                    val ver = if (asked.isNotBlank() && asked in setOf("2025-03-26", "2025-06-18", "2024-11-05", "2024-10-07")) asked else PROTOCOL_VERSION
                    JSONObject().apply {
                        put("protocolVersion", ver)
                        put("capabilities", JSONObject().apply {
                            put("tools", JSONObject().put("listChanged", false))
                        })
                        put("serverInfo", JSONObject()
                            .put("name", "清逆 MCP Server")
                            .put("version", BuildConfig.VERSION_NAME))
                        put("instructions", "清逆手机 MCP 服务：可通过工具调用终端命令、文件读写、APK 解包重签、Python、截图/触摸与日志等手机能力。敏感操作建议设置访问口令。")
                    }
                }
                "ping" -> JSONObject()
                "tools/list" -> JSONObject().put("tools", toolDefinitions())
                "tools/call" -> {
                    val name = params.optString("name", "")
                    val args = params.optJSONObject("arguments") ?: JSONObject()
                    val t0 = System.currentTimeMillis()
                    val r = callTool(name, args)
                    record(name, !r.optBoolean("isError", false), System.currentTimeMillis() - t0,
                        r.optJSONArray("content")?.optJSONObject(0)?.optString("text", "") ?: "")
                    r
                }
                else -> throw IllegalArgumentException("未知方法: $method")
            }
            JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString()
        } catch (e: Throwable) {
            JSONObject().put("jsonrpc", "2.0").put("id", JSONObject.NULL)
                .put("error", JSONObject().put("code", -32603).put("message", e.message ?: "error")).toString()
        }
    }

    private fun record(name: String, ok: Boolean, costMs: Long, preview: String) {
        totalCalls++
        if (!ok) failedCalls++
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        logs.add(CallLog(t, name, ok, costMs, preview.replace('\n', ' ').take(90)))
        if (logs.size > 300) logs.removeAt(0)
    }

    private fun textResult(text: String, isError: Boolean = false) = JSONObject().apply {
        put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
        if (isError) put("isError", true)
    }

    /** shell 单引号转义，防止参数中的引号/空格破坏命令 */
    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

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
        add("net_info", "获取本机 IP、MCP 连接地址与服务统计", emptyMap())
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
        add("web_fetch", "抓取网页并返回纯文本（快速 HTTP，不执行 JS）",
            mapOf("url" to "string", "maxChars" to "integer"), listOf("url"))
        add("browser_open", "无头浏览器打开网页（执行 JS 渲染，返回标题/正文，可选截图保存到 path）",
            mapOf("url" to "string", "screenshot" to "string", "timeoutMs" to "integer"), listOf("url"))
        add("python_exec", "执行 Python 代码（使用 APK 内置完整 CPython）",
            mapOf("code" to "string", "mode" to "string"), listOf("code"))
        add("python_pip", "使用内置 pip 安装 Python 包",
            mapOf("package" to "string"), listOf("package"))
        add("python_version", "查看内置 Python 版本与环境", emptyMap())
        add("env_info", "查看内置 rootfs 环境与可用命令清单", emptyMap())
        add("shizuku_status", "诊断 Shizuku 授权、镜像就绪与使用状态（完整利用 Shizuku 前请先检查）", emptyMap())
        add("mirror_rebuild", "重建 Shizuku/Root 使用的 /data/local/tmp 环境镜像", emptyMap())
        add("build_apk", "构建源码目录中的 Android 项目（需设备具备 gradle/JDK 环境）",
            mapOf("sourceDir" to "string", "task" to "string", "mode" to "string"), listOf("sourceDir"))
        // —— 清风工具链（内置完整 JDK17 / jadx / APKEditor / apksigner / 逆向原生库）——
        add("toolchain_info", "查看内置清风工具链状态（JDK/jadx/APKEditor/apksigner/逆向库）与版本", emptyMap())
        add("java_exec", "执行内置 JDK 工具（java/javac/jar/keytool/jarsigner），args 为参数数组",
            mapOf("tool" to "string", "args" to "string", "mode" to "string"), listOf("tool"))
        add("jadx_decompile", "用内置 jadx 反编译 APK/DEX/JAR 为 Java 源码（-d 输出目录）",
            mapOf("input" to "string", "outDir" to "string", "extra" to "string", "mode" to "string"), listOf("input"))
        add("apk_decode", "用 APKEditor 解包 APK（含资源/DEX，type 可选 dex/json/raw/xml）",
            mapOf("apk" to "string", "outDir" to "string", "type" to "string", "mode" to "string"), listOf("apk", "outDir"))
        add("apk_rebuild2", "用 APKEditor 从解包目录重打包为 APK",
            mapOf("srcDir" to "string", "outApk" to "string", "mode" to "string"), listOf("srcDir", "outApk"))
        add("apk_sign_v2", "用内置 apksigner 签名 APK（v1+v2+v3，支持 JKS/PKCS12）",
            mapOf("apk" to "string", "keystore" to "string", "storePass" to "string",
                "alias" to "string", "keyPass" to "string", "ksType" to "string", "outApk" to "string"),
            listOf("apk", "keystore", "storePass", "alias", "outApk"))
        add("busybox_exec", "执行内置 busybox 命令（如 busybox <命令> [参数]）",
            mapOf("args" to "string", "mode" to "string"), listOf("args"))
        add("native_tool", "调用内置逆向原生库工具（frida-server/cloudflared/blutter/rizin 等，直接执行 ELF）",
            mapOf("tool" to "string", "args" to "string", "mode" to "string"), listOf("tool"))
        return tools
    }

    /** 供 App 界面读取当前工具清单 */
    fun listTools(): JSONArray = toolDefinitions()

    /** 未指定 mode 时自动选最高可用通道（Shizuku > Root > 普通），避免普通模式执行私有目录二进制失败 */
    private fun modeOf(s: String?): ShellMode = when (s?.lowercase()) {
        "shizuku" -> ShellMode.SHIZUKU
        "root" -> ShellMode.ROOT
        "normal" -> ShellMode.NORMAL
        else -> Shell.bestMode()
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
            "net_info" -> statsText() + "\n" + Features.deviceInfo()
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
                val seconds = a.optInt("seconds", 10)
                // 同步等待录屏完成并校验产物，杜绝"虚假成功"
                Features.recordSync(p, seconds, Shell.bestMode())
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
            "logcat_clear" -> Features.clearLogcat().let {
                if (it.ok) "已清空 logcat" else "清空失败 (exit=${it.exitCode}): ${it.combined}"
            }
            "web_fetch" -> Browser.fetch(a.getString("url"), a.optInt("maxChars", 20000))
            "browser_open" -> {
                val shot = a.optString("screenshot").ifBlank { null }
                val timeout = a.optLong("timeoutMs", 30000).let { if (it <= 0) 30000 else it }
                val r = Browser.open(a.getString("url"), shot, timeout)
                buildString {
                    appendLine("ok=${r.ok}")
                    appendLine("url=${r.url}")
                    appendLine("title=${r.title}")
                    r.screenshot?.let { appendLine("screenshot=$it") }
                    if (r.error.isNotEmpty()) appendLine("error=${r.error}")
                    appendLine()
                    append(r.text)
                }
            }
            "python_exec" -> PythonTools.run(a.getString("code"), modeOf(a.optString("mode"))).combined
            "python_pip" -> PythonTools.pipInstall(a.getString("package"), modeOf(a.optString("mode"))).let {
                "exit=${it.exitCode}\n${it.combined}"
            }
            "python_version" -> {
                val m = modeOf(a.optString("mode"))
                PythonTools.version(m) + "\n" + PythonTools.pipList(m)
            }
            "env_info" -> "rootfs: ${Rootfs.PREFIX} (ready=${Rootfs.ready})\n" +
                "Shizuku 镜像: ${Rootfs.MIRROR} (ready=${Rootfs.mirrorReady})\n" +
                "状态: ${App.rootfsState}\n" +
                "Python: ${Rootfs.python()}\n" +
                "工具数: ${Rootfs.toolList().size}\n" +
                "工具清单: ${Rootfs.toolList().joinToString("  ")}"
            "shizuku_status" -> buildString {
                appendLine("Shizuku 服务: ${if (Shell.isShizukuAvailable()) "已连接" else "未连接（未安装 Shizuku 或未启动）"}")
                appendLine("Shizuku 授权: ${if (Shell.isShizukuGranted()) "已授予" else "未授予（请在 App 设置页或 Shizuku 中授权）"}")
                appendLine("环境镜像: ${Rootfs.MIRROR} ${if (Rootfs.mirrorReady) "就绪" else "缺失（Shizuku 通道不可用，请调用 mirror_rebuild）"}")
                appendLine("Shizuku 可用: ${if (Shell.isShizukuReady()) "是" else "否"}")
                appendLine("Root 可用: ${if (Shell.isRootAvailable()) "是" else "否"}")
                append("当前最优通道: ").appendLine(Shell.bestMode().label)
                if (Shell.isShizukuReady()) {
                    val id = Shell.exec("id", ShellMode.SHIZUKU, 8000)
                    appendLine("shell 身份: ${id.combined.trim()}")
                    val py = Shell.exec("python3 --version", ShellMode.SHIZUKU, 15000)
                    appendLine("镜像 Python: ${py.combined.trim()}")
                }
            }.trimEnd()
            "mirror_rebuild" -> Rootfs.ensureMirror(App.ctx, force = true) { pct, msg ->
                App.rootfsState = "重建 Shizuku 镜像 $pct% · $msg"
            }.also { App.refreshRootfsState() }
            "build_apk" -> BuildTools.build(a.getString("sourceDir"), a.optString("task", "assembleDebug"),
                modeOf(a.optString("mode"))).combined
            // —— 清风工具链 ——
            "toolchain_info" -> Toolchain.info()
            "java_exec" -> {
                val raw = a.getString("tool").trim().lowercase()
                val exe = when (raw) {
                    "javac", "java", "jar", "jarsigner", "keytool" -> raw
                    "c" -> "javac"
                    else -> "java"
                }
                if (raw !in setOf("javac","java","jar","jarsigner","keytool","c"))
                    throw IllegalArgumentException("tool 必须是 java/javac/jar/jarsigner/keytool 之一")
                val args = a.optString("args")
                val r = Shell.exec("$exe $args", modeOf(a.optString("mode")), 180000)
                "exit=${r.exitCode}\n${r.combined}"
            }
            "jadx_decompile" -> {
                val input = shellQuote(a.getString("input"))
                val outDir = a.optString("outDir").ifBlank {
                    "${Rootfs.PREFIX}/home/jadx_out_${System.currentTimeMillis()}"
                }
                val extra = a.optString("extra")
                val r = Shell.exec("mkdir -p ${shellQuote(outDir)} && jadx -d ${shellQuote(outDir)} $extra $input",
                    modeOf(a.optString("mode")), 900000)
                "exit=${r.exitCode}\n输出目录: $outDir\n${r.combined}"
            }
            "apk_decode" -> {
                val apk = shellQuote(a.getString("apk"))
                val out = shellQuote(a.getString("outDir"))
                val type = a.optString("type")
                val tArg = if (type.isNotBlank() && type in setOf("dex","json","raw","xml")) "-t $type" else ""
                val r = Shell.exec("apkeditor decode -i $apk -o $out -f -no-cache $tArg",
                    modeOf(a.optString("mode")), 300000)
                "exit=${r.exitCode}\n${r.combined}"
            }
            "apk_rebuild2" -> {
                val src = shellQuote(a.getString("srcDir"))
                val out = shellQuote(a.getString("outApk"))
                val r = Shell.exec("apkeditor build -i $src -o $out -f",
                    modeOf(a.optString("mode")), 300000)
                "exit=${r.exitCode}\n${r.combined}"
            }
            "apk_sign_v2" -> {
                val apk = shellQuote(a.getString("apk"))
                val ks = shellQuote(a.getString("keystore"))
                val sp = shellQuote(a.getString("storePass"))
                val alias = shellQuote(a.getString("alias"))
                val kp = shellQuote(a.optString("keyPass").ifBlank { a.getString("storePass") })
                val ksType = a.optString("ksType", "JKS")
                val out = shellQuote(a.getString("outApk"))
                val r = Shell.exec("apksigner2 sign --ks $ks --ks-type $ksType --ks-key-alias $alias " +
                    "--ks-pass ${shellQuote("pass:$sp")} --key-pass ${shellQuote("pass:$kp")} " +
                    "--v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true " +
                    "--out $out $apk",
                    modeOf(a.optString("mode")), 180000)
                "exit=${r.exitCode}\n${r.combined}"
            }
            "busybox_exec" -> {
                val r = Shell.exec("busybox ${a.optString("args")}", modeOf(a.optString("mode")), 120000)
                "exit=${r.exitCode}\n${r.combined}"
            }
            "native_tool" -> {
                val t = a.getString("tool")
                val allowed = setOf("frida-server","frida-inject","cloudflared","blutter","node-qf")
                if (t !in allowed) throw IllegalArgumentException("未知原生工具: $t（可用: ${allowed.joinToString(",")}）")
                val soName = when (t) {
                    "frida-server" -> "libfrida_server.so"; "frida-inject" -> "libfrida_inject.so"
                    "cloudflared" -> "libcloudflared.so"
                    "blutter" -> "libblutter_5e4949e6decb093d82c1.so"; "node-qf" -> "libqf_node.so"
                    else -> t
                }
                val m = modeOf(a.optString("mode"))
                val qt = Rootfs.activePrefix(m) + "/" + Rootfs.QFTOOLS_REL
                val bin = "$qt/libs/$soName"
                val r = Shell.exec("LD_LIBRARY_PATH='$qt/libs' $bin ${a.optString("args")}", m, 300000)
                "exit=${r.exitCode}\n${r.combined}"
            }
            else -> throw IllegalArgumentException("未知工具: $name")
        }
        textResult(out)
    } catch (e: Throwable) {
        textResult("错误: ${e.javaClass.simpleName}: ${e.message}", isError = true)
    }
}
