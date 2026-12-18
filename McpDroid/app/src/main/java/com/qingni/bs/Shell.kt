package com.qingni.bs

import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import moe.shizuku.server.IShizukuService
import moe.shizuku.server.IRemoteProcess
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

enum class ShellMode(val label: String) {
    NORMAL("普通用户"),
    SHIZUKU("Shizuku"),
    ROOT("Root")
}

data class ExecResult(val exitCode: Int, val stdout: String, val stderr: String) {
    val ok: Boolean get() = exitCode == 0
    val combined: String get() = buildString {
        if (stdout.isNotEmpty()) append(stdout)
        if (stderr.isNotEmpty()) {
            if (isNotEmpty()) append('\n')
            append(stderr)
        }
    }
}

private interface CmdHandle {
    val out: InputStream
    val err: InputStream
    fun waitForExit(timeoutMs: Long): Boolean
    fun exitValue(): Int
    fun destroy()
}

private class JavaProcessHandle(private val p: Process) : CmdHandle {
    override val out: InputStream get() = p.inputStream
    override val err: InputStream get() = p.errorStream
    override fun waitForExit(timeoutMs: Long): Boolean = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
    override fun exitValue(): Int = p.exitValue()
    override fun destroy() { p.destroyForcibly() }
}

private class ShizukuProcessHandle(private val rp: IRemoteProcess) : CmdHandle {
    override val out: InputStream get() = ParcelFileDescriptor.AutoCloseInputStream(rp.inputStream)
    override val err: InputStream get() = ParcelFileDescriptor.AutoCloseInputStream(rp.errorStream)
    private var code = -1
    override fun waitForExit(timeoutMs: Long): Boolean {
        var done = false
        val t = Thread {
            try { code = rp.waitFor() } catch (_: Exception) {}
            done = true
        }.apply { isDaemon = true; start() }
        t.join(timeoutMs)
        if (!done) { destroy(); return false }
        return true
    }
    override fun exitValue(): Int = try { if (code != -1) code else rp.exitValue() } catch (_: Exception) { code }
    override fun destroy() { try { rp.destroy() } catch (_: Exception) {} }
}

object Shell {

    fun isShizukuAvailable(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun isShizukuGranted(): Boolean = try {
        isShizukuAvailable() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun requestShizukuPermission(requestCode: Int) {
        try {
            if (isShizukuAvailable()) Shizuku.requestPermission(requestCode)
        } catch (_: Throwable) {
        }
    }

    fun isRootAvailable(): Boolean = try {
        val r = exec("id", ShellMode.ROOT, 5000)
        r.ok && r.stdout.contains("uid=0")
    } catch (_: Throwable) {
        false
    }

    /** Shizuku 是否真正可用：既要有授权，也要有 shell 用户可读的镜像（shell 读不到 App 私有目录） */
    fun isShizukuReady(): Boolean = isShizukuGranted() && Rootfs.mirrorReady

    fun bestMode(): ShellMode = when {
        isShizukuReady() -> ShellMode.SHIZUKU
        isRootAvailable() -> ShellMode.ROOT
        else -> ShellMode.NORMAL
    }

    private fun start(cmd: String, mode: ShellMode): CmdHandle {
        // Shizuku(shell 用户) 读不到 App 私有目录，必须走 /data/local/tmp 镜像；未就绪则明确报错
        if (mode == ShellMode.SHIZUKU && !Rootfs.mirrorReady) {
            throw IllegalStateException("Shizuku 环境镜像未就绪：请在设置页点「重建 Shizuku 镜像」或重新安装完整环境")
        }
        val full = if (Rootfs.ready) Rootfs.wrapCommand(cmd, mode) else cmd
        return when (mode) {
            ShellMode.NORMAL -> JavaProcessHandle(Runtime.getRuntime().exec(arrayOf("/system/bin/sh", "-c", full)))
            ShellMode.ROOT -> JavaProcessHandle(Runtime.getRuntime().exec(arrayOf("su", "-c", full)))
            ShellMode.SHIZUKU -> {
                if (!isShizukuGranted()) throw IllegalStateException("Shizuku 未授权")
                val binder = Shizuku.getBinder()
                    ?: throw IllegalStateException("Shizuku 服务未连接")
                val service = IShizukuService.Stub.asInterface(binder)
                val rp = service.newProcess(arrayOf("sh", "-c", full), null, null)
                    ?: throw IllegalStateException("Shizuku 创建进程失败")
                ShizukuProcessHandle(rp)
            }
        }
    }

    fun exec(cmd: String, mode: ShellMode = ShellMode.NORMAL, timeoutMs: Long = 30000): ExecResult {
        val handle = start(cmd, mode)
        val out = StringBuilder()
        val err = StringBuilder()
        val t1 = Thread {
            BufferedReader(InputStreamReader(handle.out, StandardCharsets.UTF_8)).use { br ->
                var line: String?
                while (br.readLine().also { line = it } != null) out.append(line).append('\n')
            }
        }
        val t2 = Thread {
            BufferedReader(InputStreamReader(handle.err, StandardCharsets.UTF_8)).use { br ->
                var line: String?
                while (br.readLine().also { line = it } != null) err.append(line).append('\n')
            }
        }
        t1.start(); t2.start()
        val finished = try {
            handle.waitForExit(timeoutMs)
        } catch (_: InterruptedException) {
            false
        }
        if (!finished) {
            handle.destroy()
            t1.join(1000); t2.join(1000)
            return ExecResult(-1, out.toString(), (err.toString() + "\n命令超时（${timeoutMs}ms）").trim())
        }
        t1.join(2000); t2.join(2000)
        return ExecResult(handle.exitValue(), out.toString().trimEnd('\n'), err.toString().trimEnd('\n'))
    }

    fun findPython(mode: ShellMode = ShellMode.NORMAL): String? {
        val candidates = listOf(
            Rootfs.python(mode),
            "/data/data/com.termux/files/usr/bin/python3",
            "/system/bin/python3",
            "/system/bin/python"
        )
        for (p in candidates) {
            if (java.io.File(p).exists()) return p
        }
        return null
    }
}
