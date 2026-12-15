package top.geek_studio.chenlongcould.musicplayer.sources

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.net.URI
import java.util.LinkedHashMap
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private val Context.musicSourcesDataStore by preferencesDataStore(name = "acg_music_sources")

/**
 * User-configured services only. No public proxy, account cookie, downloaded script or embedded
 * provider implementation is installed. A second instance in PlaybackService shares the DataStore.
 */
class SourceRepository internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val getJson: suspend (URI) -> JSONObject,
) {
    constructor(context: Context) : this(context.applicationContext.musicSourcesDataStore, SourceHttpClient()::getJson)

    private val catalogMutex = Mutex()
    private val catalogs = LinkedHashMap<String, CachedCatalog>(4, 0.75f, true)

    val sources: Flow<List<MusicSource>> = dataStore.data
        .map { decodeSources(it[SOURCES]) }
        .catch { exception -> throw storageFailure(exception) }
        .flowOn(Dispatchers.IO)

    suspend fun save(source: MusicSource) {
        val validated = validateSource(source)
        updateSources { previous ->
            val index = previous.indexOfFirst { it.id == validated.id }
            if (index < 0 && previous.size >= MAX_SOURCES) {
                throw SourceException(SourceErrorKind.CONFIGURATION, "最多添加 32 个音乐源")
            }
            if (index >= 0 && previous[index].type != validated.type) {
                // A queued track is identified by source UUID + provider track ID. Reusing that
                // namespace for a different protocol can silently select a different recording.
                throw SourceException(SourceErrorKind.CONFIGURATION, "请新建音乐源以更换类型")
            }
            previous.toMutableList().apply {
                if (index < 0) add(validated) else set(index, validated)
            }
        }
        catalogMutex.withLock { catalogs.remove(source.id) }
    }

    suspend fun delete(id: String) {
        updateSources { previous -> previous.filterNot { it.id == id } }
        catalogMutex.withLock { catalogs.remove(id) }
    }

    suspend fun setEnabled(id: String, enabled: Boolean) {
        updateSources { previous ->
            if (previous.none { it.id == id }) throw missingSource()
            previous.map { if (it.id == id) it.copy(enabled = enabled) else it }
        }
        catalogMutex.withLock { catalogs.remove(id) }
    }

    suspend fun search(
        sourceId: String,
        query: String,
        offset: Int = 0,
        limit: Int = 30,
    ): SourcePage = withContext(Dispatchers.IO) {
        if (offset !in 0..100_000 || limit !in 1..100) {
            throw SourceException(SourceErrorKind.CONFIGURATION, "搜索分页参数无效")
        }
        val keywords = query.trim()
        if (keywords.length > 200) throw SourceException(SourceErrorKind.CONFIGURATION, "搜索词最多 200 个字符")
        val source = findSource(sourceId)
        val page = when (source.type) {
            SourceType.NETEASE -> {
                if (keywords.isEmpty()) return@withContext SourcePage(emptyList(), false)
                searchNetease(source, keywords, offset, limit)
            }
            SourceType.JSON_CATALOG -> {
                val words = keywords.lowercase(Locale.ROOT).split(Regex("\\s+")).filter(String::isNotEmpty)
                val matches = catalog(source).entries.filter { entry -> words.all(entry.searchText::contains) }
                SourcePage(matches.drop(offset).take(limit).map(CatalogEntry::track), offset + limit < matches.size)
            }
        }
        ensureSourceUnchanged(source, "音乐源配置已更改，请重新搜索")
        page
    }

    /** Read one public ID manifest, rather than trusting the possibly truncated `tracks` field. */
    suspend fun openPlaylist(sourceId: String, input: String): SourcePlaylistSession = withContext(Dispatchers.IO) {
        val id = parseNeteasePlaylistId(input)
        val source = findNeteasePlaylistSource(sourceId)
        val response = neteaseRequest(source, "playlist/detail", mapOf("id" to id, "s" to "0"))
        currentCoroutineContext().ensureActive()
        val playlist = decodeNeteasePlaylist(source.id, id, response)
        ensureSourceUnchanged(source, "音乐源配置已更改，请重新导入歌单")
        SourcePlaylistSession(source, playlist)
    }

    /**
     * Pages slice the frozen manifest, not the live remote playlist. playlist/track/all fetches
     * playlist/detail again on every call, so live offset pagination can move tracks between pages.
     * song/detail requests the exact same ID window without that extra request or mutation race.
     */
    suspend fun playlistPage(
        session: SourcePlaylistSession,
        offset: Int,
        limit: Int = SOURCE_PLAYLIST_PAGE_SIZE,
    ): SourcePlaylistPage = withContext(Dispatchers.IO) {
        ensurePlaylistSource(session)
        val playlist = session.playlist
        if (offset !in 0..playlist.total || limit !in 1..SOURCE_PLAYLIST_PAGE_SIZE) {
            throw SourceException(SourceErrorKind.CONFIGURATION, "歌单分页参数无效")
        }
        if (offset == playlist.total) return@withContext SourcePlaylistPage(emptyList(), offset, false)
        val end = minOf(offset + limit, playlist.total)
        val ids = playlist.trackIds.subList(offset, end)
        if (ids.any { !isNeteasePlaylistId(it) }) {
            throw SourceException(SourceErrorKind.CONFIGURATION, "歌单包含无效的歌曲 ID")
        }
        val response = neteaseRequest(
            session.source,
            "song/detail",
            mapOf("ids" to ids.distinct().joinToString(",")),
        )
        currentCoroutineContext().ensureActive()
        val entries = decodeNeteasePlaylistEntries(session.source.id, ids, offset, response)
        ensurePlaylistSource(session)
        // Even an entirely unavailable page consumes all requested positions.
        SourcePlaylistPage(entries, nextOffset = end, hasMore = end < playlist.total)
    }

    /** Reuse saved metadata only with the exact source UUID; a similarly named source is unrelated. */
    suspend fun playlistSession(playlist: SourcePlaylist): SourcePlaylistSession = withContext(Dispatchers.IO) {
        val source = findNeteasePlaylistSource(playlist.sourceId)
        validatePlaylistManifest(playlist)
        SourcePlaylistSession(source, playlist)
    }

    suspend fun ensurePlaylistSource(session: SourcePlaylistSession) {
        currentCoroutineContext().ensureActive()
        if (session.source.id != session.playlist.sourceId || session.source.type != SourceType.NETEASE) {
            throw SourceException(SourceErrorKind.CONFIGURATION, "歌单与音乐源身份不一致")
        }
        if (!isNeteasePlaylistId(session.playlist.id) || session.playlist.total > MAX_SOURCE_PLAYLIST_TRACKS) {
            throw SourceException(SourceErrorKind.CONFIGURATION, "歌单身份或歌曲数量无效")
        }
        if (!session.source.enabled) throw SourceException(SourceErrorKind.DISABLED, "该音乐源已停用")
        ensureSourceUnchanged(session.source, "音乐源已更改、停用或删除，请重新打开歌单")
        currentCoroutineContext().ensureActive()
    }

    private suspend fun findNeteasePlaylistSource(sourceId: String): MusicSource {
        val source = findSource(sourceId)
        if (source.type != SourceType.NETEASE) {
            throw SourceException(SourceErrorKind.CONFIGURATION, "公开歌单需要网易云兼容音乐源")
        }
        return source
    }

    /** Resolve just before opening media; callers persist SourceLocator, never this expiring URL. */
    suspend fun resolve(sourceId: String, trackId: String): ResolvedSourceTrack = withContext(Dispatchers.IO) {
        if (!isTrackId(trackId)) throw SourceException(SourceErrorKind.CONFIGURATION, "歌曲 ID 无效")
        val source = findSource(sourceId)
        val resolved = when (source.type) {
            SourceType.NETEASE -> {
                requireNeteaseId(trackId)
                val response = neteaseRequest(
                    source,
                    "song/url/v1",
                    mapOf("id" to trackId, "level" to "standard", "unblock" to "false"),
                )
                ensureSourceUnchanged(source, "音乐源配置已更改，请重新选择歌曲")
                val values = response.optJSONArray("data")
                    ?: throw SourceException(SourceErrorKind.PROTOCOL, "音乐服务缺少播放地址结果")
                // One ID was requested. A missing, duplicate or unrelated result is a protocol
                // error, not evidence that this song is unavailable (and safe to auto-skip).
                if (values.length() != 1) {
                    throw SourceException(SourceErrorKind.PROTOCOL, "音乐服务返回的播放地址数量与请求不一致")
                }
                val value = values.optJSONObject(0)
                    ?: throw SourceException(SourceErrorKind.PROTOCOL, "音乐服务返回了无效的播放地址结果")
                if (neteaseObjectId(value) != trackId) {
                    throw SourceException(SourceErrorKind.PROTOCOL, "音乐服务返回的歌曲 ID 与请求不一致")
                }
                when (val code = value.neteaseCode()) {
                    200 -> Unit
                    401, 403, 404 -> throw unavailableTrack()
                    429 -> throw SourceException(SourceErrorKind.HTTP, "音乐源请求过于频繁，请稍后重试")
                    in 500..599 -> throw SourceException(SourceErrorKind.HTTP, "音乐服务暂时故障，请稍后重试")
                    else -> throw SourceException(SourceErrorKind.PROTOCOL, "音乐服务返回歌曲地址错误（$code）")
                }
                if (!value.has("url")) {
                    throw SourceException(SourceErrorKind.PROTOCOL, "音乐服务未返回播放地址字段")
                }
                val url = value.optionalString("url")?.takeIf(String::isNotBlank) ?: throw unavailableTrack()
                ResolvedSourceTrack(
                    url = neteaseHttpsUrl(url),
                    isPreview = value.optJSONObject("freeTrialInfo") != null,
                )
            }
            SourceType.JSON_CATALOG -> {
                val entries = catalog(source).entries
                // A source removed or changed during the request must not masquerade as an
                // unavailable song and cause the player to consume subsequent queue positions.
                ensureSourceUnchanged(source, "音乐源配置已更改，请重新选择歌曲")
                val entry = entries.firstOrNull { it.track.id == trackId } ?: throw unavailableTrack()
                ResolvedSourceTrack(entry.url)
            }
        }
        ensureSourceUnchanged(source, "音乐源配置已更改，请重新选择歌曲")
        resolved
    }

    suspend fun lyrics(sourceId: String, trackId: String): String? = withContext(Dispatchers.IO) {
        if (!isTrackId(trackId)) throw SourceException(SourceErrorKind.CONFIGURATION, "歌曲 ID 无效")
        val source = findSource(sourceId)
        val content = when (source.type) {
            SourceType.NETEASE -> {
                requireNeteaseId(trackId)
                val response = neteaseRequest(source, "lyric", mapOf("id" to trackId))
                boundedLyrics(response.optJSONObject("lrc")?.optionalString("lyric"))
            }
            SourceType.JSON_CATALOG -> catalog(source).entries.firstOrNull { it.track.id == trackId }?.lyrics
        }
        ensureSourceUnchanged(source, "音乐源配置已更改，请重新读取歌词")
        content
    }

    /** A real, read-only request. Disabled saved sources can be explicitly tested before enabling. */
    suspend fun test(sourceId: String) = withContext(Dispatchers.IO) {
        val source = findSource(sourceId, allowDisabled = true)
        when (source.type) {
            SourceType.NETEASE -> searchNetease(source, "ACG", 0, 1)
            SourceType.JSON_CATALOG -> catalog(source, refresh = true)
        }
        ensureSourceUnchanged(source, "配置已更改，请重新测试连接")
        Unit
    }

    private suspend fun ensureSourceUnchanged(source: MusicSource, message: String) {
        currentCoroutineContext().ensureActive()
        if (sources.first().firstOrNull { it.id == source.id } != source) {
            throw SourceException(SourceErrorKind.CONFIGURATION, message)
        }
        currentCoroutineContext().ensureActive()
    }

    private suspend fun findSource(id: String, allowDisabled: Boolean = false): MusicSource {
        val source = sources.first().firstOrNull { it.id == id } ?: throw missingSource()
        if (!allowDisabled && !source.enabled) throw SourceException(SourceErrorKind.DISABLED, "该音乐源已停用")
        return source
    }

    private suspend fun updateSources(transform: (List<MusicSource>) -> List<MusicSource>) {
        withContext(Dispatchers.IO) {
            try {
                dataStore.edit { preferences ->
                    val previous = decodeSources(preferences[SOURCES])
                    val updated = transform(previous)
                    preferences[SOURCES] = encodeSources(updated)
                }
            } catch (exception: Exception) {
                throw storageFailure(exception)
            }
        }
    }

    private suspend fun neteaseRequest(source: MusicSource, route: String, parameters: Map<String, String>): JSONObject {
        val response = getJson(sourceEndpoint(source, route, parameters))
        currentCoroutineContext().ensureActive()
        val code = response.neteaseCode()
        if (code != 200) {
            throw SourceException(
                if (code == 429 || code in 500..599) SourceErrorKind.HTTP else SourceErrorKind.PROTOCOL,
                when (code) {
                    301, 302, 401 -> "此接口需要登录，当前版本只支持匿名访问"
                    403 -> "音乐服务拒绝访问，请检查服务端配置"
                    429 -> "音乐源请求过于频繁，请稍后重试"
                    in 500..599 -> "音乐服务暂时故障，请稍后重试"
                    else -> "音乐服务返回业务错误，请稍后重试"
                },
            )
        }
        return response
    }

    private suspend fun searchNetease(source: MusicSource, query: String, offset: Int, limit: Int): SourcePage {
        val response = neteaseRequest(
            source,
            "cloudsearch",
            mapOf("keywords" to query, "type" to "1", "limit" to limit.toString(), "offset" to offset.toString()),
        )
        val result = response.optJSONObject("result")
            ?: throw SourceException(SourceErrorKind.PROTOCOL, "音乐源缺少搜索结果")
        val songs = result.optJSONArray("songs")
        if (songs == null) {
            if (result.optLong("songCount", -1L) == 0L) return SourcePage(emptyList(), false)
            throw SourceException(SourceErrorKind.PROTOCOL, "音乐源缺少歌曲列表")
        }
        if (songs.length() > 100) throw SourceException(SourceErrorKind.PROTOCOL, "音乐源未遵守分页上限")
        val seen = HashSet<String>()
        val tracks = buildList {
            for (index in 0 until minOf(songs.length(), limit)) {
                val song = songs.optJSONObject(index) ?: throw invalidTrack()
                val id = neteaseObjectId(song) ?: throw invalidTrack()
                if (!seen.add(id)) throw SourceException(SourceErrorKind.PROTOCOL, "音乐源返回了重复的歌曲 ID")
                val album = song.optJSONObject("al") ?: song.optJSONObject("album")
                val artists = song.optJSONArray("ar") ?: song.optJSONArray("artists")
                val artistNames = if (artists == null) emptyList() else (0 until minOf(artists.length(), 32))
                    .mapNotNull { artists.optJSONObject(it)?.optionalString("name") }
                val artwork = album?.optionalString("picUrl")?.takeIf(String::isNotBlank)?.let {
                    // Missing/unsafe artwork never makes otherwise valid music unsearchable.
                    runCatching { neteaseHttpsUrl(it) }.getOrNull()
                }
                add(
                    SourceTrack(
                        sourceId = source.id,
                        id = id,
                        title = textField(song.optionalString("name"), required = true),
                        artist = textField(artistNames.joinToString(" / ").ifEmpty { "未知艺术家" }),
                        album = textField(album?.optionalString("name")),
                        durationMs = song.optLong("dt", song.optLong("duration", 0L)).coerceIn(0, MAX_DURATION_MS),
                        artworkUrl = artwork,
                    ),
                )
            }
        }
        val total = result.optLong("songCount", -1L)
        return SourcePage(
            tracks,
            if (total >= 0) tracks.isNotEmpty() && offset.toLong() + tracks.size < total else tracks.size == limit,
        )
    }

    private suspend fun catalog(source: MusicSource, refresh: Boolean = false): Catalog {
        val now = System.nanoTime()
        if (!refresh) {
            catalogMutex.withLock {
                catalogs[source.id]?.takeIf { it.baseUrl == source.baseUrl && now - it.createdAtNs < CATALOG_TTL_NS }
                    ?.let { return it.catalog }
            }
        }
        val result = decodeCatalog(source.id, getJson(requireHttpsUri(source.baseUrl, allowQuery = false)))
        ensureSourceUnchanged(source, "音乐源配置已更改，请重新读取目录")
        catalogMutex.withLock {
            // An older in-flight query must not displace a newer completed refresh.
            val cached = catalogs[source.id]
            if (cached == null || cached.baseUrl != source.baseUrl || cached.requestedAtNs - now <= 0L) {
                catalogs[source.id] = CachedCatalog(source.baseUrl, now, System.nanoTime(), result)
            }
            while (catalogs.size > MAX_CACHED_CATALOGS) catalogs.remove(catalogs.keys.first())
        }
        return result
    }

    private data class CachedCatalog(
        val baseUrl: String,
        val requestedAtNs: Long,
        val createdAtNs: Long,
        val catalog: Catalog,
    )

    private companion object {
        val SOURCES = stringPreferencesKey("sources_v1")
        const val MAX_SOURCES = 32
        const val MAX_CACHED_CATALOGS = 4
        const val CATALOG_TTL_NS = 60_000_000_000L
    }
}

