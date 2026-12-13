package com.minillama

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * [v12.18.0] BinaryResPatcher 单测——直接用真实壳资产（src/main/assets/shell/）验证：
 * patch 后的 AXML/ARSC 字符串池可重新解析、包名/activity 全名/应用名均已替换、
 * chunk 尺寸自洽。这是「打开闪退 + 名字不对」两个 bug 的回归防线。
 */
class BinaryResPatcherTest {

    private fun shellResApk(): ByteArray =
        java.io.File("src/main/assets/shell/shell-res.apk").readBytes()

    private fun entryFrom(zipBytes: ByteArray, name: String): ByteArray {
        ZipInputStream(zipBytes.inputStream()).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                if (e.name == name) return zis.readBytes()
                e = zis.nextEntry
            }
        }
        throw AssertionError("条目缺失：$name")
    }

    /** 测试用字符串池解析器（独立实现，与被测代码交叉验证） */
    private fun parsePoolStrings(data: ByteArray): List<String> {
        val hs = readU16(data, 2)
        var off = hs
        val topChunks = mutableListOf<Int>()
        while (off < data.size) {
            topChunks.add(off)
            val size = readI32(data, off + 4)
            off += size
        }
        val out = mutableListOf<String>()
        for (co in topChunks) {
            if (readU16(data, co) != 0x0001) continue
            val count = readI32(data, co + 8)
            val styleCount = readI32(data, co + 12)
            val flags = readI32(data, co + 16)
            if (styleCount != 0) continue
            val stringsStart = readI32(data, co + 20)
            val utf8 = flags and 0x100 != 0
            val base = co + stringsStart
            for (i in 0 until count) {
                val o = readI32(data, co + 28 + i * 4)
                var p = base + o
                if (utf8) {
                    // [v12.18.6] AOSP 布局：u16Len 在前、byteLen 在后。
                    // 旧版测试解析器与实现犯了同一个错（两值读反），所以「中文应用名
                    // 把 arsc 写坏」的单测一直是绿的——这正是线上装不上的漏网原因。
                    var u16Len = data[p].toInt() and 0xFF; p++
                    if (u16Len and 0x80 != 0) { u16Len = ((u16Len and 0x7F) shl 8) or (data[p].toInt() and 0xFF); p++ }
                    var byteLen = data[p].toInt() and 0xFF; p++
                    if (byteLen and 0x80 != 0) { byteLen = ((byteLen and 0x7F) shl 8) or (data[p].toInt() and 0xFF); p++ }
                    val s = String(data, p, byteLen, Charsets.UTF_8)
                    // 结构自洽校验：两个长度字段必须互相吻合，且串尾必须是 0。
                    // 任何一项不成立，aapt/PackageParser 都会判定池损坏。
                    assertEquals("UTF-8 串 u16Len 与内容不符 @idx=$i", s.length, u16Len)
                    assertEquals("UTF-8 串缺少 0 终止符 @idx=$i", 0, data[p + byteLen].toInt())
                    out.add(s)
                } else {
                    var n = readU16(data, p); p += 2
                    if (n and 0x8000 != 0) { n = ((n and 0x7FFF) shl 16) or readU16(data, p); p += 2 }
                    assertEquals("UTF-16 串缺少 0 终止符 @idx=$i", 0, readU16(data, p + n * 2))
                    val sb = StringBuilder(n)
                    for (k in 0 until n) sb.append(readU16(data, p + k * 2).toChar())
                    out.add(sb.toString())
                }
            }
        }
        return out
    }

    private fun readU16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun readI32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or ((b[off + 3].toInt() and 0xFF) shl 24)

    // ---------- AXML（manifest）----------

    @Test
    fun axml_patchPackageAndActivity_allHit() {
        val manifest = entryFrom(shellResApk(), "AndroidManifest.xml")
        val newPkg = "com.gen.abcdefghij"
        val r = BinaryResPatcher.patch(
            manifest,
            mapOf(
                "com.example.webapp" to newPkg,
                ".MainActivity" to "com.example.webapp.MainActivity"
            )
        )
        assertTrue("未全部命中: ${r.missed}", r.allHit)

        val strings = parsePoolStrings(r.bytes)
        assertTrue("patch 后应包含唯一包名", strings.contains(newPkg))
        assertTrue("patch 后应包含 activity 全名", strings.contains("com.example.webapp.MainActivity"))
        assertFalse("相对名应已消失", strings.contains(".MainActivity"))
        assertFalse("旧包名独立串应已消失", strings.contains("com.example.webapp"))
    }

    @Test
    fun axml_chunkSizesConsistent_afterPatch() {
        val manifest = entryFrom(shellResApk(), "AndroidManifest.xml")
        val r = BinaryResPatcher.patch(
            manifest,
            mapOf("com.example.webapp" to "com.gen.abcdefghij", ".MainActivity" to "com.example.webapp.MainActivity")
        )
        // 顶层 header.size = 文件总大小
        assertEquals(r.bytes.size, readI32(r.bytes, 4))
        // chunk 遍历正好走完整个文件（无重叠/缝隙）
        var off = readU16(r.bytes, 2)
        var chunks = 0
        while (off < r.bytes.size) {
            val size = readI32(r.bytes, off + 4)
            assertTrue("chunk size 非法 @ $off", size >= 8 && off + size <= r.bytes.size)
            off += size; chunks++
        }
        assertEquals("chunk 遍历应精确到达文件尾", r.bytes.size, off)
    }

    @Test
    fun axml_missedReported_whenStringAbsent() {
        val manifest = entryFrom(shellResApk(), "AndroidManifest.xml")
        val r = BinaryResPatcher.patch(manifest, mapOf("不存在的字符串" to "x"))
        assertFalse(r.allHit)
        assertTrue(r.missed.contains("不存在的字符串"))
    }

    // ---------- ARSC（resources.arsc）----------

    @Test
    fun arsc_patchAppName_allHit() {
        val arsc = entryFrom(shellResApk(), "resources.arsc")
        // 壳默认名是 Generated App
        assertTrue(parsePoolStrings(arsc).contains("Generated App"))
        val r = BinaryResPatcher.patch(arsc, mapOf("Generated App" to "记事本"))
        assertTrue("未全部命中: ${r.missed}", r.allHit)
        val strings = parsePoolStrings(r.bytes)
        assertTrue("patch 后应包含中文应用名", strings.contains("记事本"))
        assertFalse("旧默认名应已消失", strings.contains("Generated App"))
        assertEquals("ARSC 顶层 size 应与文件一致", r.bytes.size, readI32(r.bytes, 4))
    }

    @Test
    fun arsc_longEnglishName_roundTrip() {
        val arsc = entryFrom(shellResApk(), "resources.arsc")
        val longName = "My Super Notes Pro"
        val r = BinaryResPatcher.patch(arsc, mapOf("Generated App" to longName))
        assertTrue(r.allHit)
        assertTrue(parsePoolStrings(r.bytes).contains(longName))
    }

    /**
     * [v12.18.6] 线上「解析软件包出现问题（33）packageInfo is null」的回归用例。
     * 根因：UTF-8 池的 u16Len/byteLen 写反了。ASCII 名两值相等看不出问题，
     * 中文名立刻把 resources.arsc 写坏。这里覆盖中文、emoji（surrogate pair）、
     * 以及变长边界，parsePoolStrings 会逐串校验「u16Len 与内容一致 + 有 0 终止符」。
     */
    @Test
    fun arsc_nonAsciiAppName_poolStaysValid() {
        val arsc = entryFrom(shellResApk(), "resources.arsc")
        for (name in listOf("记事本", "我的笔记 Pro", "📝 随手记", "A", "很长的中文应用名称用来测试变长编码边界情况")) {
            val r = BinaryResPatcher.patch(arsc, mapOf("Generated App" to name))
            assertTrue("$name 未命中", r.allHit)
            val strings = parsePoolStrings(r.bytes)   // 内部断言结构自洽，不合法会直接失败
            assertTrue("$name 未写入池", strings.contains(name))
            assertEquals("ARSC 顶层 size 应与文件一致", r.bytes.size, readI32(r.bytes, 4))
            // 包体仍可被解析：chunk 遍历精确到文件尾
            var off = readU16(r.bytes, 2)
            var guard = 0
            while (off < r.bytes.size && guard++ < 64) off += readI32(r.bytes, off + 4)
            assertEquals("ARSC chunk 遍历应精确到达文件尾（$name）", r.bytes.size, off)
        }
    }

    // ---------- 端到端：patch 后的 manifest/arsc 重新打进 zip 仍可读 ----------

    @Test
    fun patchedEntries_repackZip_entriesReadable() {
        val manifest = entryFrom(shellResApk(), "AndroidManifest.xml")
        val arsc = entryFrom(shellResApk(), "resources.arsc")
        val pm = BinaryResPatcher.patch(
            manifest,
            mapOf("com.example.webapp" to "com.gen.abcdefghij", ".MainActivity" to "com.example.webapp.MainActivity")
        )
        val pa = BinaryResPatcher.patch(arsc, mapOf("Generated App" to "记事本"))

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            listOf("AndroidManifest.xml" to pm.bytes, "resources.arsc" to pa.bytes).forEach { (n, d) ->
                val e = ZipEntry(n).apply {
                    method = ZipEntry.STORED
                    size = d.size.toLong(); compressedSize = d.size.toLong()
                    crc = java.util.zip.CRC32().apply { update(d) }.value
                }
                zos.putNextEntry(e); zos.write(d); zos.closeEntry()
            }
        }
        val tmp = java.io.File.createTempFile("patched", ".zip").apply { writeBytes(out.toByteArray()) }
        try {
            ZipFile(tmp).use { zf ->
                assertEquals("com.gen.abcdefghij", parsePoolStrings(zf.getInputStream(zf.getEntry("AndroidManifest.xml")).readBytes())
                    .first { it.startsWith("com.gen.") })
                assertTrue(parsePoolStrings(zf.getInputStream(zf.getEntry("resources.arsc")).readBytes()).contains("记事本"))
            }
        } finally { tmp.delete() }
    }
}
