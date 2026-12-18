package com.qingni.bs

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.io.File

internal fun Context.scrollable(build: LinearLayout.() -> Unit): ScrollView {
    val ll = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(28, 24, 28, 40)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT)
        build()
    }
    return ScrollView(this).apply {
        addView(ll, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        setBackgroundColor(Color.parseColor("#F7F8FA"))
    }
}

internal fun LinearLayout.section(title: String, block: LinearLayout.() -> Unit): LinearLayout {
    addView(TextView(context).apply {
        text = title
        textSize = 16f
        setTextColor(Color.parseColor("#1A73E8"))
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setPadding(0, 22, 0, 10)
    })
    val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.WHITE)
        setPadding(22, 18, 22, 18)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = 14
        }
        elevation = 2f
        block()
    }
    addView(card)
    return card
}

internal fun LinearLayout.field(label: String, hint: String = "", default: String = ""): EditText {
    addView(TextView(context).apply {
        text = label
        textSize = 13f
        setTextColor(Color.parseColor("#555555"))
        setPadding(0, 8, 0, 4)
    })
    return EditText(context).apply {
        this.hint = hint
        setText(default)
        textSize = 14f
        setTextColor(Color.parseColor("#222222"))
        inputType = InputType.TYPE_CLASS_TEXT
        setPadding(14, 10, 14, 10)
        setBackgroundColor(Color.parseColor("#F1F3F4"))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = 8
        }
        addView(this)
    }
}

internal fun LinearLayout.action(text: String, onClick: () -> Unit): Button =
    Button(context).apply {
        this.text = text
        isAllCaps = false
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = 8
        }
        setOnClickListener { onClick() }
        addView(this)
    }

internal fun LinearLayout.actions(vararg buttons: Pair<String, () -> Unit>) {
    val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = 8
        }
    }
    buttons.forEach { (text, cb) ->
        row.addView(Button(context).apply {
            this.text = text
            isAllCaps = false
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = 6; leftMargin = 6
            }
            setOnClickListener { cb() }
        })
    }
    addView(row)
}

internal fun LinearLayout.outputBox(hint: String = "输出将显示在这里"): TextView =
    TextView(context).apply {
        this.hint = hint
        textSize = 12f
        setTextColor(Color.parseColor("#222222"))
        typeface = android.graphics.Typeface.MONOSPACE
        setBackgroundColor(Color.parseColor("#F1F3F4"))
        setPadding(14, 12, 14, 12)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = 8
        }
        addView(this)
    }

internal fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

/** 内置文件/目录选择器（无需外部存储框架，支持任意绝对路径） */
internal fun Context.pickPath(
    startPath: String = "/storage/emulated/0",
    pickDirectory: Boolean = false,
    onPicked: (String) -> Unit
) {
    var current = File(startPath)
    if (!current.exists()) current = File("/")

    fun showDialog(dir: File) {
        val entries = (dir.listFiles()?.toList()?.sortedWith(compareBy({ !it.isDirectory }, { it.name })) ?: emptyList())
        val display = mutableListOf<String>()
        val files = mutableListOf<File>()
        if (dir.parentFile != null) {
            display.add(".. (上级目录)")
            files.add(dir.parentFile!!)
        }
        entries.filter { it.canRead() }.forEach {
            display.add((if (it.isDirectory) "📁 " else "📄 ") + it.name +
                    (if (it.isDirectory) "" else "  ${it.length()}B"))
            files.add(it)
        }
        val kind = if (pickDirectory) "目录" else "文件"
        val title = "选择$kind：${dir.absolutePath}"
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(display.toTypedArray()) { _, which ->
                val f = files[which]
                if (f.isDirectory) {
                    if (pickDirectory) {
                        AlertDialog.Builder(this)
                            .setTitle("选择此目录？")
                            .setMessage(f.absolutePath)
                            .setPositiveButton("选择") { _, _ -> onPicked(f.absolutePath) }
                            .setNegativeButton("进入目录") { _, _ -> showDialog(f) }
                            .setNeutralButton("取消", null).show()
                    } else showDialog(f)
                } else if (!pickDirectory) {
                    onPicked(f.absolutePath)
                }
            }
            .setNegativeButton("手动输入路径") {
                _, _ -> promptPath(default = dir.absolutePath, onPicked = onPicked)
            }
            .setPositiveButton(if (pickDirectory) "选当前目录" else "取消",
                if (pickDirectory) { _, _ -> onPicked(dir.absolutePath) } else null)
            .show()
    }
    showDialog(current)
}

internal fun Context.promptPath(default: String = "", hint: String = "绝对路径", onPicked: (String) -> Unit) {
    val et = EditText(this).apply {
        setText(default)
        this.hint = hint
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setPadding(24, 16, 24, 16)
    }
    AlertDialog.Builder(this).setTitle("输入路径").setView(et)
        .setPositiveButton("确定") { _, _ -> onPicked(et.text.toString().trim()) }
        .setNegativeButton("取消", null).show()
}
