package com.minillama

import java.io.ByteArrayOutputStream

/**
 * [v12.18.0] 二进制资源 patcher：对编译后的 AXML（AndroidManifest.xml）与
 * ARSC（resources.arsc）做字符串池「整串替换」。
 *
 * 背景（端侧打包链的两个真 bug，均源于壳是预编译资产）：
 *  ① 壳 manifest 里 activity 写的是相对名 `.MainActivity`，解析时以 manifest package 为前缀。
 *     v12.17.1 把 package 等长替换成唯一包名后，activity 被解析成 `com.gen.xxx.MainActivity`，
 *     而壳 dex 里的实际类是 `com.example.webapp.MainActivity` → ClassNotFound → **打开闪退**。
 *  ② 壳 resources.arsc 里 app_name 写死 "Generated App"，应用名从未真正下发 → **名字不对**。
 *
 * 方案：字符串池里的引用全部是「索引」（不是字节偏移），因此按同索引替换内容后
 * 所有节点引用仍然有效；池尺寸变化通过「后续 chunk 整体平移 + 顶层 header size 修复」消化。
 * 只处理 styleCount==0 的池（aapt 对 manifest/简单 ARSC 的产物均满足）；
 * 替换目标按整串精确匹配，未命中即报错——宁可打包失败，不装出损坏/闪退的 APK。
 */
object BinaryResPatcher {

    class PatchException(message: String) : Exception(message)

    data class Result(val bytes: ByteArray, val missed: List<String>) {
        val allHit: Boolean get() = missed.isEmpty()
    }

    private const val POOL_TYPE = 0x0001
    private const val UTF8_FLAG = 0x100
    private const val SORTED_FLAG = 0x2

    /**
     * 对 [bytes]（完整 AXML 或 ARSC 文件）里所有顶层无样式字符串池做整串替换。
     * @param replacements 原「完整字符串」→ 新「完整字符串」
     */
    fun patch(bytes: ByteArray, replacements: Map<String, String>): Result {
        if (replacements.isEmpty()) return Result(bytes.copyOf(), emptyList())

        // 1) 解析顶层 chunk 列表。注意：AXML/ARSC 的第一个 chunk 是文件头，
        //    其 size 字段 = 整个文件大小，子 chunk 从 headerSize 处开始逐个排列
        val headerHSize = readU16(bytes, 2)
        val totalSize = readI32(bytes, 4)
        if (headerHSize < 8 || totalSize != bytes.size)
            throw PatchException("文件头非法（headerSize=$headerHSize size=$totalSize 实际=${bytes.size}）")
        data class Chunk(val offset: Int, val type: Int, val headerSize: Int, val size: Int)
        val chunks = mutableListOf<Chunk>()
        var off = headerHSize
        while (off < totalSize) {
            if (off + 8 > bytes.size) throw PatchException("chunk 头越界 @ $off")
            val type = readU16(bytes, off)
            val hSize = readU16(bytes, off + 2)
            val size = readI32(bytes, off + 4)
            if (size < 8 || off + size > totalSize) throw PatchException("chunk size 非法 @ $off (type=$type size=$size)")
            chunks.add(Chunk(off, type, hSize, size))
            off += size
        }

        // 2) 找到所有可安全重建的字符串池并替换
        val missed = replacements.keys.toMutableSet()
        var anyPoolFound = false
        data class PoolPatch(val offset: Int, val newBytes: ByteArray)
        val poolPatches = mutableListOf<PoolPatch>()

        for (c in chunks) {
            if (c.type != POOL_TYPE) continue
            anyPoolFound = true
            val styleCount = readI32(bytes, c.offset + 12)
            if (styleCount != 0) continue // 带样式池的不能安全重建，保守跳过
            val stringCount = readI32(bytes, c.offset + 8)
            val flags = readI32(bytes, c.offset + 16)
            val stringsStart = readI32(bytes, c.offset + 20)
            val utf8 = flags and UTF8_FLAG != 0
            val base = c.offset + stringsStart

            // 解码全部字符串
            val strings = ArrayList<String>(stringCount)
            for (i in 0 until stringCount) {
                val strOff = readI32(bytes, c.offset + 28 + i * 4)
                strings.add(decodeString(bytes, base + strOff, utf8))
            }

            // 整串替换（同串多处出现会全部替换，索引不变）
            var changed = false
            for (i in strings.indices) {
                val rep = replacements[strings[i]]
                if (rep != null) {
                    strings[i] = rep
                    changed = true
                }
            }
            if (!changed) continue
            // 命中登记：替换后的串出现在池里 → 对应原 key 视为已命中
            for ((k, v) in replacements) if (strings.contains(v)) missed.remove(k)

            poolPatches.add(PoolPatch(c.offset, encodePool(strings, utf8, flags)))
        }

        if (!anyPoolFound) throw PatchException("未找到字符串池（不是有效的 AXML/ARSC）")

        // 3) 重组文件：文件头 + 逐子 chunk（池用新字节），回填文件头的 size 字段
        val out = ByteArrayOutputStream(bytes.size + 128)
        out.write(bytes, 0, headerHSize)
        for (c in chunks) {
            val patch = poolPatches.firstOrNull { it.offset == c.offset }
            if (patch == null) {
                out.write(bytes, c.offset, c.size)
            } else {
                out.write(patch.newBytes)
            }
        }
        val result = out.toByteArray()
        // 文件头（AXML=RES_XML / ARSC=RES_TABLE）的 size 字段 = 文件总大小
        writeI32(result, 4, result.size)
        return Result(result, missed.toList())
    }