private data class CatalogEntry(val track: SourceTrack, val url: String, val lyrics: String?) {
    val searchText: String = "${track.title}\n${track.artist}\n${track.album}".lowercase(Locale.ROOT)
}

private data class Catalog(val entries: List<CatalogEntry>)

private const val MAX_DURATION_MS = 30L * 24 * 60 * 60 * 1_000
private const val MAX_LYRICS_BYTES = 128 * 1_024

private suspend fun decodeCatalog(sourceId: String, json: JSONObject): Catalog {
    if (!json.hasVersionOne()) throw SourceException(SourceErrorKind.PROTOCOL, "JSON 音乐源需要 schemaVersion: 1")
    val values = json.optJSONArray("tracks") ?: throw SourceException(SourceErrorKind.PROTOCOL, "JSON 音乐源缺少 tracks 数组")
    if (values.length() > 2_000) throw SourceException(SourceErrorKind.RESPONSE_TOO_LARGE, "JSON 音乐源最多包含 2000 首歌曲")
    val seen = HashSet<String>()
    val context = currentCoroutineContext()
    return Catalog(
        buildList {
            for (index in 0 until values.length()) {
                context.ensureActive()
                val value = values.optJSONObject(index) ?: throw invalidTrack()
                val id = value.optionalString("id") ?: throw invalidTrack()
                if (!isTrackId(id) || !seen.add(id)) {
                    throw SourceException(SourceErrorKind.PROTOCOL, "JSON 音乐源的歌曲 ID 无效或重复")
                }
                val url = requireHttpsUri(value.optionalString("url") ?: throw invalidTrack()).toASCIIString()
                val duration = if (!value.has("durationMs")) 0L else {
                    val number = value.opt("durationMs") as? Number ?: throw invalidTrack()
                    number.toLong().takeIf { it in 0..MAX_DURATION_MS && it.toDouble() == number.toDouble() }
                        ?: throw invalidTrack()
                }
                val artwork = value.optionalString("artworkUrl")?.takeIf(String::isNotBlank)
                    ?.let { requireHttpsUri(it).toASCIIString() }
                add(
                    CatalogEntry(
                        track = SourceTrack(
                            sourceId = sourceId,
                            id = id,
                            title = textField(value.optionalString("title"), required = true),
                            artist = textField(value.optionalString("artist").orEmpty().ifBlank { "未知艺术家" }),
                            album = textField(value.optionalString("album")),
                            durationMs = duration,
                            artworkUrl = artwork,
                        ),
                        url = url,
                        lyrics = boundedLyrics(value.optionalString("lyrics")),
                    ),
                )
            }
        },
    )
}

