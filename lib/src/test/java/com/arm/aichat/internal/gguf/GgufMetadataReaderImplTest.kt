package com.arm.aichat.internal.gguf

import com.arm.aichat.gguf.GgufMetadata
import com.arm.aichat.gguf.GgufMetadataReader
import com.arm.aichat.gguf.InvalidFileFormatException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * [v12.21.0] GGUF 头解析器单测（lib 模块此前只剩模板测试）。
 * 用程序化构造的最小 GGUF v3 字节流覆盖：header 解析 / 字符串 KV 解析 / 坏 magic 抛错。
 * 字节布局依据 GgufMetadataReaderImpl：magic(4B) + version(u32 LE) + tensorCount(i64 LE)
 * + kvCount(i64 LE)，GGUF 字符串 = 长度(i64 LE) + UTF-8 字节。
 */
class GgufMetadataReaderImplTest {

    private fun le32(v: Int) = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte()
    )

    private fun le64(v: Long) = byteArrayOf(*(0 until 8).map { ((v shr (8 * it)) and 0xFF).toByte() }.toByteArray())

    private fun ggufString(s: String) = le64(s.toByteArray(Charsets.UTF_8).size.toLong()) +
        s.toByteArray(Charsets.UTF_8)

    /** magic + version + counts + kv 对（type 8=字符串取 strings，type 4=UINT32 取 u32s） */
    private fun ggufStream(
        kvs: List<Pair<String, Int>> = emptyList(),
        strings: Map<String, String> = emptyMap(),
        u32s: Map<String, Int> = emptyMap()
    ): InputStream {
        val out = ByteArrayOutputStream()
        out.write("GGUF".toByteArray(Charsets.US_ASCII))
        out.write(le32(3))          // version
        out.write(le64(0))          // tensor count
        out.write(le64(kvs.size.toLong()))  // kv count
        kvs.forEach { (key, type) ->
            out.write(ggufString(key).let { it })
            out.write(le32(type))
            when (type) {
                8 -> out.write(ggufString(strings.getValue(key)))
                4 -> out.write(le32(u32s.getValue(key)))
            }
        }
        return ByteArrayInputStream(out.toByteArray())
    }

    @Test
    fun minimalHeader_parsesVersionAndCounts() = runBlocking {
        val meta = GgufMetadataReader.create().readStructuredMetadata(ggufStream())
        assertEquals(GgufMetadata.GgufVersion.VALIDATED_V3, meta.version)
        assertEquals(0L, meta.tensorCount)
        assertEquals(0L, meta.kvCount)
    }

    @Test
    fun stringKv_parsedIntoStructuredArchitecture() = runBlocking {
        // ArchitectureInfo 仅在全字段皆空时降级为 null，故需同时给 general.file_type
        val meta = GgufMetadataReader.create().readStructuredMetadata(
            ggufStream(
                kvs = listOf("general.architecture" to 8, "general.file_type" to 4),
                strings = mapOf("general.architecture" to "llama"),
                u32s = mapOf("general.file_type" to 7)
            )
        )
        assertEquals("llama", meta.architecture?.architecture)
        assertEquals(7u, meta.architecture?.fileType?.toUInt())
    }

    @Test
    fun badMagic_throwsInvalidFileFormat() {
        val bad = ByteArrayInputStream(byteArrayOf(0x00, 0x01, 0x02, 0x03) + le32(3) + le64(0) + le64(0))
        assertThrows(InvalidFileFormatException::class.java) {
            runBlocking { GgufMetadataReader.create().readStructuredMetadata(bad) }
        }
    }

    @Test
    fun unknownVersion_throws() {
        val out = ByteArrayOutputStream()
        out.write("GGUF".toByteArray(Charsets.US_ASCII))
        out.write(le32(99))   // 未知版本号
        out.write(le64(0)); out.write(le64(0))
        val e = runCatching {
            runBlocking { GgufMetadataReader.create().readStructuredMetadata(ByteArrayInputStream(out.toByteArray())) }
        }.exceptionOrNull()
        assertTrue("未知版本应抛异常，实际=$e", e != null)
    }
}
