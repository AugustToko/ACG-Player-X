package top.geek_studio.chenlongcould.musicplayer.sources

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun decodeNeteasePlaylist(
    sourceId: String,
    requestedId: String,
    response: JSONObject,
): SourcePlaylist {
    val value = response.optJSONObject("playlist") ?: throw playlistProtocol("音乐源缺少歌单详情")
    if (neteaseObjectId(value) != requestedId) throw playlistProtocol("音乐源返回的歌单 ID 与请求不一致")
    // A server may have its own NETEASE_COOKIE, even though this client sends no credentials.
    // Fail closed unless the response explicitly identifies this as a public playlist.
    val privacy = value.opt("privacy")
    if (privacy != 0 && privacy != 0L) {
        throw playlistProtocol("只能导入公开歌单：该歌单未公开或接口未返回公开状态")
    }
    val ids = value.optJSONArray("trackIds") ?: throw playlistProtocol("音乐源未返回完整歌单顺序，请检查接口权限")
    val count = value.opt("trackCount")
    if (count !is Int && count !is Long) throw playlistProtocol("音乐源未返回有效的歌单总数")
    val total = (count as Number).toLong()
    if (total > MAX_SOURCE_PLAYLIST_TRACKS || ids.length() > MAX_SOURCE_PLAYLIST_TRACKS) {
        throw SourceException(SourceErrorKind.RESPONSE_TOO_LARGE, "公开歌单最多支持 10000 首，未截断导入")
    }
    if (total < 0 || total != ids.length().toLong()) {
        throw playlistProtocol("歌单顺序列表与总数不一致，可能受访问权限限制或正在更新，请稍后重新导入")
    }
    val trackIds = ArrayList<String>(ids.length())
    for (index in 0 until ids.length()) {
        currentCoroutineContext().ensureActive()
        val entry = ids.optJSONObject(index) ?: throw playlistProtocol("歌单包含无效的歌曲身份")
        trackIds.add(neteaseObjectId(entry) ?: throw playlistProtocol("歌单包含无效的歌曲 ID"))
    }
    val title = boundedText(value, "name", 1_024).takeIf { it.isNotBlank() }
        ?: throw playlistProtocol("音乐源未返回有效的歌单名称")
    val creator = value.optJSONObject("creator")?.let { boundedText(it, "nickname", 1_024) }.orEmpty()
    val cover = (value.opt("coverImgUrl") as? String)?.let { runCatching { neteaseHttpsUrl(it) }.getOrNull() }
    return SourcePlaylist(
        sourceId = sourceId,
        id = requestedId,
        title = title,
        creator = creator,
        description = boundedText(value, "description", 4_096),
        trackIds = trackIds.toList(),
        artworkUrl = cover,
        fetchedAtMs = System.currentTimeMillis().coerceAtLeast(0),
    )
}

internal suspend fun validatePlaylistManifest(playlist: SourcePlaylist) {
    if (!isSourceId(playlist.sourceId) || !isNeteasePlaylistId(playlist.id) ||
        playlist.total > MAX_SOURCE_PLAYLIST_TRACKS
    ) throw SourceException(SourceErrorKind.CONFIGURATION, "歌单身份或歌曲数量无效")
    for (id in playlist.trackIds) {
        currentCoroutineContext().ensureActive()
        if (!isNeteasePlaylistId(id)) throw SourceException(SourceErrorKind.CONFIGURATION, "歌单包含无效的歌曲 ID")
    }
}

