package com.minillama

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * [v15.0.5] App ⇄ Termux 的「公共目录中转桥」——彻底绕开 Android 11+ 的 Android/data 隔离。
 *
 * 背景（真机反复失败的根因）：
 *   App 把工程和 build_apk.sh 写在自己的外部私有目录 /sdcard/Android/data/<pkg>/files。
 *   Android 11+ 规定这是 App 专属目录，Termux 作为另一个 App 无权读取（即使有存储权限）；
 *   于是 Termux 连脚本文件都打不开 → 脚本从未执行 → build_log.txt 从未生成 → App 轮询超时
 *   「超过 2 分钟没有日志」。之前加 RUN_COMMAND 权限、悬浮窗权限都没解决，因为病根在文件通道。
 *
 * 方案：
 *   公共目录 /sdcard/Download/MiniLlamaBuild 是双方都能访问的共享区。
 *   - App 侧用 MediaStore.Downloads 在该目录创建/覆盖文件（App 是 owner，读写都无需额外权限），
 *     把工程打包成 project.zip 写进去，并预建空的 build_log.txt / app-debug.apk 占位。
 *   - Termux 侧用 shell 路径 /sdcard/Download/MiniLlamaBuild 读取 project.zip、解压、编译，
 *     再把日志与 APK 覆盖写回同一目录。
 *   - App 读回自己创建的 Uri（owner 是自己）即可拿到 Termux 写的最新内容。
 *
 * 注意：targetSdk 34 下不能再用 File API 直接写公共 Download，必须走 MediaStore。
 */
object PublicDownload {

    /** MediaStore 的相对路径（不含卷与 /sdcard 前缀） */
    const val REL_DIR = "Download/MiniLlamaBuild"

    /** Termux shell 侧的绝对路径（/sdcard 是 /storage/emulated/0 的别名） */
    const val FS_DIR = "/sdcard/Download/MiniLlamaBuild"

    const val ZIP_NAME = "project.zip"
    const val APK_NAME = "app-debug.apk"
    const val LOG_NAME = "build_log.txt"

    /** Termux 侧拼接路径（纯函数，便于单测） */
    fun fsPath(name: String): String = "$FS_DIR/$name"

    /**
     * [v15.0.29] APK 回传双保险之一：公共目录里 APK 的 MediaStore Uri。
     * 只要 Termux 的 cp 成功写入，这个 Uri 始终指向公共目录的真实文件；
     * 系统安装器用 content Uri 直接读它，绕开「App 读回 60MB 到私有目录」这条易失败的链路。
     * 仍找不到时返回 null（由 UI 走「打开文件夹」保底）。
     */
    fun apkContentUri(ctx: Context, name: String = APK_NAME): Uri? = findUri(ctx, name)

    /**
     * [v15.0.29] APK 回传双保险之二：打开 APK 所在的公共文件夹。
     * 用 ACTION_OPEN_DOCUMENT 并带上初始目录 Uri，让用户直接在文件管理器里定位到 APK。
     * DocumentsUI 的目录 Uri 格式：content://com.android.externalstorage.documents/document/primary%3A<相对路径>
     * 纯函数拼 Uri，便于单测断言。
     */
    fun folderDocumentUri(relativeDir: String = REL_DIR): Uri =
        Uri.parse("content://com.android.externalstorage.documents/document/primary%3A" +
            relativeDir.replace("/", "%2F"))

