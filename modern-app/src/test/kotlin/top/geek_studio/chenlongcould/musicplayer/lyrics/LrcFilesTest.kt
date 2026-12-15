package top.geek_studio.chenlongcould.musicplayer.lyrics

import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LrcFilesTest {
    @get:Rule val directory = TemporaryFolder()

    @Test
    fun `supported encodings round trip through a UTF-8 import`() = runBlocking {
        val target = File(directory.root, "track.lrc")
        val text = "[00:01.50]欢迎 🎵"
        val encodings = listOf(
            text.toByteArray(),
            ("\uFEFF" + text).toByteArray(),
            ("\uFEFF" + text).toByteArray(Charsets.UTF_16BE),
            ("\uFEFF" + text).toByteArray(Charsets.UTF_16LE),
            text.toByteArray(charset("GB18030")),
        )
        for (bytes in encodings) {
            val content = LrcFiles.read(bytes.inputStream())
            assertEquals(text, content)
            LrcFiles.replace(target, content)
            assertEquals(text, target.readText())
            assertEquals(listOf(LyricLine(1_500, "欢迎 🎵")), LrcFiles.load(target)?.lines)
        }
        assertEquals(listOf("track.lrc"), directory.root.list()?.toList())
    }

    @Test
    fun `bad imports and unreadable overrides never erase the existing file`() = runBlocking {
        val target = directory.newFile("track.lrc")
        val original = "[00:01.00]原歌词"
        target.writeText(original)
        for (candidate in listOf(
            "missing timestamps".toByteArray(),
            byteArrayOf(-1, -2, 65),
            byteArrayOf(-17, -69, -65) + "[00:05]".toByteArray() + byteArrayOf(-1),
            ByteArray(2 * 1024 * 1024 + 1),
        )) {
            val failure = runCatching {
                LrcFiles.replace(target, LrcFiles.read(candidate.inputStream()))
            }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
            assertEquals(original, target.readText())
        }

        val damaged = byteArrayOf(0, -1, 2)
        target.writeBytes(damaged)
        assertNull(LrcFiles.load(target))
        assertTrue(target.readBytes().contentEquals(damaged))
        assertEquals(listOf("track.lrc"), directory.root.list()?.toList())
    }

    @Test
    fun `cancellation on final input read keeps the old import`() = runBlocking {
        val target = directory.newFile("track.lrc")
        target.writeText("[00:01]Original")
        val request = launch {
            val job = checkNotNull(coroutineContext[Job])
            val stream = object : ByteArrayInputStream("[00:02]Replacement".toByteArray()) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    super.read(buffer, offset, length).also { if (it == -1) job.cancel() }
            }
            LrcFiles.replace(target, LrcFiles.read(stream))
        }
        request.join()
        assertTrue(request.isCancelled)
        assertEquals("[00:01]Original", target.readText())
    }

    @Test
    fun `failed final rename cleans the staged file without removing the destination`() = runBlocking {
        val target = directory.newFolder("track.lrc")
        val existing = File(target, "original").apply { writeText("keep") }
        val failure = runCatching { LrcFiles.replace(target, "[00:00]Replacement") }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals("keep", existing.readText())
        assertEquals(listOf("track.lrc"), directory.root.list()?.toList())
    }
}
