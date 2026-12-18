package com.qingni.bs

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.fragment.app.Fragment
import java.util.concurrent.Executors

/** 极简设计系统：中性黑白灰 + 单一状态色，细边框、无阴影、无渐变。 */
internal object D {
    val BG = Color.parseColor("#F6F7F9")
    val SURFACE = Color.WHITE
    val LINE = Color.parseColor("#E5E7EB")
    val TEXT = Color.parseColor("#111418")
    val MUTED = Color.parseColor("#6B7280")
    val SUBTLE = Color.parseColor("#9CA3AF")
    val GREEN = Color.parseColor("#12A150")
    val RED = Color.parseColor("#E5484D")
    val MONO = Typeface.MONOSPACE

    fun dp(ctx: Context, v: Number): Int =
        (ctx.resources.displayMetrics.density * v.toFloat() + 0.5f).toInt()

    fun round(color: Int, radius: Int, stroke: Int? = null, sw: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = radius.toFloat()
            if (stroke != null && sw > 0) setStroke(sw, stroke)
        }
}

internal fun Context.dp(v: Number): Int = D.dp(this, v)

/** 页面滚动容器 */
internal fun Context.page(build: LinearLayout.() -> Unit): View {
    val scroll = ScrollView(this).apply { setBackgroundColor(D.BG); isFillViewport = true }
    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(32))
        build()
    }
    scroll.addView(col, android.widget.FrameLayout.LayoutParams(
        android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT))
    return scroll
}

internal fun LinearLayout.pageHeader(title: String, sub: String? = null) {
    addView(TextView(context).apply {
        text = title; textSize = 23f; setTextColor(D.TEXT); typeface = Typeface.DEFAULT_BOLD
        letterSpacing = 0.01f
    })
    if (!sub.isNullOrBlank()) addView(TextView(context).apply {
        text = sub; textSize = 12.5f; setTextColor(D.MUTED)
        setPadding(0, context.dp(5), 0, 0)
    })
    addView(View(context).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(18))
    })
}

internal fun LinearLayout.card(build: LinearLayout.() -> Unit): LinearLayout {
    val c = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = D.round(D.SURFACE, context.dp(12), D.LINE, context.dp(1))
        setPadding(context.dp(15), context.dp(13), context.dp(15), context.dp(13))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(11) }
        build()
    }
    addView(c)
    return c
}

internal fun Context.cardTitle(text: String, trailing: String? = null, onTrailing: (() -> Unit)? = null): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(this@cardTitle).apply {
            this.text = text; textSize = 13.5f; setTextColor(D.TEXT); typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (trailing != null) addView(TextView(this@cardTitle).apply {
            this.text = trailing; textSize = 12f; setTextColor(D.MUTED)
            setPadding(dp(10), dp(2), dp(2), dp(2))
            isClickable = true
            setOnClickListener { onTrailing?.invoke() }
        })
        setPadding(0, 0, 0, dp(10))
    }

internal fun Context.cap(label: String): TextView = TextView(this).apply {
    text = label; textSize = 11.5f; setTextColor(D.MUTED)
    setPadding(dp(1), dp(8), 0, dp(5))
}

internal fun Context.hint(text: String): TextView = TextView(this).apply {
    this.text = text; textSize = 11.5f; setTextColor(D.SUBTLE)
    setPadding(dp(1), dp(7), 0, 0)
    setLineSpacing(dp(2).toFloat(), 1f)
}

internal fun Context.input(
    hintText: String,
    value: String = "",
    numeric: Boolean = false,
    mono: Boolean = false
): EditText = EditText(this).apply {
    hint = hintText
    if (value.isNotEmpty()) setText(value)
    textSize = 14f
    setTextColor(D.TEXT)
    setHintTextColor(D.SUBTLE)
    background = D.round(D.BG, dp(9), D.LINE, dp(1))
    setPadding(dp(12), dp(10), dp(12), dp(10))
    inputType = if (numeric) InputType.TYPE_CLASS_NUMBER
    else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    if (mono) typeface = D.MONO
    layoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(8) }
}

/** 文字按钮：primary 为黑底白字，secondary 为白底描边 */
internal fun Context.btn(text: String, primary: Boolean, onClick: () -> Unit): TextView =
    TextView(this).apply {
        this.text = text
        textSize = 13f
        gravity = Gravity.CENTER
        setTextColor(if (primary) Color.WHITE else D.TEXT)
        typeface = Typeface.create(Typeface.DEFAULT, if (primary) Typeface.BOLD else Typeface.NORMAL)
        background = D.round(if (primary) D.TEXT else D.SURFACE, dp(9), if (primary) null else D.LINE, dp(1))
        setPadding(dp(12), dp(10), dp(12), dp(10))
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

internal fun LinearLayout.buttonRow(vararg views: View, topGap: Int = 10) {
    addView(LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, context.dp(topGap), 0, 0)
        views.forEachIndexed { i, v ->
            addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) leftMargin = context.dp(8)
            })
        }
    })
}

internal fun Context.divider(): View = View(this).apply {
    setBackgroundColor(D.LINE)
    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
}

internal fun Context.dot(color: Int, sizeDp: Int = 8): View = View(this).apply {
    background = D.round(color, dp(sizeDp / 2 + 1), null, 0)
    layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
}

private val io = Executors.newCachedThreadPool()

internal fun Fragment.runAsync(task: () -> String, done: (String) -> Unit) {
    io.execute {
        val r = try { task() } catch (e: Exception) { "错误：${e.message}" }
        activity?.runOnUiThread { done(r) }
    }
}

internal fun Fragment.copyText(label: String, text: String) {
    try {
        val cb = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cb.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
        android.widget.Toast.makeText(requireContext(), "已复制", android.widget.Toast.LENGTH_SHORT).show()
    } catch (_: Throwable) {}
}