    // ---------- 结构自检 ----------

    /**
     * [v12.18.6] 校验一份 AXML/ARSC 的字符串池结构是否自洽（仅保证能被 aapt/
     * PackageParser 正常解析的部分：chunk 遍历、长度字段、0 终止符）。
     *
     * 为什么需要：字符串池编码一旦写错，端侧打包是"成功"的，用户直到点安装才看到
     * 「解析软件包时出现问题（33）packageInfo is null」，完全无从排查。这里在打包
     * 链路上立刻拦下，错误信息直接指向池与索引。
     */
    fun validate(bytes: ByteArray) {
        val headerHSize = readU16(bytes, 2)
        val totalSize = readI32(bytes, 4)
        if (headerHSize < 8 || totalSize != bytes.size)
            throw PatchException("文件头非法（headerSize=$headerHSize size=$totalSize 实际=${bytes.size}）")
        var off = headerHSize
        var guard = 0
        while (off < totalSize) {
            if (guard++ > 4096) throw PatchException("chunk 数量异常")
            if (off + 8 > bytes.size) throw PatchException("chunk 头越界 @ $off")
            val type = readU16(bytes, off)
            val size = readI32(bytes, off + 4)
            if (size < 8 || off + size > totalSize) throw PatchException("chunk size 非法 @ $off")
            if (type == POOL_TYPE) validatePool(bytes, off, size)
            off += size
        }
        if (off != totalSize) throw PatchException("chunk 未精确排到文件尾（$off != $totalSize）")
    }

    private fun validatePool(bytes: ByteArray, off: Int, size: Int) {
        val styleCount = readI32(bytes, off + 12)
        if (styleCount != 0) return // 带样式池不做结构推断
        val count = readI32(bytes, off + 8)
        val flags = readI32(bytes, off + 16)
        val utf8 = flags and UTF8_FLAG != 0
        val base = off + readI32(bytes, off + 20)
        val dataEnd = off + size
        for (i in 0 until count) {
            var p = base + readI32(bytes, off + 28 + i * 4)
            if (p < base || p >= dataEnd) throw PatchException("字符串偏移越界 idx=$i @ $p")
            if (utf8) {
                val (u16Len, p1) = readVarLen8(bytes, p)
                val (byteLen, p2) = readVarLen8(bytes, p1)
                if (p2 + byteLen >= dataEnd) throw PatchException("字符串越界 idx=$i")
                if (bytes[p2 + byteLen].toInt() != 0) throw PatchException("UTF-8 串缺少 0 终止符 idx=$i")
                val s = String(bytes, p2, byteLen, Charsets.UTF_8)
                if (s.length != u16Len)
                    throw PatchException("UTF-8 串长度字段自相矛盾 idx=$i（u16=$u16Len 实际=${s.length}）")
            } else {
                var n = readU16(bytes, p); p += 2
                if (n and 0x8000 != 0) { n = ((n and 0x7FFF) shl 16) or readU16(bytes, p); p += 2 }
                if (p + n * 2 + 2 > dataEnd) throw PatchException("UTF-16 串越界 idx=$i")
                if (readU16(bytes, p + n * 2) != 0) throw PatchException("UTF-16 串缺少 0 终止符 idx=$i")
            }
        }
    }

    /** 读 UTF-8 池的变长长度字段（1 或 2 字节），返回 (值, 下一位置) */
    private fun readVarLen8(b: ByteArray, pos: Int): Pair<Int, Int> {
        var v = b[pos].toInt() and 0xFF
        var p = pos + 1
        if (v and 0x80 != 0) {
            v = ((v and 0x7F) shl 8) or (b[p].toInt() and 0xFF)
            p++
        }
        return v to p
    }

    // ---------- 字符串池编解码 ----------