private val SOURCE_ROOT_KEYS = setOf("schemaVersion", "sources")
private val SOURCE_KEYS = setOf("id", "name", "type", "baseUrl", "enabled")

private fun decodeSources(raw: String?): List<MusicSource> {
    if (raw == null) return emptyList()
    try {
        if (raw.length > 128 * 1_024) throw IllegalArgumentException("Source configuration too large")
        val json = storedSourceDocument(raw)
        json.requireStoredKeys(SOURCE_ROOT_KEYS)
        require(json.opt("schemaVersion") == 1)
        val array = json.getJSONArray("sources")
        require(array.length() <= 32)
        val seen = HashSet<String>()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                item.requireStoredKeys(SOURCE_KEYS)
                val source = validateSource(
                    MusicSource(
                        id = item.opt("id") as String,
                        name = item.opt("name") as String,
                        type = SourceType.valueOf(item.opt("type") as String),
                        baseUrl = item.opt("baseUrl") as String,
                        enabled = item.opt("enabled") as Boolean,
                    ),
                )
                require(seen.add(source.id))
                add(source)
            }
        }
    } catch (exception: Exception) {
        throw SourceException(SourceErrorKind.STORAGE, "音乐源配置无法读取，原配置已保留", exception)
    }
}

private fun encodeSources(sources: List<MusicSource>): String = JSONObject()
    .put("schemaVersion", 1)
    .put("sources", JSONArray().apply {
        sources.forEach { source ->
            put(JSONObject()
                .put("id", source.id)
                .put("name", source.name)
                .put("type", source.type.name)
                .put("baseUrl", source.baseUrl)
                .put("enabled", source.enabled))
        }
    }).toString().also { encoded ->
        if (encoded.length > 128 * 1_024) {
            throw SourceException(SourceErrorKind.CONFIGURATION, "音乐源配置总长度超过 128 KiB 上限，请缩短地址")
        }
    }

