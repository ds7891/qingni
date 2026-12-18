package com.qingni.bs

import java.io.File

/**
 * 源码构建编排：
 * - 检测源码目录中的 Gradle 工程与设备上的 JDK/Gradle 环境；
 * - 若具备环境则执行 gradle 构建并对产物签名；
 * - 若不具备则给出明确诊断（Android 无法在纯 App 内运行完整 Gradle/JDK，需借助 Termux/Shizuku 环境）。
 */
object BuildTools {

    fun detect(sourceDir: String): String {
        val root = File(sourceDir)
        if (!root.exists() || !root.isDirectory) return "源码目录不存在：$sourceDir"
        val hasSettings = File(root, "settings.gradle").exists() || File(root, "settings.gradle.kts").exists()
        val hasBuild = File(root, "build.gradle").exists() || File(root, "build.gradle.kts").exists()
        val hasWrapper = File(root, "gradlew").exists()
        val java = Shell.exec("command -v java; java -version 2>&1 | head -1", ShellMode.NORMAL, 3000).combined
        val gradle = Shell.exec("command -v gradle; gradle --version 2>&1 | head -1", ShellMode.NORMAL, 3000).combined
        return buildString {
            appendLine("源码目录: ${root.absolutePath}")
            appendLine("settings.gradle: ${if (hasSettings) "有" else "无"}")
            appendLine("build.gradle: ${if (hasBuild) "有" else "无"}")
            appendLine("gradlew: ${if (hasWrapper) "有" else "无"}")
            appendLine("--- 设备构建环境 ---")
            appendLine("java: ${java.ifBlank { "未找到" }}")
            appendLine("gradle: ${gradle.ifBlank { "未找到" }}")
            appendLine("ANDROID_HOME: ${System.getenv("ANDROID_HOME") ?: "未设置"}")
            appendLine("结论: " + if (!hasBuild) "不是标准 Gradle Android 工程"
            else if (java.isBlank() || (!hasWrapper && gradle.isBlank())) "缺少 JDK/Gradle，需在 Termux 安装 openjdk-17 与 gradle，或把构建放到 PC/云端"
            else "具备构建条件，可执行构建")
        }.trimEnd()
    }

    fun build(sourceDir: String, task: String = "assembleDebug", mode: ShellMode = ShellMode.NORMAL): ExecResult {
        val root = File(sourceDir)
        if (!root.exists()) return ExecResult(-1, "", "源码目录不存在")
        val cmd = if (File(root, "gradlew").exists()) {
            "cd '${root.absolutePath}' && chmod +x ./gradlew && ./gradlew $task --no-daemon"
        } else {
            "cd '${root.absolutePath}' && gradle $task --no-daemon"
        }
        return Shell.exec(cmd, mode, 600000)
    }

    /** 查找构建产物 APK */
    fun findOutputs(sourceDir: String): List<String> {
        val root = File(sourceDir)
        if (!root.exists()) return emptyList()
        return root.walkTopDown().filter { it.isFile && it.extension.equals("apk", true) }
            .map { it.absolutePath }.toList()
    }
}
