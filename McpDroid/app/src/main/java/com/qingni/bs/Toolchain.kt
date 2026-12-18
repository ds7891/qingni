package com.qingni.bs

import java.io.File

/**
 * 清风工具链信息：报告内置 JDK17 / jadx / APKEditor / apksigner / 逆向原生库的部署状态。
 * 这些工具由 Rootfs.deployExtTools() 部署到 $PREFIX/opt/qftools。
 */
object Toolchain {

    private fun qt(sub: String) = File(Rootfs.PREFIX, Rootfs.QFTOOLS_REL + "/" + sub)

    private fun line(label: String, ok: Boolean, detail: String = "") =
        "$label: ${if (ok) "就绪" else "缺失"}${if (detail.isNotBlank() && ok) " ($detail)" else ""}"

    fun info(): String {
        val javaOk = File(qt("jdk/jdk17/bin/java").path).isFile
        val modulesOk = File(qt("jdk/jdk17/lib/modules").path).isFile
        val jadxOk = File(qt("jars/jadx-runtime.jar").path).isFile
        val editorOk = File(qt("jars/APKEditor.jar").path).isFile
        val signerOk = File(qt("jars/apksigner.jar").path).isFile
        val androidJarOk = File(qt("jars/android-34.jar").path).isFile
        val busyboxOk = File(qt("bin/busybox").path).isFile
        val libDir = qt("libs")
        val libs = libDir.listFiles()?.count { it.name.endsWith(".so") } ?: 0
        val hasFrida = File(libDir, "libfrida_server.so").isFile
        val hasRizin = File(libDir, "librz_core.so").isFile
        val hasGhidra = File(libDir, "libcore_ghidra.so").isFile
        val hasBlutter = libDir.listFiles()?.any { it.name.startsWith("libblutter_") && it.name.endsWith(".so") } == true
        val hasCloudflared = File(libDir, "libcloudflared.so").isFile

        return buildString {
            appendLine("清风工具链目录: ${Rootfs.PREFIX}/${Rootfs.QFTOOLS_REL}")
            appendLine("总体状态: ${if (Rootfs.extReady) "完整" else "不完整（请在设置页修补环境）"}")
            appendLine()
            appendLine("【Java 工具链】")
            appendLine(line("JDK17 java", javaOk, "bin/java"))
            appendLine(line("JDK17 modules", modulesOk, "lib/modules"))
            appendLine("可用命令: java / javac / jar / keytool / jarsigner")
            appendLine()
            appendLine("【反编译 / APK 工具】")
            appendLine(line("jadx", jadxOk, "jadx-runtime.jar (含 smali/baksmali/dx)"))
            appendLine(line("APKEditor", editorOk, "decode / build / merge"))
            appendLine(line("apksigner", signerOk, "v1+v2+v3"))
            appendLine(line("android.jar", androidJarOk, "android-34.jar"))
            appendLine()
            appendLine("【原生逆向库】($libs 个 .so)")
            appendLine(line("frida-server", hasFrida))
            appendLine(line("rizin", hasRizin))
            appendLine(line("ghidra", hasGhidra))
            appendLine(line("blutter", hasBlutter))
            appendLine(line("cloudflared", hasCloudflared))
            appendLine(line("busybox", busyboxOk))
        }.trimEnd()
    }
}
