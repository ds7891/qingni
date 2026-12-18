package com.qingni.bs

import java.io.File

/** Python 类工具：基于 APK 内置的完整 CPython 环境（含 pip 与常用科学/网络库） */
object PythonTools {

    /** 内置 Python 工具脚本库（随 rootfs 一并可用） */
    val builtinScripts: Map<String, String> = linkedMapOf(
        "apk_manifest.py" to """
import sys, zipfile
path = sys.argv[1] if len(sys.argv) > 1 else None
if not path:
    print("用法: python3 apk_manifest.py <apk>")
    sys.exit(1)
with zipfile.ZipFile(path) as z:
    names = z.namelist()
    print("条目总数:", len(names))
    for k in ("AndroidManifest.xml", "classes.dex", "resources.arsc", "META-INF/MANIFEST.MF"):
        print(k, "=>", "存在" if k in names else "缺失")
    print("DEX:", ", ".join(n for n in names if n.startswith("classes") and n.endswith(".dex")))
""".trimIndent(),
        "logcat_filter.py" to """
import sys
keywords = ("E/", "F/", "FATAL", "Exception", "AndroidRuntime")
n = 0
for line in sys.stdin:
    if any(k in line for k in keywords):
        print(line.rstrip())
        n += 1
print("--- 命中", n, "行 ---", file=sys.stderr)
""".trimIndent(),
        "zip_info.py" to """
import sys, zipfile
for p in sys.argv[1:]:
    with zipfile.ZipFile(p) as z:
        print(p, "条目:", len(z.namelist()), "大小:", sum(i.file_size for i in z.infolist()))
""".trimIndent(),
        "env_check.py" to """
import sys, platform, os
print("Python:", sys.version.replace(chr(10), " "))
print("平台:", platform.platform())
print("前缀:", sys.prefix)
print("可执行文件:", sys.executable)
print("PATH:", os.environ.get("PATH", ""))
""".trimIndent()
    )

    fun ensureScriptsDir(): File {
        val dir = File(Features.outputDir(), "pyscripts")
        dir.mkdirs()
        builtinScripts.forEach { (name, content) ->
            val f = File(dir, name)
            if (!f.exists()) f.writeText(content, Charsets.UTF_8)
        }
        return dir
    }

    fun version(mode: ShellMode = Shell.bestMode()): String {
        val py = Shell.findPython(mode)
            ?: return "Python 不可用（内置环境尚未解压完成）"
        return Shell.exec("'$py' -c 'import sys; print(sys.version)'", mode, 10000).combined.ifBlank { py }
    }

    fun pipList(mode: ShellMode = Shell.bestMode()): String {
        val py = Shell.findPython(mode) ?: return "Python 不可用"
        return Shell.exec("'$py' -m pip list 2>/dev/null || echo '(pip 未安装)'", mode, 30000).combined
    }

    fun pipInstall(pkg: String, mode: ShellMode = Shell.bestMode()): ExecResult {
        val py = Shell.findPython(mode) ?: return ExecResult(-1, "", "Python 不可用")
        return Shell.exec("'$py' -m pip install --no-input $pkg", mode, 300000)
    }

    fun run(code: String, mode: ShellMode = Shell.bestMode()): ExecResult {
        val python = Shell.findPython(mode)
            ?: return ExecResult(-1, "", "内置 Python 环境尚未就绪，请稍候或在「权限/环境」页手动初始化")
        val script = File(Features.outputDir(), "tmp_${System.currentTimeMillis()}.py")
        script.parentFile?.mkdirs()
        script.writeText(code, Charsets.UTF_8)
        val r = Shell.exec("'$python' '${script.absolutePath}'", mode, 120000)
        script.delete()
        return r
    }

    fun runScriptFile(path: String, args: String = "", mode: ShellMode = Shell.bestMode()): ExecResult {
        val python = Shell.findPython(mode) ?: return ExecResult(-1, "", "内置 Python 环境尚未就绪")
        return Shell.exec("'$python' '$path' $args", mode, 120000)
    }
}
