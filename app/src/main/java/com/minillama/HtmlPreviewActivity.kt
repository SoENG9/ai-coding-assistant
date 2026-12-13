package com.minillama

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import android.widget.Toast

/**
 * [v11.0] iappyxOS 兼容 HTML 预览页。
 *
 * 把对话里生成的单文件 HTML 放进 WebView 运行，注入 [IappyxSpec.BRIDGE_SHIM] 把
 * window.iappyx 桥接垫片接上 [IappyxJsBridge]，让符合 iappyxOS 规范的 HTML 可离线预览。
 * 顶部一个返回条，不引入额外依赖。
 */
class HtmlPreviewActivity : Activity(), IappyxPreviewBridgeHost {

    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(0x1E, 0x1E, 0x1E)

        val html = intent.getStringExtra(EXTRA_HTML) ?: ""

        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(0x1E, 0x1E, 0x1E))
        }

        // 顶部返回条
        val bar = TextView(this).apply {
            text = "‹ 返回    HTML 预览"
            setTextSize(15f)
            setTextColor(Color.rgb(0xEA, 0xEA, 0xEA))
            setBackgroundColor(Color.rgb(0x2A, 0x2A, 0x2A))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 28, 24, 28)
            setOnClickListener { finish() }
        }
        root.addView(bar, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

        webView = WebView(this).apply {
            setBackgroundColor(Color.rgb(0x0D, 0x0D, 0x1A))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.textZoom = 100
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true
            }
        }
        root.addView(webView, android.widget.LinearLayout.LayoutParams(MATCH, 0, 1f))
        setContentView(root)

        IappyxPreviewHost.current = this
        webView.addJavascriptInterface(
            IappyxJsBridge(this) { msg -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() },
            "AndroidBridge"
        )

        // 先注入 bridge shim 作为 window 对象，再加载 HTML 主体：
        // 用 data: URL 拼接，保证 shim 在 HTML 脚本执行前就绪。
        val page = wrapWithBridge(html)
        webView.loadDataWithBaseURL("file:///android_asset/", page, "text/html", "UTF-8", null)
    }

    /** 把 bridge shim 注入到 HTML 的 <head> 最前面，保证 onReady 里能拿到 iappyx */
    private fun wrapWithBridge(html: String): String {
        val shim = "<script>${IappyxSpec.BRIDGE_SHIM}</script>"
        val headTag = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(html)
        return if (headTag != null) {
            html.substring(0, headTag.range.last + 1) + shim + html.substring(headTag.range.last + 1)
        } else {
            shim + html
        }
    }

    override fun evalCallback(id: String, json: String) {
        // [v12.17.7] 用 JSONObject.quote 生成合法 JS 字符串字面量（完整转义 \\ \" \n \r \t 及控制符），
        // 替代只处理 \\ ' \n 的手工拼接，杜绝内容里出现引号/换行导致的注入或回调失效。
        val literal = org.json.JSONObject.quote(json)
        webView.evaluateJavascript("window.__iappyxFireCb && window.__iappyxFireCb('$id',$literal);", null)
    }

    override fun onDestroy() {
        // [v15.0.24] 仅当宿主仍指向本实例时才清空，防止旧 Activity 销毁时误清新实例的弱引用宿主
        if (IappyxPreviewHost.current === this) IappyxPreviewHost.current = null
        webView.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_HTML = "extra_html"
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    }
}
