package com.qingni.bs

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder

/** 前台服务承载 MCP Server，常驻通知保证退到后台后 JSON-RPC 服务持续可用。 */
class McpService : Service() {

    companion object {
        const val CHANNEL_ID = "mcp_service"
        const val NOTIF_ID = 1001
        const val ACTION_START = "mcp.start"
        const val ACTION_STOP = "mcp.stop"
        const val EXTRA_PORT = "port"
        const val EXTRA_TOKEN = "token"

        fun start(context: Context, port: Int, token: String) {
            val i = Intent(context, McpService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PORT, port)
                putExtra(EXTRA_TOKEN, token)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i)
            else context.startService(i)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, McpService::class.java).apply { action = ACTION_STOP })
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                McpServer.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_START -> {
                val port = intent.getIntExtra(EXTRA_PORT, McpServer.DEFAULT_PORT)
                val token = intent.getStringExtra(EXTRA_TOKEN) ?: ""
                McpServer.start(port, token)
                startForeground(NOTIF_ID, buildNotification())
            }
        }
        // 被系统回收后尽力重建，但不自动重启未启动的服务
        return START_NOT_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "MCP 服务", NotificationManager.IMPORTANCE_LOW).apply {
                description = "清逆 MCP JSON-RPC 服务运行中"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentTitle("清逆 MCP 服务运行中")
            .setContentText("${McpServer.connectionUrl()}　点击管理")
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }
}
