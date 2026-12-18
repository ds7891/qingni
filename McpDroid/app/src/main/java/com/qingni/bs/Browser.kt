package com.qingni.bs

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 网页能力（仅作为 MCP 工具供外部 AI 客户端调用，App 内不提供浏览器界面）。
 * - fetch：纯 HTTP 抓取并转纯文本
 * - open：无头 WebView 渲染 JS 页面，取标题/正文，可选保存截图
 */
object Browser {

    data class PageResult(
        val ok: Boolean,
        val url: String,
        val title: String,
        val text: String,
        val screenshot: String? = null,
        val error: String = ""
    )

    private fun normalize(url: String): String =
        if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"

    /** 纯 HTTP 抓取（快、稳定） */
    fun fetch(url: String, maxChars: Int = 20000): String {
        val conn = try {
            URL(normalize(url)).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            return "抓取失败：${e.message}"
        }
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) QingniMCP")
        conn.setRequestProperty("Accept", "text/html,application/json,text/plain,*/*")
        return try {
            val code = conn.responseCode
            if (code !in 200..399) {
                val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                "HTTP $code\n${err.take(1500)}"
            } else {
                val ctype = conn.contentType ?: ""
                val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val text = if (ctype.contains("html")) htmlToText(raw) else raw
                text.trim().take(maxChars)
            }
        } catch (e: Exception) {
            "抓取失败：${e.message}"
        } finally {
            try { conn.disconnect() } catch (_: Exception) {}
        }
    }

    private fun htmlToText(html: String): String {
        var s = html
        s = s.replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
        s = s.replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
        s = s.replace(Regex("(?is)<noscript[^>]*>.*?</noscript>"), " ")
        s = s.replace(Regex("(?is)<br\\s*/?>"), "\n")
        s = s.replace(Regex("(?is)</(p|div|li|h[1-6]|tr|section|article)>"), "\n")
        s = s.replace(Regex("(?is)<[^>]+>"), " ")
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
        s = s.replace(Regex("[ \\t\\x0B\\f\\r]+"), " ")
        s = s.replace(Regex("\\n\\s*\\n+"), "\n\n")
        return s.trim()
    }

    /** 无头 WebView 打开页面：支持 JS 渲染、取标题与正文、可选截图 */
    fun open(url: String, screenshotPath: String? = null, timeoutMs: Long = 30000): PageResult {
        val target = normalize(url)
        val latch = CountDownLatch(1)
        var result = PageResult(false, target, "", "", null, "打开超时")
        val main = Handler(Looper.getMainLooper())
        var view: WebView? = null

        main.post {
            try {
                val ctx = App.ctx
                val wv = WebView(ctx)
                view = wv
                wv.settings.javaScriptEnabled = true
                wv.settings.domStorageEnabled = true
                wv.settings.useWideViewPort = true
                wv.settings.loadWithOverviewMode = true
                wv.webViewClient = object : WebViewClient() {
                    private var done = false

                    override fun onPageFinished(v: WebView?, u: String?) {
                        if (done) return
                        done = true
                        main.postDelayed({
                            try {
                                val shot = if (!screenshotPath.isNullOrBlank()) capture(v, screenshotPath) else null
                                v?.evaluateJavascript(
                                    "JSON.stringify({t:document.title,u:location.href,x:(document.body?document.body.innerText:'')})"
                                ) { js ->
                                    try {
                                        val decoded = parseJsString(js)
                                        val obj = JSONObject(decoded)
                                        result = PageResult(
                                            true,
                                            obj.optString("u", target),
                                            obj.optString("t", ""),
                                            obj.optString("x", "").take(60000),
                                            shot
                                        )
                                    } catch (e: Exception) {
                                        result = PageResult(true, target, "", "", shot, "")
                                    }
                                    latch.countDown()
                                }
                            } catch (e: Exception) {
                                result = PageResult(false, target, "", "", null, e.message ?: "解析失败")
                                latch.countDown()
                            }
                        }, 400)
                    }

                    override fun onReceivedError(
                        v: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        if (request?.isForMainFrame == true) {
                            result = PageResult(false, target, "", "", null, "加载失败：${error?.description}")
                            latch.countDown()
                        }
                    }
                }
                wv.loadUrl(target)
            } catch (e: Exception) {
                result = PageResult(false, target, "", "", null, "WebView 不可用：${e.message}")
                latch.countDown()
            }
        }

        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        main.post {
            try {
                view?.stopLoading()
                view?.destroy()
            } catch (_: Throwable) {}
        }
        return result
    }

    private fun parseJsString(js: String?): String {
        if (js.isNullOrBlank() || js == "null") return "{}"
        return try {
            JSONObject("{\"v\":" + js + "}").getString("v")
        } catch (e: Exception) {
            js
        }
    }

    private fun capture(view: WebView?, path: String): String? {
        if (view == null) return null
        return try {
            val w = 1080
            val h = 1920
            view.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST)
            )
            val lh = if (view.measuredHeight > 0) view.measuredHeight else h
            view.layout(0, 0, w, lh)
            val bmp = Bitmap.createBitmap(w, lh, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            val f = File(path)
            f.parentFile?.mkdirs()
            FileOutputStream(f).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
            bmp.recycle()
            f.absolutePath
        } catch (e: Exception) {
            null
        }
    }
}