    private fun decodeString(data: ByteArray, pos: Int, utf8: Boolean): String {
        var p = pos
        return if (utf8) {
            // [v12.18.6] 关键修正：AOSP 的 UTF-8 串布局是
            //   [u16 长度（UTF-16 code unit 数）][UTF-8 字节长度][字节][0x00]
            // 长度字段在前、字节数在后——旧实现写反，导致「中文应用名」被读成
            // u16Len=9/byteLen=3，aapt 解析报 "string #0 is not null-terminated"，
            // 安装器 packageInfo 返回 null（解析软件包出现问题 33）。
            // ASCII 名两个值相等（如 13/13）所以一直没暴露。
            var u16Len = data[p].toInt() and 0xFF; p++
            if (u16Len and 0x80 != 0) { u16Len = ((u16Len and 0x7F) shl 8) or (data[p].toInt() and 0xFF); p++ }
            var byteLen = data[p].toInt() and 0xFF; p++
            if (byteLen and 0x80 != 0) { byteLen = ((byteLen and 0x7F) shl 8) or (data[p].toInt() and 0xFF); p++ }
            String(data, p, byteLen, Charsets.UTF_8)
        } else {
            var u16Len = readU16(data, p); p += 2
            if (u16Len and 0x8000 != 0) { u16Len = ((u16Len and 0x7FFF) shl 16) or readU16(data, p); p += 2 }
            val sb = StringBuilder(u16Len)
            for (i in 0 until u16Len) sb.append(readU16(data, p + i * 2).toChar())
            sb.toString()
        }
    }

    private fun encodePool(strings: List<String>, utf8: Boolean, origFlags: Int): ByteArray {
        val out = ByteArrayOutputStream()
        // header: type(2) headerSize(2) size(4) stringCount(4) styleCount(4) flags(4) stringsStart(4) stylesStart(4) = 28
        val offsets = IntArray(strings.size)
        val dataOut = ByteArrayOutputStream()
        var cur = 0
        for (s in strings) {
            offsets[cur] = dataOut.size()
            if (utf8) {
                val b = s.toByteArray(Charsets.UTF_8)
                // [v12.18.6] 顺序必须是 u16Len → byteLen（AOSP ResourceTypes.h 规定），
                // 写反会让非 ASCII 串被解析成错误长度。
                writeLen8(dataOut, s.length)    // u16Len（UTF-16 code unit 数）
                writeLen8(dataOut, b.size)      // byteLen（UTF-8 字节数）
                dataOut.write(b)
                dataOut.write(0)                // 终止符
            } else {
                writeLen16(dataOut, s.length)
                for (ch in s) {
                    val v = ch.code
                    dataOut.write(v and 0xFF)
                    dataOut.write((v shr 8) and 0xFF)
                }
                dataOut.write(0); dataOut.write(0)
            }
            cur++
        }
        // [v12.18.6] aapt 是「串间不对齐，整个数据区末尾补齐到 4 字节」。
        // 旧实现逐串对齐，虽然偏移表仍然自洽，但与 aapt 产物不一致，
        // 部分解析器（用 strlen 定位的实现）会因串间空字节产生歧义。
        while (dataOut.size() % 4 != 0) dataOut.write(0)

        val stringsStart = 28 + offsets.size * 4
        val dataSize = dataOut.size()
        val chunkSize = stringsStart + dataSize

        out.write(0x01); out.write(0x00)          // type = RES_STRING_POOL_TYPE
        out.write(28); out.write(0x00)            // headerSize = 28
        writeI32(out, chunkSize)
        writeI32(out, strings.size)
        writeI32(out, 0)                          // styleCount
        // [v12.18.6] 保留原 flags（含 SORTED_FLAG）：只做同索引替换、不重排，顺序语义未变。
        // 旧实现清掉 SORTED_FLAG 属于无谓改动，保持与原池一致更稳。
        writeI32(out, origFlags)
        writeI32(out, stringsStart)
        writeI32(out, 0)                          // stylesStart
        for (o in offsets) writeI32(out, o)
        out.write(dataOut.toByteArray())
        return out.toByteArray()
    }

    private fun writeLen8(out: ByteArrayOutputStream, len: Int) {
        if (len < 0x80) out.write(len)
        else { out.write(0x80 or (len shr 8)); out.write(len and 0xFF) }
    }

    private fun writeLen16(out: ByteArrayOutputStream, len: Int) {
        if (len < 0x8000) { out.write(len and 0xFF); out.write((len shr 8) and 0xFF) }
        else {
            val hi = 0x8000 or (len shr 16)
            out.write(hi and 0xFF); out.write((hi shr 8) and 0xFF)
            out.write(len and 0xFF); out.write((len shr 8) and 0xFF)
        }
    }

    private fun readU16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun readI32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
        ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun writeI32(out: ByteArrayOutputStream, v: Int) {
        out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
        out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
    }

    private fun writeI32(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte(); b[off + 1] = ((v shr 8) and 0xFF).toByte()
        b[off + 2] = ((v shr 16) and 0xFF).toByte(); b[off + 3] = ((v shr 24) and 0xFF).toByte()
    }
}