private fun JSONObject.hasVersionOne(): Boolean =
    (opt("schemaVersion") as? Number)?.toDouble() == 1.0

private fun JSONObject.optionalString(key: String): String? = when {
    !has(key) || isNull(key) -> null
    opt(key) is String -> getString(key)
    else -> throw SourceException(SourceErrorKind.PROTOCOL, "音乐源字段 $key 需要字符串")
}

/** JSONObject.optInt coerces fractions, numeric strings and overflowing longs. Fail closed. */
private fun JSONObject.neteaseCode(): Int {
    val value = opt("code")
    val number = when (value) {
        is Int -> return value
        is Long -> value
        else -> throw SourceException(SourceErrorKind.PROTOCOL, "音乐服务未返回有效的整数状态码")
    }
    if (number !in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) {
        throw SourceException(SourceErrorKind.PROTOCOL, "音乐服务状态码超出有效范围")
    }
    return number.toInt()
}

private fun textField(value: String?, required: Boolean = false): String {
    val text = value.orEmpty().trim()
    if ((required && text.isEmpty()) || text.length > 1_024) throw invalidTrack()
    return text
}

private fun boundedLyrics(value: String?): String? {
    if (value.isNullOrBlank()) return null
    if (value.length > MAX_LYRICS_BYTES || value.toByteArray(Charsets.UTF_8).size > MAX_LYRICS_BYTES) {
        throw SourceException(SourceErrorKind.RESPONSE_TOO_LARGE, "歌词超过 128 KiB 上限")
    }
    return value
}

private fun requireNeteaseId(id: String) {
    if (!isNeteasePlaylistId(id)) throw SourceException(SourceErrorKind.PROTOCOL, "网易云歌曲 ID 无效")
}

private fun invalidTrack() = SourceException(SourceErrorKind.PROTOCOL, "音乐源的歌曲字段无效")
private fun unavailableTrack() = SourceException(SourceErrorKind.UNAVAILABLE, "歌曲暂无可播放地址，可能需要登录、会员或已下架")
private fun missingSource() = SourceException(SourceErrorKind.CONFIGURATION, "找不到音乐源，可能已被删除")

private fun storageFailure(exception: Throwable): Throwable = when (exception) {
    is CancellationException -> exception
    is SourceException -> exception
    else -> SourceException(SourceErrorKind.STORAGE, "音乐源配置读写失败，原配置已保留", exception)
}
