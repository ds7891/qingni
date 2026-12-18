package com.qingni.bs

import java.io.File

/** Shizuku / Root 特色能力封装（均通过对应权限通道执行系统命令） */
object Features {

    fun requirePrivileged(mode: ShellMode): String? = when (mode) {
        ShellMode.NORMAL -> "该能力需要 Shizuku 或 Root 权限，请先在「权限」页授权并切换执行模式"
        ShellMode.SHIZUKU -> if (Shell.isShizukuGranted()) null else "Shizuku 未授权"
        ShellMode.ROOT -> if (Shell.isRootAvailable()) null else "Root（su）不可用"
    }

    fun tap(x: Int, y: Int, mode: ShellMode): ExecResult =
        Shell.exec("input tap $x $y", mode)

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int, mode: ShellMode): ExecResult =
        Shell.exec("input swipe $x1 $y1 $x2 $y2 $durationMs", mode)

    fun keyevent(code: Int, mode: ShellMode): ExecResult =
        Shell.exec("input keyevent $code", mode)

    fun text(input: String, mode: ShellMode): ExecResult {
        val escaped = input.replace("\\", "\\\\").replace("\"", "\\\"").replace(" ", "%s")
        return Shell.exec("input text \"$escaped\"", mode)
    }

    fun screenshot(outPath: String, mode: ShellMode): ExecResult =
        Shell.exec("screencap -p $outPath", mode)

    /** 录屏，后台启动，返回 pid 以便后续停止 */
    fun startScreenRecord(outPath: String, seconds: Int, mode: ShellMode): ExecResult {
        val limit = seconds.coerceIn(1, 180)
        return Shell.exec("nohup screenrecord --time-limit $limit $outPath >/dev/null 2>&1 & echo $!", mode)
    }

    fun stopScreenRecord(mode: ShellMode): ExecResult =
        Shell.exec("pkill -INT screenrecord || true", mode)

    /**
     * 同步录屏：前台阻塞直到录完，并校验 mp4 真实生成，杜绝"返回成功但无文件"。
     * screenrecord 的 --time-limit 会自行结束，无需 pkill。
     */
    fun recordSync(outPath: String, seconds: Int, mode: ShellMode): String {
        val limit = seconds.coerceIn(1, 180)
        val f = File(outPath)
        f.parentFile?.mkdirs()
        if (f.exists()) f.delete()
        // --time-limit 到达后自行停止；超时上限再留 15s 余量
        val r = Shell.exec("screenrecord --time-limit $limit $outPath", mode, (limit + 15) * 1000L)
        val exists = f.exists() && f.length() > 0
        return if (exists) {
            "录屏完成: $outPath (${f.length()} 字节, ${limit}s)\n${r.combined}".trim()
        } else {
            "录屏失败：未生成文件 (exit=${r.exitCode})\n${r.combined}".trim()
        }
    }

    fun deviceInfo(): String = buildString {
        append("型号: ").appendLine(android.os.Build.MODEL)
        append("品牌: ").appendLine(android.os.Build.BRAND)
        append("Android: ").append(android.os.Build.VERSION.RELEASE)
        append(" (API ").append(android.os.Build.VERSION.SDK_INT).appendLine(")")
        append("架构: ").appendLine(android.os.Build.SUPPORTED_ABIS.joinToString(", "))
        append("最高权限模式: ").appendLine(Shell.bestMode().label)
        append("外部存储: ").appendLine(android.os.Environment.getExternalStorageDirectory().absolutePath)
    }

    /** 读取 logcat 缓冲区（用于验证运行结果与日志读取）；默认走最高可用通道 */
    fun readLogcat(lines: Int = 200, filter: String = "", mode: ShellMode = Shell.bestMode()): ExecResult {
        val cmd = if (filter.isBlank()) {
            "logcat -d -t $lines -v time"
        } else {
            "logcat -d -t $lines -v time | grep -i -- '${filter.replace("'", "")}'"
        }
        return Shell.exec(cmd, mode, 15000)
    }

    fun clearLogcat(mode: ShellMode = Shell.bestMode()): ExecResult = Shell.exec("logcat -c", mode)

    /** 获取可写输出目录 */
    fun outputDir(): File {
        val dir = File(android.os.Environment.getExternalStorageDirectory(), "McpDroid")
        dir.mkdirs()
        return dir
    }
}
