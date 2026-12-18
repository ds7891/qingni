package com.qingni.bs

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission

/**
 * 内置完整 Termux 用户态 rootfs。
 *
 * 三个前缀均严格为 31 字节，等价替换 ELF RUNPATH、脚本 shebang、Python sys.prefix 后无需 patchelf：
 *   /data/data/com.termux/files/usr     (Termux 原始路径)
 *   /data/data/com.qingni.bs/rootfs     (App 私有目录：普通用户模式可执行，SELinux app_data_file)
 *   /data/local/tmp/mcpdroid_rootfs     (共享临时目录：Shizuku/adb shell 与 Root 模式可执行)
 *
 * 双份部署原因：Android SELinux 禁止 untrusted_app 执行 shell_data_file(/data/local/tmp) 下的 ELF，
 * 同时禁止 shell 域读取其他 App 的私有数据目录。两份内容完全一致，按执行通道选择对应前缀。
 */
object Rootfs {

    const val PREFIX = "/data/data/com.qingni.bs/rootfs"
    const val MIRROR = "/data/local/tmp/mcpdroid_rootfs"
    const val ASSET = "termux_rootfs.tar.xz"
    private const val PREF_NAME = "rootfs_state"
    private const val KEY_VERSION = "version"
    private const val KEY_MIRROR_VERSION = "mirror_version"
    private const val VERSION = "1"

    val ready: Boolean get() = File(PREFIX, "bin/python3").exists() && File(PREFIX, "bin/bash").exists()
    val mirrorReady: Boolean get() = File(MIRROR, "bin/python3").exists() && File(MIRROR, "bin/bash").exists()

    /** 按执行通道选择实际 prefix */
    fun activePrefix(mode: ShellMode = ShellMode.NORMAL): String =
        if (mode != ShellMode.NORMAL && mirrorReady) MIRROR else PREFIX

    val path: String get() =
        "$PREFIX/bin:$PREFIX/bin/applets:/system/bin:/system/xbin:/sbin"

    fun wrapCommand(cmd: String, mode: ShellMode = ShellMode.NORMAL): String {
        val p = activePrefix(mode)
        return "export PATH='$p/bin:$p/bin/applets:/system/bin:/system/xbin:/sbin'; " +
                "export LD_LIBRARY_PATH='$p/lib'; " +
                "export TERMUX_PREFIX='$p'; " +
                "export PREFIX='$p'; " +
                "export HOME='$p/home'; " +
                "export TMPDIR='/data/local/tmp'; " +
                "export LANG='C.UTF-8'; " +
                "export PYTHONHOME='$p'; " +
                "export PYTHONPATH='$p/lib/python3.14:$p/lib/python3.14/site-packages'; " +
                cmd
    }

    /** 首次启动解压 rootfs 到 App 私有目录，再为 Shizuku/Root 建立一份镜像。后台线程调用。 */
    fun ensure(context: Context, force: Boolean = false, onProgress: (String) -> Unit = {}): String {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (!force && prefs.getString(KEY_VERSION, "") == VERSION && ready) {
            return "内置环境已就绪：$PREFIX" + (if (mirrorReady) "；镜像 $MIRROR" else "")
        }
        val asset = try {
            context.assets.openFd(ASSET)
        } catch (_: Exception) {
            return "未找到内置 rootfs 资源 ($ASSET)"
        }
        val dest = File(PREFIX)
        if (force) dest.deleteRecursively()
        dest.mkdirs()
        val start = System.currentTimeMillis()
        var count = 0
        try {
            asset.createInputStream().use { fis ->
                XZCompressorInputStream(fis).use { xz ->
                    TarArchiveInputStream(xz).use { tar ->
                        var entry = tar.nextEntry
                        while (entry != null) {
                            val name = entry.name.trimStart('/')
                            if (name.isEmpty() || name.startsWith("..")) {
                                entry = tar.nextEntry
                                continue
                            }
                            val out = File(dest, name)
                            if (entry.isDirectory) {
                                out.mkdirs()
                            } else if (entry.isSymbolicLink) {
                                out.parentFile?.mkdirs()
                                if (out.exists() || Files.isSymbolicLink(out.toPath())) out.delete()
                                try {
                                    Files.createSymbolicLink(out.toPath(), java.nio.file.Paths.get(entry.linkName))
                                } catch (_: Exception) {
                                }
                            } else {
                                out.parentFile?.mkdirs()
                                FileOutputStream(out).use { fos ->
                                    val buf = ByteArray(16384)
                                    var n: Int
                                    while (tar.read(buf).also { n = it } > 0) fos.write(buf, 0, n)
                                }
                                val exec = name.startsWith("bin/") || name.startsWith("libexec/")
                                        || name.startsWith("lib/") || entry.mode and 0b001_000_000 != 0
                                out.setReadable(true, false)
                                if (exec) out.setExecutable(true, false)
                            }
                            count++
                            entry = tar.nextEntry
                        }
                    }
                }
            }
        } catch (e: Exception) {
            return "解压内置环境失败：${e.message}"
        }
        File(dest, "home").mkdirs()
        prefs.edit().putString(KEY_VERSION, VERSION).apply()
        val sec = (System.currentTimeMillis() - start) / 1000
        val msg = "内置环境解压完成：$count 个文件，耗时 ${sec}s，路径 $PREFIX"
        onProgress("$msg；正在建立 Shizuku/Root 镜像...")
        val mirrorMsg = syncMirror(context, force)
        return "$msg；$mirrorMsg"
    }

