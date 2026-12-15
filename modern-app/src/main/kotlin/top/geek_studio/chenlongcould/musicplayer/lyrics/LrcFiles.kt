package top.geek_studio.chenlongcould.musicplayer.lyrics

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** All operations run on the repository's IO dispatcher. Only explicit removal deletes an import. */
internal object LrcFiles {
    private const val MAX_INPUT_BYTES = 2 * 1024 * 1024

    // Existing imports are stored as UTF-8. A bounded GB18030 or UTF-16 source can grow when
    // transcoded, so the on-disk read limit must also allow those previously accepted imports.
    private const val MAX_STORED_BYTES = 3 * MAX_INPUT_BYTES

    suspend fun read(input: InputStream): String {
        val bytes = readLimited(input, MAX_INPUT_BYTES)
        return try {
            when {
                bytes.startsWithBom(0xFF, 0xFE) -> decode(bytes, Charsets.UTF_16LE, 2)
                bytes.startsWithBom(0xFE, 0xFF) -> decode(bytes, Charsets.UTF_16BE, 2)
                bytes.startsWithBom(0xEF, 0xBB, 0xBF) -> decode(bytes, Charsets.UTF_8, 3)
                else -> try {
                    decode(bytes, Charsets.UTF_8)
                } catch (_: CharacterCodingException) {
                    decode(bytes, charset("GB18030"))
                }
            }
        } catch (failure: CharacterCodingException) {
            throw IllegalArgumentException("无法识别歌词编码，请使用 UTF-8、带 BOM 的 UTF-16 或 GB18030", failure)
        }
    }

    suspend fun load(file: File): ParsedLyrics? {
        if (!file.isFile) return null
        return try {
            val bytes = file.inputStream().use { readLimited(it, MAX_STORED_BYTES) }
            val content = decode(bytes, Charsets.UTF_8)
            if (content.length > MAX_INPUT_BYTES) return null
            parseLrc(content).takeIf { it.lines.isNotEmpty() }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    suspend fun replace(file: File, content: String): ParsedLyrics {
        val context = currentCoroutineContext()
        context.ensureActive()
        val parsed = parseLrc(content)
        require(parsed.lines.isNotEmpty()) { "未检测到可同步的 LRC 时间标签" }
        context.ensureActive()
        val directory = requireNotNull(file.parentFile)
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory) { "无法创建歌词缓存目录" }
        // A unique sibling keeps concurrent readers on the previous complete revision. On
        // Android both paths are on the same filesystem and rename is the sole commit point.
        val pending = File.createTempFile("lrc-", ".tmp", directory)
        try {
            pending.outputStream().use { stream ->
                stream.write(content.toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            context.ensureActive()
            check(pending.renameTo(file)) { "无法保存歌词，已保留原文件" }
        } finally {
            pending.delete()
        }
        return parsed
    }

    private suspend fun readLimited(input: InputStream, limit: Int): ByteArray {
        val context = currentCoroutineContext()
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            context.ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) throw IOException("歌词文件读取中断")
            require(count <= limit - output.size()) { "歌词文件不能超过 2 MiB" }
            output.write(buffer, 0, count)
        }
        context.ensureActive()
        return output.toByteArray()
    }

    private fun ByteArray.startsWithBom(vararg signature: Int): Boolean =
        size >= signature.size && signature.indices.all { this[it] == signature[it].toByte() }

    private fun decode(bytes: ByteArray, charset: Charset, offset: Int = 0): String =
        charset.newDecoder().decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
}
