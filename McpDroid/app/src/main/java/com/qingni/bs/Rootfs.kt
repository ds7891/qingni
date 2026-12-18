package com.qingni.bs

import android.content.Context
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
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
    /** 清风工具链扩展包（JDK17 / jadx / APKEditor / apksigner / rizin / frida 等） */
    const val EXT_ASSET = "ext_tools.tar.xz"
    const val QFTOOLS_REL = "opt/qftools"
    private const val PREF_NAME = "rootfs_state"
    private const val KEY_VERSION = "version"
    private const val KEY_MIRROR_VERSION = "mirror_version"
    private const val VERSION = "3"
    private const val MARKER = ".complete"
    private const val EXPECTED_UNCOMPRESSED = 1067L * 1024 * 1024

    /** 环境完整性状态 */
    enum class EnvState { COMPLETE, INCOMPLETE, MISSING }

    val ready: Boolean get() = File(PREFIX, "bin/python3").exists() && File(PREFIX, "bin/bash").exists()
    val mirrorReady: Boolean get() = File(MIRROR, "bin/python3").exists() && File(MIRROR, "bin/bash").exists()

    /**
     * 快速检测环境完整性（毫秒级，无需联网/下载）：
     * - 连 python3/bash 都没有             → 从未安装（MISSING）
     * - 缺核心文件 / 安装标记 / 版本不符    → 不完整（INCOMPLETE）
     * - 工具数低于安装时记录的基准          → 不完整（工具被删/丢失，需修补）
     * - 其余                              → 完整（COMPLETE）
     */
    fun status(context: Context): EnvState {
        val prefix = File(PREFIX)
        val py = File(prefix, "bin/python3")
        val bash = File(prefix, "bin/bash")
        if (!py.exists() && !bash.exists()) return EnvState.MISSING
        if (!py.exists() || !bash.exists()) return EnvState.INCOMPLETE
        if (!File(prefix, "bin/pip3").exists() || !File(prefix, "lib/python3.14").isDirectory) {
            return EnvState.INCOMPLETE
        }
        // 安装标记不存在 = 上次没装完（旧版无标记，降级为核心文件判断）
        val marker = File(prefix, MARKER)
        if (!marker.exists()) return EnvState.INCOMPLETE
        val lines = try { marker.readLines(Charsets.UTF_8) } catch (_: Exception) { emptyList() }
        if (lines.getOrNull(0)?.trim() != VERSION) return EnvState.INCOMPLETE
        // v2 起：清风工具链缺失也视为不完整（触发增量修补）
        if (!extReady) return EnvState.INCOMPLETE
        // 记录基准工具数（第 4 行）与实际对比：明显缺失则判定需修补
        val expectedTools = lines.getOrNull(3)?.trim()?.toIntOrNull() ?: -1
        val actualTools = File(prefix, "bin").listFiles()?.size ?: 0
        if (expectedTools > 0) {
            if (actualTools < expectedTools * 0.95) return EnvState.INCOMPLETE
        } else {
            // 旧版标记缺工具数基准：以当前数量补写一次（视为此刻完整），后续即可检测丢失
            if (actualTools > 0) {
                try {
                    marker.writeText("$VERSION\n${lines.getOrNull(1)?.trim() ?: 0}\n${lines.getOrNull(2)?.trim() ?: 0}\n$actualTools", Charsets.UTF_8)
                } catch (_: Exception) {}
            }
        }
        return EnvState.COMPLETE
    }

    /** 按执行通道选择实际 prefix */
    fun activePrefix(mode: ShellMode = ShellMode.NORMAL): String =
        if (mode != ShellMode.NORMAL && mirrorReady) MIRROR else PREFIX

    val path: String get() =
        "$PREFIX/bin:$PREFIX/bin/applets:$PREFIX/$QFTOOLS_REL/bin:/system/bin:/system/xbin:/sbin"

    /** 清风工具链是否部署完整（java wrapper 存在 + JDK 已二次解压） */
    val extReady: Boolean get() = File(PREFIX, "$QFTOOLS_REL/bin/java").exists() &&
            File(PREFIX, "$QFTOOLS_REL/jdk/jdk17/lib/modules").isFile

    fun wrapCommand(cmd: String, mode: ShellMode = ShellMode.NORMAL): String {
        val p = activePrefix(mode)
        val qt = "$p/$QFTOOLS_REL"
        return "export PATH='$p/bin:$p/bin/applets:$qt/bin:/system/bin:/system/xbin:/sbin'; " +
                "export LD_LIBRARY_PATH='$p/lib'; " +
                "export QFTOOLS='$qt'; " +
                "export TERMUX_PREFIX='$p'; " +
                "export PREFIX='$p'; " +
                "export HOME='$p/home'; " +
                "export TMPDIR='/data/local/tmp'; " +
                "export LANG='C.UTF-8'; " +
                "export PYTHONHOME='$p'; " +
                "export PYTHONPATH='$p/lib/python3.14:$p/lib/python3.14/site-packages'; " +
                cmd
    }

    /**
     * 解压 rootfs 到 App 私有目录，再为 Shizuku/Root 建立镜像。后台线程调用。
     *
     * @param force       强制重新安装（先删除旧目录）
     * @param onlyMissing 仅补装缺失文件（用于"继续安装缺失的"场景，已存在且大小一致的文件跳过）
     * @param onProgress  进度回调：percent 0..100，msg 为详细说明
     */
    fun ensure(
        context: Context,
        force: Boolean = false,
        onlyMissing: Boolean = false,
        onProgress: (percent: Int, msg: String) -> Unit = { _, _ -> }
    ): String {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        if (!force && !onlyMissing && prefs.getString(KEY_VERSION, "") == VERSION
                && status(context) == EnvState.COMPLETE) {
            onProgress(100, "内置环境已就绪")
            val mirrorMsg = syncMirror(context, false, onProgress)
            return "内置环境已就绪：$PREFIX" + (if (mirrorReady) "；镜像 $MIRROR" else "") +
                    "；$mirrorMsg"
        }
        val asset = try {
            context.assets.openFd(ASSET)
        } catch (_: Exception) {
            return "未找到内置 rootfs 资源 ($ASSET)"
        }
        val totalCompressed = asset.length
        val dest = File(PREFIX)
        if (force) dest.deleteRecursively()
        dest.mkdirs()
        val start = System.currentTimeMillis()
        var count = 0
        var skipped = 0
        var lastPct = -1
        val counting = CountingInputStream(asset.createInputStream())
        try {
            counting.use { fis ->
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
                                if (!onlyMissing || !Files.isSymbolicLink(out.toPath())) {
                                    if (out.exists() || Files.isSymbolicLink(out.toPath())) out.delete()
                                    try {
                                        Files.createSymbolicLink(out.toPath(), java.nio.file.Paths.get(entry.linkName))
                                    } catch (_: Exception) {
                                    }
                                } else skipped++
                            } else {
                                out.parentFile?.mkdirs()
                                // 仅补缺失模式：目标存在且大小一致则跳过（tar 会在 nextEntry 时自动消费剩余数据）
                                if (onlyMissing && out.isFile && entry.size >= 0 && out.length() == entry.size) {
                                    skipped++
                                } else {
                                    FileOutputStream(out).use { fos ->
                                        val buf = ByteArray(16384)
                                        var n: Int
                                        while (tar.read(buf).also { n = it } > 0) fos.write(buf, 0, n)
                                    }
                                }
                                val exec = name.startsWith("bin/") || name.startsWith("libexec/")
                                        || name.startsWith("lib/") || entry.mode and 0b001_000_000 != 0
                                out.setReadable(true, false)
                                if (exec) out.setExecutable(true, false)
                            }
                            count++
                            // 解压阶段映射到 0..90%，压缩流读取进度与解压进度近似线性
                            val pct = if (totalCompressed > 0)
                                (counting.consumed * 90 / totalCompressed).coerceIn(0, 90).toInt() else 90
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct, "已处理 $count 个文件 · 已读取 ${fmtMb(counting.consumed)} / ${fmtMb(totalCompressed)}")
                            }
                            entry = tar.nextEntry
                        }
                    }
                }
            }
        } catch (e: Exception) {
            return "解压内置环境失败：${e.message}"
        }
        File(dest, "home").mkdirs()
        val toolCount = File(dest, "bin").listFiles()?.size ?: 0
        // 写入安装标记：版本 / tar条目数 / 跳过数 / 工具数基准，供完整性检测比对
        try { File(dest, MARKER).writeText("$VERSION\n$count\n$skipped\n$toolCount", Charsets.UTF_8) } catch (_: Exception) {}
        onProgress(91, "正在部署清风工具链（JDK / jadx / APKEditor / 逆向库）...")
        val extMsg = deployExtTools(context, onlyMissing)
        prefs.edit().putString(KEY_VERSION, VERSION).apply()
        val sec = (System.currentTimeMillis() - start) / 1000
        val msg = "内置环境解压完成：$count 个文件${if (skipped > 0) "（跳过 $skipped 个已完成）" else ""}，耗时 ${sec}s；$extMsg"
        onProgress(92, "$msg；正在建立 Shizuku/Root 镜像...")
        val mirrorMsg = syncMirror(context, force, onProgress)
        onProgress(100, "$msg；$mirrorMsg")
        return "$msg；$mirrorMsg"
    }

    /**
     * 部署清风工具链扩展包到 $PREFIX/opt/qftools。
     * ext_tools.tar.xz 内含 qftools/{bin,jars,libs,jdk/jdk17/...}。
     * v3 起 JDK 已在打包阶段直接展开为目录（不再内嵌 jdk17-arm64.tar.gz 二次解压），
     * 消除 gzip→xz 的二次压缩浪费，减小包体并简化部署。
     */
    private fun deployExtTools(context: Context, onlyMissing: Boolean): String {
        if (onlyMissing && extReady) return "清风工具链已就绪"
        val asset = try { context.assets.openFd(EXT_ASSET) } catch (_: Exception) {
            return "清风工具链资源缺失（$EXT_ASSET）"
        }
        return try {
            asset.createInputStream().use { fis ->
                XZCompressorInputStream(fis).use { xz ->
                    TarArchiveInputStream(xz).use { tar ->
                        var entry = tar.nextEntry
                        while (entry != null) {
                            val name = entry.name.trimStart('/')  // qftools/...
                            if (name.isEmpty() || name.startsWith("..")) { entry = tar.nextEntry; continue }
                            val out = File(PREFIX, name)
                            if (entry.isDirectory) {
                                out.mkdirs()
                            } else if (!entry.isSymbolicLink) {
                                out.parentFile?.mkdirs()
                                if (!(onlyMissing && out.isFile && entry.size >= 0 && out.length() == entry.size)) {
                                    FileOutputStream(out).use { fos ->
                                        val buf = ByteArray(16384)
                                        var n: Int
                                        while (tar.read(buf).also { n = it } > 0) fos.write(buf, 0, n)
                                    }
                                }
                                out.setReadable(true, false)
                                // JDK 的 java/javac 等可执行文件位于 jdk/jdk17/bin/，需保留执行位
                                if (name.contains("/bin/") || name.endsWith(".so")
                                        || name.contains("/lib/")) out.setExecutable(true, false)
                            }
                            entry = tar.nextEntry
                        }
                    }
                }
            }
            if (extReady) "清风工具链已部署（JDK/jadx/APKEditor/逆向库）" else "清风工具链部署未完成"
        } catch (e: Exception) {
            "清风工具链部署失败：${e.message}"
        }
    }

    private fun fmtMb(b: Long): String = "%.1f MB".format(b / 1048576.0)

    /** 公开入口：为 Shizuku/Root 通道重建镜像（设置页按钮 / MCP mirror_rebuild 工具调用） */
    fun ensureMirror(context: Context, force: Boolean = false,
                     onProgress: (Int, String) -> Unit = { _, _ -> }): String =
        syncMirror(context, force, onProgress)

    /** 为 Shizuku/Root 通道复制一份到 /data/local/tmp（新 inode 自动获得 shell_data_file 标签） */
    private fun syncMirror(context: Context, force: Boolean, onProgress: (Int, String) -> Unit): String {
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
            val counter = MirrorCounter()
            copyTree(src.toPath(), dst.toPath(), counter, onProgress)
            dst.setReadable(true, false)
            dst.setExecutable(true, false)
            prefs.edit().putString(KEY_MIRROR_VERSION, VERSION).apply()
            "Shizuku 镜像已就绪：$MIRROR"
        } catch (e: Exception) {
            "Shizuku 镜像失败（不影响普通模式）：${e.message}"
        }
    }

    private class MirrorCounter {
        var bytes = 0L
        var files = 0
        var lastPct = 92
    }

    /**
     * 复制到 Shizuku 镜像时，顺便把文件与软链中的 PREFIX 等长替换为 MIRROR，
     * 使镜像内 ELF RUNPATH / shebang / Python prefix 完全自洽（两者均 31 字节）。
     */
    private fun copyTree(src: java.nio.file.Path, dst: java.nio.file.Path, c: MirrorCounter,
                         onProgress: (Int, String) -> Unit) {
        if (Files.isSymbolicLink(src)) {
            val target = Files.readSymbolicLink(src).toString().replace(PREFIX, MIRROR)
            try { Files.createSymbolicLink(dst, java.nio.file.Paths.get(target)) } catch (_: Exception) {}
            return
        }
        if (Files.isDirectory(src)) {
            Files.createDirectories(dst)
            Files.list(src).use { stream ->
                for (child in stream) copyTree(child, dst.resolve(child.fileName), c, onProgress)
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
                    val patched = patchBytes(emit)
                    outs.write(patched)
                    c.bytes += patched.size
                }
                if (carry.isNotEmpty()) {
                    val patched = patchBytes(carry)
                    outs.write(patched)
                    c.bytes += patched.size
                }
            }
        }
        c.files++
        val pct = (92 + c.bytes * 7 / EXPECTED_UNCOMPRESSED).coerceIn(92, 99).toInt()
        if (pct != c.lastPct) {
            c.lastPct = pct
            onProgress(pct, "正在建立 Shizuku/Root 镜像 · 已复制 ${fmtMb(c.bytes)}")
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

    /** 统计底层压缩流已消费字节数，用于精确进度 */
    private class CountingInputStream(private val src: InputStream) : InputStream() {
        var consumed = 0L
            private set
        override fun read(): Int {
            val b = src.read()
            if (b >= 0) consumed++
            return b
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = src.read(b, off, len)
            if (n > 0) consumed += n
            return n
        }
        override fun close() = src.close()
    }

    fun python(mode: ShellMode = ShellMode.NORMAL): String = "${activePrefix(mode)}/bin/python3"

    fun bin(name: String, mode: ShellMode = ShellMode.NORMAL): String = "${activePrefix(mode)}/bin/$name"

    fun toolList(): List<String> {
        val dir = File(PREFIX, "bin")
        val ext = File(PREFIX, "$QFTOOLS_REL/bin")
        return ((dir.listFiles()?.map { it.name } ?: emptyList()) +
                (ext.listFiles()?.map { "qf:${it.name}" } ?: emptyList())).distinct().sorted()
    }
}