    /** 打开 APK 文件夹的 Intent（ACTION_OPEN_DOCUMENT + 初始目录 + 可打开类型） */
    fun openFolderIntent(relativeDir: String = REL_DIR): android.content.Intent =
        android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                folderDocumentUri(relativeDir)
            )
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    private fun mimeOf(name: String): String = when {
        name.endsWith(".zip") -> "application/zip"
        name.endsWith(".apk") -> "application/vnd.android.package-archive"
        name.endsWith(".txt") -> "text/plain"
        else -> "application/octet-stream"
    }

    private fun collection(): Uri =
        MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    /** 查询公共目录里同名文件的 Uri（含已存在的情况） */
    fun findUri(ctx: Context, name: String): Uri? = try {
        val projection = arrayOf(MediaStore.Downloads._ID)
        val selection = "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH}=?"
        ctx.contentResolver.query(
            collection(), projection, selection, arrayOf(name, "$REL_DIR/"), null
        )?.use { c ->
            if (c.moveToFirst()) {
                val id = c.getLong(c.getColumnIndexOrThrow(MediaStore.Downloads._ID))
                Uri.withAppendedPath(collection(), id.toString())
            } else null
        }
    } catch (_: Exception) {
        null
    }

    /**
     * 在公共 Download 创建或覆盖一个文件。App 作为 owner 可随时读回。
     * @return 文件 content Uri；失败返回 null
     */
    fun writeFile(ctx: Context, name: String, bytes: ByteArray): Uri? {
        val resolver = ctx.contentResolver
        val uri = findUri(ctx, name) ?: try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mimeOf(name))
                put(MediaStore.Downloads.RELATIVE_PATH, REL_DIR)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
            }
            resolver.insert(collection(), values) ?: return null
        } catch (_: Exception) {
            return null
        }
        return try {
            resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
                ?: return null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
            uri
        } catch (_: Exception) {
            null
        }
    }

    /** 创建空占位文件（供 Termux 覆盖写） */
    fun ensurePlaceholder(ctx: Context, name: String): Uri? {
        if (findUri(ctx, name) != null) return findUri(ctx, name)
        return writeFile(ctx, name, ByteArray(0))
    }

    /**
     * 读取公共目录文件内容 / 文本（App 是 owner，无需额外权限）。
     * [v15.0.17] 关键修复：Termux 用 cp 从文件系统覆盖 App 通过 MediaStore 创建的占位文件后，
     * MediaStore 可能仍缓存旧的 0 字节内容，导致 openInputStream 读回空占位、APK 永远"正在回传"。
     * 读前先 notifyChange 触发重新索引；若首读为空，短暂等待后再读一次（覆盖异步刷新窗口）。
     */
    fun readBytes(ctx: Context, name: String): ByteArray? = try {
        val uri = findUri(ctx, name) ?: return null
        ctx.contentResolver.notifyChange(uri, null)
        var result: ByteArray? = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        // [v15.0.24] 用有限次数重试 + 短 sleep 退避替代 Thread.yield 忙等：yield 不保证
        // MediaStore 刷新完成；最多重试 3 次、每次 30ms（总计 <100ms），主线程调用也不会 ANR。
        var attempt = 0
        while ((result == null || result.isEmpty()) && attempt < 3) {
            attempt++
            Thread.sleep(30)
            ctx.contentResolver.notifyChange(uri, null)
            result = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }
        result
    } catch (_: Exception) {
        null
    }

    fun readText(ctx: Context, name: String): String =
        readBytes(ctx, name)?.toString(Charsets.UTF_8) ?: ""

    /**
     * [v15.0.29] 只查 APK 的 MediaStore 元数据大小（_size），不读文件内容。
     * 这是回传修复的核心：60MB 大文件用 openInputStream 读回内存极易超时/读到 0 字节占位，
     * 但 query 元数据是毫秒级。Termux 脚本 cp 完 APK 后会发媒体扫描广播刷新 _size，
     * 这里查到 >1024 即证明 APK 已就位，可直接用 [apkContentUri] 拉起安装器。
     */
    fun apkSize(ctx: Context, name: String = APK_NAME): Long = try {
        val uri = findUri(ctx, name) ?: return 0L
        ctx.contentResolver.query(
            uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null
        )?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                if (idx >= 0) c.getLong(idx) else 0L
            } else 0L
        } ?: 0L
    } catch (_: Exception) {
        0L
    }

    /** 清空某个文件（编译前重置占位，避免旧产物误判） */
    fun clear(ctx: Context, name: String) {
        writeFile(ctx, name, ByteArray(0))
    }

    /** 把工程目录打包成 ZIP 字节数组（供写入公共目录） */
    fun zipDir(dir: File): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            if (dir.exists()) {
                val base = dir.absolutePath
                dir.walkTopDown().filter { it.isFile }.forEach { f ->
                    val entryName = f.absolutePath.removePrefix(base).trimStart('/')
                    // [v15.0.11] 排除上一次编译残留的 build/ 中间产物：
                    // 旧目录里的 build/intermediates/.../values.xml 会被一起打进 ZIP，
                    // 解压到 Termux 后污染增量编译（真实报错 values.xml No such file or directory）。
                    if (entryName.contains("/build/") || entryName.startsWith("build/")) {
                        return@forEach
                    }
                    zos.putNextEntry(ZipEntry(entryName))
                    f.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
        }
        return out.toByteArray()
    }
}
