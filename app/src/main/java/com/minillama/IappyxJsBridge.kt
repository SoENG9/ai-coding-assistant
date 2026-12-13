package com.minillama

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.webkit.JavascriptInterface
import org.json.JSONObject

/**
 * [v11.0] iappyxOS 兼容 JS 桥接（预览版）。
 *
 * 暴露 window.AndroidBridge 给 WebView，配合 [IappyxSpec.BRIDGE_SHIM] 包装成 window.iappyx。
 * 只实现本地可离线运行的常用能力（存储/剪贴板/提示/振动/分享/设备信息），
 * 摄像头、定位、联网需要真机权限，这里给出安全降级（返回 ok:false + 原因），不崩溃。
 *
 * 注意：所有 @JavascriptInterface 方法运行在 WebView 的 JavaBridge 线程，
 * 涉及 UI 的操作（Toast）必须 post 到主线程。
 */
class IappyxJsBridge(
    private val context: Context,
    private val onToast: ((String) -> Unit)? = null
) {
    private val prefs = context.getSharedPreferences("iappyx_html_store", Context.MODE_PRIVATE)
    private val filesDir = java.io.File(context.filesDir, "iappyx_files").apply { mkdirs() }

    private fun ui(action: () -> Unit) {
        android.os.Handler(android.os.Looper.getMainLooper()).post(action)
    }

    private fun notify(id: String, ok: Boolean, extra: Map<String, Any?> = emptyMap()) {
        val json = JSONObject().apply {
            put("ok", ok)
            if (!ok) put("error", extra["error"] ?: "unavailable")
            extra.forEach { (k, v) -> if (k != "error") put(k, v) }
        }.toString()
        ui {
            // 通过 evaluateJavascript 触发 JS 回调
            IappyxPreviewHost.current?.evalCallback(id, json)
        }
    }

    // ---- 同步 KV 存储 ----
    @JavascriptInterface
    fun save(key: String, value: String) { prefs.edit().putString(key, value).apply() }

    @JavascriptInterface
    fun load(key: String): String? = prefs.getString(key, null)

    @JavascriptInterface
    fun remove(key: String) { prefs.edit().remove(key).apply() }

    // ---- 文件存储 ----
    // [v15.0.24] 安全：JS 传入的文件名先净化，拒绝 .. 穿越、绝对路径、反斜杠与空字符，
    // 仅允许简单文件名或一层子目录，并以 canonicalPath 校验最终路径仍落在 filesDir 内。
    private fun safeFile(name: String): java.io.File? {
        if (name.isBlank() || name.length > 255) return null
        if (name.contains("..") || name.startsWith("/") || name.contains("\\") || name.contains('\u0000')) return null
        val parts = name.split("/")
        if (parts.size > 2 || parts.any { it.isBlank() }) return null
        val root = filesDir.canonicalPath
        val target = java.io.File(filesDir, name).canonicalPath
        // [v15.0.24] 用 canonicalPath.startsWith(root + 分隔符) 防止 iappyx_files_evil 这类前缀兄弟目录绕过
        if (!target.startsWith(root + java.io.File.separator)) return null
        return java.io.File(target)
    }

    @JavascriptInterface
    fun saveFile(name: String, content: String): Boolean = try {
        val target = safeFile(name) ?: return false
        target.parentFile?.mkdirs()
        target.writeText(content)
        true
    } catch (_: Exception) { false }

    @JavascriptInterface
    fun loadFile(name: String): String? = try {
        safeFile(name)?.takeIf { it.exists() }?.readText()
    } catch (_: Exception) { null }

    @JavascriptInterface
    fun deleteFile(name: String): Boolean = try {
        safeFile(name)?.delete() ?: false
    } catch (_: Exception) { false }

    @JavascriptInterface
    fun listFiles(): String = org.json.JSONArray().apply {
        filesDir.listFiles()?.filter { it.isFile }?.forEach { put(it.name) }
    }.toString()

    @JavascriptInterface
    fun clearFiles() { filesDir.listFiles()?.forEach { it.delete() } }

    // ---- 剪贴板 ----
    @JavascriptInterface
    fun clipboardWrite(text: String) {
        ui {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("iappyx", text))
        }
    }

    @JavascriptInterface
    fun clipboardRead(): String = try {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
    } catch (_: Exception) { "" }

    // ---- 提示 / 振动 / 分享 ----
    @JavascriptInterface
    fun toast(text: String) { ui { onToast?.invoke(text) } }

    @JavascriptInterface
    fun vibrate(ms: Long) {
        val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(ms)
        }
    }

    @JavascriptInterface
    fun share(text: String) {
        ui {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try { context.startActivity(Intent.createChooser(intent, "分享").apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }) }
            catch (_: Exception) {}
        }
    }

    // ---- 设备信息 ----
    @JavascriptInterface
    fun deviceInfo(): String = JSONObject().apply {
        put("platform", "Android")
        put("model", Build.MODEL)
        put("brand", Build.BRAND)
        put("version", Build.VERSION.RELEASE)
        put("sdk", Build.VERSION.SDK_INT)
        put("iappyxCompatible", true)
    }.toString()

    // ---- 异步能力（降级实现，返回 ok:false 不崩溃）----
    @JavascriptInterface
    fun cameraTakePhoto(id: String) {
        // 预览页无相机授权，交给真实 iappyxOS 容器处理
        notify(id, false, mapOf("error" to "preview_no_camera", "hint" to "相机能力请在 iappyxOS 容器中运行生成的 APK"))
    }

    @JavascriptInterface
    fun locationGetPosition(id: String) {
        notify(id, false, mapOf("error" to "preview_no_location", "hint" to "定位能力请在 iappyxOS 容器中运行生成的 APK"))
    }

    @JavascriptInterface
    fun httpRequest(json: String, id: String) {
        notify(id, false, mapOf("error" to "preview_no_http", "hint" to "联网能力请在 iappyxOS 容器中运行生成的 APK"))
    }

    @JavascriptInterface
    fun notify(title: String, body: String) {
        ui { onToast?.invoke("$title：$body") }
    }
}

/** WebView 预览宿主：供 Bridge 回调 JS（当前仅一个实例） */
object IappyxPreviewHost {
    // [v15.0.24] 改为弱引用持有宿主，避免全局强引用在生命周期错配时泄漏 Activity；
    // getter 解引用，现有 current?.evalCallback(...) 调用点无需改动。
    private var hostRef: java.lang.ref.WeakReference<IappyxPreviewBridgeHost>? = null
    var current: IappyxPreviewBridgeHost?
        get() = hostRef?.get()
        set(value) { hostRef = value?.let { java.lang.ref.WeakReference(it) } }
}

/** 预览宿主能力接口：让 Bridge 能往 WebView 注入 JS 回调 */
interface IappyxPreviewBridgeHost {
    fun evalCallback(id: String, json: String)
}
