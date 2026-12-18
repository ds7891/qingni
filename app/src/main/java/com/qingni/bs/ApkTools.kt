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

    fun info(apkPath: String): String {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            PackageManager.GET_META_DATA or PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_META_DATA or PackageManager.GET_SIGNATURES
        }
        val pi: PackageInfo? = try {
            App.ctx.packageManager.getPackageArchiveInfo(apkPath, flags)
        } catch (_: Exception) {
            null
        }
        if (pi == null) return "无法解析 APK：$apkPath"
        val app = pi.applicationInfo
        app?.sourceDir = apkPath
        app?.publicSourceDir = apkPath
        val label = app?.loadLabel(App.ctx.packageManager)?.toString() ?: pi.packageName
        val sizeMb = "%.2f".format(File(apkPath).length() / 1024.0 / 1024.0)
        val minSdk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pi.applicationInfo?.minSdkVersion ?: -1
        } else -1
        return buildString {
            appendLine("应用: $label")
            appendLine("包名: ${pi.packageName}")
            appendLine("版本: ${pi.versionName} (${pi.versionCode})")
            appendLine("minSdk: $minSdk  targetSdk: ${pi.applicationInfo?.targetSdkVersion}")
            appendLine("大小: $sizeMb MB")
            val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pi.signingInfo?.apkContentsSigners
            } else {
                @Suppress("DEPRECATION") pi.signatures
            }
            appendLine("签名数: ${sigs?.size ?: 0}")
            sigs?.firstOrNull()?.let { s ->
                val md = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
                appendLine("签名 SHA-256: ${md.joinToString("") { "%02x".format(it) }.take(64)}")
            }
        }.trimEnd()
    }

    /** 安装 APK（需安装未知应用权限，Shizuku/Root 可静默安装） */
    fun install(apkPath: String, mode: ShellMode): ExecResult = when (mode) {
        ShellMode.NORMAL -> Shell.exec("am start -a android.intent.action.VIEW -d file://$apkPath -t application/vnd.android.package-archive", mode)
        ShellMode.SHIZUKU, ShellMode.ROOT -> Shell.exec("pm install -r -d $apkPath", mode)
    }

    /** 尝试启动指定包名的主 Activity（用于验证改造后的 APK） */
    fun launch(pkg: String, mode: ShellMode): ExecResult =
        Shell.exec("monkey -p $pkg -c android.intent.category.LAUNCHER 1", mode, 10000)
}
