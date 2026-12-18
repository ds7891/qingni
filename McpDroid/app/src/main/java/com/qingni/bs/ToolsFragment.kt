package com.qingni.bs

import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment

/** 工具页：列出全部对外暴露的 MCP 工具与参数（只读，由外部客户端调用）。 */
class ToolsFragment : Fragment() {

    private lateinit var listBox: LinearLayout
    private lateinit var countLabel: TextView

    override fun onCreateView(inflater: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        val ctx = requireContext()
        val tools = McpServer.listTools()
        return ctx.page {
            pageHeader("工具", "共 ${tools.length()} 个 · 通过 MCP 协议由外部客户端调用")
            card {
                countLabel = TextView(ctx).apply {
                    text = "全部工具"
                    textSize = 12.5f; setTextColor(D.TEXT); typeface = Typeface.DEFAULT_BOLD
                }
                addView(countLabel)
                val search = ctx.input("搜索工具名或说明")
                addView(search)
                listBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                addView(listBox)
                render(tools, "")

                search.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        render(tools, s?.toString()?.trim() ?: "")
                    }
                })
            }
        }
    }

    private fun render(tools: org.json.JSONArray, query: String) {
        val ctx = context ?: return
        listBox.removeAllViews()
        var shown = 0
        for (i in 0 until tools.length()) {
            val t = tools.optJSONObject(i) ?: continue
            val name = t.optString("name")
            val desc = t.optString("description")
            if (query.isNotEmpty() && !name.contains(query, true) && !desc.contains(query, true)) continue

            if (shown > 0) listBox.addView(ctx.divider())
            shown++

            val schema = t.optJSONObject("inputSchema")
            val props = schema?.optJSONObject("properties")
            val required = mutableSetOf<String>()
            schema?.optJSONArray("required")?.let { arr ->
                for (j in 0 until arr.length()) required.add(arr.optString(j))
            }
            val paramLine = if (props == null || props.length() == 0) {
                "无参数"
            } else {
                props.keys().asSequence().joinToString("  ") { k ->
                    val type = props.optJSONObject(k)?.optString("type") ?: "any"
                    if (k in required) "$k:$type*" else "$k:$type"
                } + "    (* 必填)"
            }

            listBox.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, ctx.dp(11), 0, ctx.dp(11))
                addView(TextView(ctx).apply {
                    text = name
                    textSize = 13.5f; setTextColor(D.TEXT); typeface = Typeface.MONOSPACE
                })
                addView(TextView(ctx).apply {
                    text = desc
                    textSize = 12f; setTextColor(D.MUTED)
                    setPadding(0, ctx.dp(4), 0, 0)
                })
                addView(TextView(ctx).apply {
                    text = paramLine
                    textSize = 11f; setTextColor(D.SUBTLE); typeface = Typeface.MONOSPACE
                    setPadding(0, ctx.dp(5), 0, 0)
                })
            })
        }
        countLabel.text = if (query.isEmpty()) "全部工具 (${tools.length()})" else "匹配 $shown / ${tools.length()}"
    }
}