internal suspend fun decodeNeteasePlaylistEntries(
    sourceId: String,
    requestedIds: List<String>,
    offset: Int,
    response: JSONObject,
): List<SourcePlaylistEntry> {
    val songs = response.optJSONArray("songs") ?: throw playlistProtocol("音乐源缺少歌单歌曲详情")
    val expected = requestedIds.toHashSet()
    val byId = indexRequestedObjects(songs, expected, "歌曲")
    val privileges = response.optJSONArray("privileges")
    val privilegeById = if (privileges == null) emptyMap() else indexRequestedObjects(privileges, expected, "权限")
    return requestedIds.mapIndexed { index, id ->
        currentCoroutineContext().ensureActive()
        val song = byId[id]
        val track = song?.let { decodePlaylistTrack(sourceId, id, it) }
        val privilege = privilegeById[id] ?: song?.optJSONObject("privilege")
        // fee=0 can be unavailable; fee=8 can permit low-quality playback. Neither proves access.
        // Missing privileges mean unknown, and lawful previews remain the resolver's decision.
        val status = privilege?.opt("st") as? Number
        val reason = when {
            song == null -> "歌曲详情缺失，可能已下架或无访问权限"
            track == null -> "歌曲信息不完整，暂时无法播放"
            status != null && status.toDouble() < 0.0 -> "音乐服务标记为不可用"
            else -> null
        }
        SourcePlaylistEntry(position = offset + index, trackId = id, track = track, unavailableReason = reason)
    }
}

private suspend fun indexRequestedObjects(
    values: JSONArray,
    expected: Set<String>,
    label: String,
): Map<String, JSONObject> {
    if (values.length() > expected.size) throw playlistProtocol("音乐源返回的${label}条数超过请求范围")
    val result = HashMap<String, JSONObject>(values.length())
    for (index in 0 until values.length()) {
        currentCoroutineContext().ensureActive()
        // Some compatible services use JSON null for a missing detail. The original slot survives.
        if (values.isNull(index)) continue
        val item = values.optJSONObject(index) ?: throw playlistProtocol("音乐源返回了无效的${label}对象")
        val id = neteaseObjectId(item) ?: throw playlistProtocol("音乐源返回了无效的${label} ID")
        if (id !in expected || result.put(id, item) != null) {
            throw playlistProtocol("音乐源返回了不匹配或重复的${label} ID")
        }
    }
    return result
}

private fun decodePlaylistTrack(sourceId: String, id: String, song: JSONObject): SourceTrack? {
    val title = boundedText(song, "name", 1_024).takeIf { it.isNotBlank() } ?: return null
    val album = song.optJSONObject("al") ?: song.optJSONObject("album")
    val artists = song.optJSONArray("ar") ?: song.optJSONArray("artists")
    val names = if (artists == null) emptyList() else (0 until minOf(artists.length(), 32)).mapNotNull { index ->
        artists.optJSONObject(index)?.let { boundedText(it, "name", 1_024).takeIf(String::isNotBlank) }
    }
    val artwork = (album?.opt("picUrl") as? String)?.let { runCatching { neteaseHttpsUrl(it) }.getOrNull() }
    val duration = (song.opt("dt") as? Number) ?: (song.opt("duration") as? Number)
    return SourceTrack(
        sourceId = sourceId,
        id = id,
        title = title,
        artist = safePlaylistText(names.joinToString(" / ").ifBlank { "未知艺术家" }, 1_024),
        album = album?.let { boundedText(it, "name", 1_024) }.orEmpty(),
        durationMs = duration?.toLong()?.coerceIn(0, 30L * 24 * 60 * 60 * 1_000) ?: 0,
        artworkUrl = artwork,
    )
}

internal fun neteaseObjectId(value: JSONObject): String? = when (val id = value.opt("id")) {
    is String -> id
    is Int -> id.toString()
    is Long -> id.toString()
    else -> null
}?.takeIf(::isNeteasePlaylistId)

private fun boundedText(value: JSONObject, key: String, limit: Int): String =
    safePlaylistText((value.opt(key) as? String).orEmpty(), limit)

/** Keep the bounded display metadata writable by the strict local snapshot codec. */
private fun safePlaylistText(value: String, limit: Int): String = buildString {
    var index = 0
    while (index < value.length && length < limit) {
        val char = value[index++]
        when {
            (char.code < 32 && char !in "\n\r\t") || char.code == 127 -> Unit
            Character.isHighSurrogate(char) -> {
                if (index < value.length && Character.isLowSurrogate(value[index])) {
                    if (length + 2 > limit) break
                    append(char)
                    append(value[index++])
                }
            }
            Character.isLowSurrogate(char) -> Unit
            else -> append(char)
        }
    }
}.trim()

private fun playlistProtocol(message: String) = SourceException(SourceErrorKind.PROTOCOL, message)
