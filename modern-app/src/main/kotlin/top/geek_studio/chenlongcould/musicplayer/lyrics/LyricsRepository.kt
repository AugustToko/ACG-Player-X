package top.geek_studio.chenlongcould.musicplayer.lyrics

import android.content.Context
import android.net.Uri
import java.io.File
import java.security.MessageDigest
import java.util.LinkedHashMap
import kotlin.text.Charsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import top.geek_studio.chenlongcould.musicplayer.sources.SourceLocator
import top.geek_studio.chenlongcould.musicplayer.sources.SourceRepository

enum class LyricsSource(
    val label: String,
) {
    IMPORTED("已导入 LRC"),
    REMOTE("音乐源提供"),
    EMBEDDED_ID3_USLT("音频内嵌 · ID3 USLT"),
    EMBEDDED_ID3_SYLT("音频内嵌 · ID3 SYLT"),
    EMBEDDED_ID3_TEXT("音频内嵌 · ID3 文本标签"),
    EMBEDDED_FLAC("音频内嵌 · FLAC 标签"),
}

data class ResolvedLyrics(
    val parsed: ParsedLyrics,
    val source: LyricsSource,
)

class LyricsRepository(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val sourceRepository = SourceRepository(appContext)
    private val lyricsDirectory = File(appContext.filesDir, LYRICS_DIRECTORY)
    private val preferences =
        appContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val embeddedLyricsCache =
        object : LinkedHashMap<EmbeddedCacheKey, EmbeddedLyrics>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<EmbeddedCacheKey, EmbeddedLyrics>?,
            ): Boolean = size > MAX_EMBEDDED_CACHE_ENTRIES
        }

    suspend fun load(mediaId: String): ParsedLyrics? = withContext(Dispatchers.IO) {
        LrcFiles.load(lyricsFile(mediaId))
    }

    suspend fun resolve(
        mediaId: String,
        mediaUri: Uri?,
    ): ResolvedLyrics? = withContext(Dispatchers.IO) {
        LrcFiles.load(lyricsFile(mediaId))?.let { imported ->
            return@withContext ResolvedLyrics(imported, LyricsSource.IMPORTED)
        }
        currentCoroutineContext().ensureActive()
        if (mediaUri == null) return@withContext null
        if (mediaUri.scheme == SourceLocator.SCHEME) {
            val locator = SourceLocator.parse(mediaUri.toString()) ?: return@withContext null
            val content = sourceRepository.lyrics(locator.sourceId, locator.trackId) ?: return@withContext null
            val parsed = parseLrc(content)
            return@withContext parsed.takeIf { it.lines.isNotEmpty() }?.let {
                ResolvedLyrics(it, LyricsSource.REMOTE)
            }
        }

        val cacheKey = EmbeddedCacheKey(mediaId = mediaId, mediaUri = mediaUri.toString())
        val cached = synchronized(embeddedLyricsCache) { embeddedLyricsCache[cacheKey] }
        val embedded = cached ?: readEmbedded(mediaUri)?.also { extracted ->
            currentCoroutineContext().ensureActive()
            synchronized(embeddedLyricsCache) {
                embeddedLyricsCache[cacheKey] = extracted
            }
        } ?: return@withContext null
        ResolvedLyrics(
            parsed = embedded.parsed,
            source = embedded.format.toLyricsSource(),
        )
    }

    suspend fun import(
        mediaId: String,
        uri: Uri,
    ): ParsedLyrics = withContext(Dispatchers.IO) {
        val content =
            appContext.contentResolver.openInputStream(uri)?.use { LrcFiles.read(it) }
                ?: throw IllegalArgumentException("无法读取所选歌词文件")
        LrcFiles.replace(lyricsFile(mediaId), content)
    }

    suspend fun delete(mediaId: String) = withContext(Dispatchers.IO) {
        val file = lyricsFile(mediaId)
        currentCoroutineContext().ensureActive()
        check(!file.exists() || (file.isFile && file.delete())) { "无法删除已导入的歌词，已保留原文件" }
        preferences.edit().remove(offsetKey(mediaId)).apply()
    }

    fun getUserOffsetMs(mediaId: String): Long =
        preferences.getLong(offsetKey(mediaId), 0L)

    fun setUserOffsetMs(
        mediaId: String,
        offsetMs: Long,
    ) {
        preferences.edit()
            .putLong(offsetKey(mediaId), offsetMs.coerceIn(-MAX_USER_OFFSET_MS, MAX_USER_OFFSET_MS))
            .apply()
    }

    private data class EmbeddedCacheKey(
        val mediaId: String,
        val mediaUri: String,
    )

    private fun readEmbedded(mediaUri: Uri): EmbeddedLyrics? =
        try {
            appContext.contentResolver.openInputStream(mediaUri)?.use(EmbeddedLyricsExtractor::extract)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    private fun EmbeddedLyricsFormat.toLyricsSource(): LyricsSource =
        when (this) {
            EmbeddedLyricsFormat.ID3_USLT -> LyricsSource.EMBEDDED_ID3_USLT
            EmbeddedLyricsFormat.ID3_SYLT -> LyricsSource.EMBEDDED_ID3_SYLT
            EmbeddedLyricsFormat.ID3_TEXT -> LyricsSource.EMBEDDED_ID3_TEXT
            EmbeddedLyricsFormat.FLAC_VORBIS -> LyricsSource.EMBEDDED_FLAC
        }

    private fun lyricsFile(mediaId: String): File =
        File(lyricsDirectory, "${stableKey(mediaId)}.lrc")

    private fun offsetKey(mediaId: String): String =
        "offset_${stableKey(mediaId)}"

    private fun stableKey(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .take(16)
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private companion object {
        const val LYRICS_DIRECTORY = "lyrics"
        const val PREFERENCES_NAME = "lyrics_preferences"
        const val MAX_USER_OFFSET_MS = 30_000L
        const val MAX_EMBEDDED_CACHE_ENTRIES = 24
    }
}
