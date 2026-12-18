package com.qingni.bs

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class App : Application() {
    companion object {
        lateinit var ctx: Context private set
        @Volatile var rootfsState = "正在检测内置环境..."
        private val lock = Any()

        /** 供界面在检测/安装后刷新全局状态文本 */
        fun refreshRootfsState() {
            rootfsState = when (Rootfs.status(ctx)) {
                Rootfs.EnvState.COMPLETE -> "内置环境已就绪：${Rootfs.PREFIX}" +
                        (if (Rootfs.mirrorReady) "；镜像 ${Rootfs.MIRROR}" else "；镜像待建立")
                Rootfs.EnvState.INCOMPLETE -> "内置环境不完整，请在应用内安装缺失部分"
                Rootfs.EnvState.MISSING -> "内置环境未安装，请在应用内安装完整环境"
            }
        }

        /** 启动步骤打点 + 崩溃堆栈，写到公共 Download（用户可见）与私有目录 */
        fun mark(step: String) = write("STEP $step")

        fun write(msg: String) {
            synchronized(lock) {
                val line = "[${SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())}] $msg"
                Log.i("QingniDiag", line)
                // 公共 Download：用户用文件管理器直接可见
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val cv = ContentValues().apply {
                            put(MediaStore.Downloads.DISPLAY_NAME, "qingni_diag.log")
                            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                            @Suppress("DEPRECATION")
                            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                        }
                        val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                        uri?.let {
                            ctx.contentResolver.openOutputStream(it, "wa")?.use { os ->
                                os.write((line + "\n").toByteArray(Charsets.UTF_8))
                            }
                        }
                    } else {
                        @Suppress("DEPRECATION")
                        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        File(dir, "qingni_diag.log").appendText(line + "\n")
                    }
                } catch (_: Throwable) {}
                // 私有目录兜底
                try {
                    File(ctx.getExternalFilesDir(null), "crash.log").apply {
                        parentFile?.mkdirs()
                        appendText(line + "\n")
                    }
                } catch (_: Throwable) {}
            }
        }
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        ctx = base
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                write("=== CRASH thread=${t.name} ===")
                write(Log.getStackTraceString(e))
            } catch (_: Throwable) {}
            prev?.uncaughtException(t, e)
        }
        mark("attachBaseContext OK")
    }

    override fun onCreate() {
        super.onCreate()
        mark("Application.onCreate start")
        // 只做毫秒级状态检测，不再静默解压；安装由 MainActivity 弹窗驱动
        refreshRootfsState()
        mark("Application onCreate state: $rootfsState")
    }
}
