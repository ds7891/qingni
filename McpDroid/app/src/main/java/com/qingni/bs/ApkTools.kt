package com.qingni.bs

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File

object ApkTools {

    fun unpack(apkPath: String, outDir: String): String {
        val n = ApkSigner.unpack(File(apkPath), File(outDir))
        return "解包完成：$n 个文件 -> $outDir"
    }

    fun repack(srcDir: String, outApk: String): String {
        ApkSigner.repack(File(srcDir), File(outApk))
        return "重打包完成（resources.arsc 已 4 字节对齐）-> $outApk"
    }

    fun sign(inputApk: String, keystore: String, storePass: String,
             alias: String, keyPass: String, outApk: String): String {
        ApkSigner.sign(inputApk, keystore, storePass, alias, keyPass, outApk)
        return "重签名完成（v1 + v2）-> $outApk"
    }

    fun info(apkPath: String): String = try {
        // 纯 ZIP 解析，避免 getPackageArchiveInfo 在超大 APK 上 native 崩溃导致断流
        ApkSigner.inspect(File(apkPath))
    } catch (e: Throwable) {
        "解析失败: ${e.javaClass.simpleName}: ${e.message}"
    }

    /** 安装 APK（需安装未知应用权限，Shizuku/Root 可静默安装） */
    fun install(apkPath: String, mode: ShellMode): ExecResult {
        val f = java.io.File(apkPath)
        if (!f.exists()) return ExecResult(-1, "", "APK 不存在: $apkPath")
        return when (mode) {
            ShellMode.NORMAL ->
                Shell.exec("am start -a android.intent.action.VIEW -d file://$apkPath -t application/vnd.android.package-archive", mode)
            ShellMode.SHIZUKU, ShellMode.ROOT -> {
                // 静默安装；-r 保留数据、-d 允许降级。安装大包给足超时
                val r = Shell.exec("pm install -r -d '$apkPath'", mode, 180000)
                val okHint = if (r.ok && r.combined.contains("Success", true)) " [安装成功]" else ""
                ExecResult(r.exitCode, r.stdout + okHint, r.stderr)
            }
        }
    }

    /** 尝试启动指定包名的主 Activity（用于验证改造后的 APK） */
    fun launch(pkg: String, mode: ShellMode): ExecResult =
        Shell.exec("monkey -p $pkg -c android.intent.category.LAUNCHER 1", mode, 10000)
}
