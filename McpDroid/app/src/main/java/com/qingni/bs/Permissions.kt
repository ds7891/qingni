package com.qingni.bs

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

object Permissions {

    const val REQ_LEGACY_STORAGE = 1001
    const val REQ_SHIZUKU = 1002

    fun hasAllFilesAccess(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        ContextCompat.checkSelfPermission(
            App.ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun hasInstallPermission(): Boolean = App.ctx.packageManager.canRequestPackageInstalls()

    fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(App.ctx)

    fun requestStorage(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val uri = Uri.parse("package:${activity.packageName}")
                activity.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, uri))
            } catch (_: Exception) {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            ActivityCompat.requestPermissions(
                activity,
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ),
                REQ_LEGACY_STORAGE
            )
        }
    }

    fun requestInstallPermission(activity: Activity) {
        val uri = Uri.parse("package:${activity.packageName}")
        activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, uri))
    }

    fun requestOverlayPermission(activity: Activity) {
        val uri = Uri.parse("package:${activity.packageName}")
        activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri))
    }

    fun statusLines(): List<Pair<String, Boolean>> = listOf(
        "全部文件访问（Android 11+ / 存储）" to hasAllFilesAccess(),
        "安装未知应用（APK 安装）" to hasInstallPermission(),
        "Shizuku 服务可用" to Shell.isShizukuAvailable(),
        "Shizuku 已授权" to Shell.isShizukuGranted(),
        "Root（su）可用" to Shell.isRootAvailable(),
        "悬浮窗权限" to hasOverlayPermission()
    )
}