    /** 为 Shizuku/Root 通道复制一份到 /data/local/tmp（新 inode 自动获得 shell_data_file 标签） */
    private fun syncMirror(context: Context, force: Boolean): String {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (!force && prefs.getString(KEY_MIRROR_VERSION, "") == VERSION && mirrorReady) {
            return "Shizuku 镜像已就绪"
        }
        val src = File(PREFIX)
        val dst = File(MIRROR)
        if (!src.exists()) return "Shizuku 镜像跳过（源不存在）"
        if (dst.exists()) dst.deleteRecursively()
        if (!dst.mkdirs()) return "Shizuku 镜像创建目录失败"
        return try {
            copyTree(src.toPath(), dst.toPath())
            dst.setReadable(true, false)
            dst.setExecutable(true, false)
            prefs.edit().putString(KEY_MIRROR_VERSION, VERSION).apply()
            "Shizuku 镜像已就绪：$MIRROR"
        } catch (e: Exception) {
            "Shizuku 镜像失败（不影响普通模式）：${e.message}"
        }
    }

    /**
     * 复制到 Shizuku 镜像时，顺便把文件与软链中的 PREFIX 等长替换为 MIRROR，
     * 使镜像内 ELF RUNPATH / shebang / Python prefix 完全自洽（两者均 31 字节）。
     */
    private fun copyTree(src: java.nio.file.Path, dst: java.nio.file.Path) {
        if (Files.isSymbolicLink(src)) {
            val target = Files.readSymbolicLink(src).toString().replace(PREFIX, MIRROR)
            try { Files.createSymbolicLink(dst, java.nio.file.Paths.get(target)) } catch (_: Exception) {}
            return
        }
        if (Files.isDirectory(src)) {
            Files.createDirectories(dst)
            Files.list(src).use { stream ->
                for (child in stream) copyTree(child, dst.resolve(child.fileName))
            }
            return
        }
        // 等长字节级流式替换（ISO-8859-1 为 1:1 字节映射，不会破坏二进制）
        Files.newInputStream(src).use { ins ->
            Files.newOutputStream(dst).use { outs ->
                val buf = ByteArray(1 shl 20)
                var carry = ByteArray(0)
                val keep = PREFIX.length - 1
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    val data = if (carry.isEmpty()) buf.copyOf(n) else carry + buf.copyOfRange(0, n)
                    if (data.size <= keep) {
                        carry = data
                        continue
                    }
                    val emit = data.copyOfRange(0, data.size - keep)
                    carry = data.copyOfRange(data.size - keep, data.size)
                    outs.write(patchBytes(emit))
                }
                if (carry.isNotEmpty()) outs.write(patchBytes(carry))
            }
        }
        val mode = Files.getPosixFilePermissions(src)
        val target = mutableSetOf<PosixFilePermission>()
        if (PosixFilePermission.OWNER_READ in mode || PosixFilePermission.GROUP_READ in mode
                || PosixFilePermission.OTHERS_READ in mode) {
            target += PosixFilePermission.OWNER_READ
            target += PosixFilePermission.GROUP_READ
            target += PosixFilePermission.OTHERS_READ
        }
        if (PosixFilePermission.OWNER_WRITE in mode) target += PosixFilePermission.OWNER_WRITE
        if (PosixFilePermission.OWNER_EXECUTE in mode || PosixFilePermission.GROUP_EXECUTE in mode
                || PosixFilePermission.OTHERS_EXECUTE in mode) {
            target += PosixFilePermission.OWNER_EXECUTE
            target += PosixFilePermission.GROUP_EXECUTE
            target += PosixFilePermission.OTHERS_EXECUTE
        }
        try { Files.setPosixFilePermissions(dst, target) } catch (_: Exception) {}
    }

    private fun patchBytes(bytes: ByteArray): ByteArray {
        val s = String(bytes, Charsets.ISO_8859_1)
        if (!s.contains(PREFIX)) return bytes
        return s.replace(PREFIX, MIRROR).toByteArray(Charsets.ISO_8859_1)
    }

    fun python(mode: ShellMode = ShellMode.NORMAL): String = "${activePrefix(mode)}/bin/python3"

    fun bin(name: String, mode: ShellMode = ShellMode.NORMAL): String = "${activePrefix(mode)}/bin/$name"

    fun toolList(): List<String> {
        val dir = File(PREFIX, "bin")
        return (dir.listFiles()?.map { it.name } ?: emptyList()).distinct().sorted()
    }
}
