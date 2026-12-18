package com.qingni.bs

import android.app.Application
import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class App : Application() {
    companion object {
        lateinit var ctx: Context private set
        @Volatile
        var rootfsState = "正在初始化内置环境..."
    }

    override fun onCreate() {
        super.onCreate()
        ctx = applicationContext
        installCrashHandler()
        Thread {
            try {
                rootfsState = Rootfs.ensure(ctx) { rootfsState = it }
            } catch (t: Throwable) {
                rootfsState = "内置环境初始化异常：${t.message}"
                Log.e("McpDroid", "rootfs init failed", t)
            }
        }.apply { isDaemon = true; start() }
    }

    /** 兜底记录未捕获异常，便于装机后排查；不吞掉异常，系统行为保持不变 */
    private fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val text = buildString {
                    appendLine("McpDroid crash: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
                    appendLine("Thread: ${thread.name}")
                    appendLine(Log.getStackTraceString(error))
                }
                val dir = getExternalFilesDir(null) ?: filesDir
                File(dir, "crash.log").writeText(text)
                Log.e("McpDroid", text)
            } catch (_: Throwable) {}
            prev?.uncaughtException(thread, error)
        }
    }
}
