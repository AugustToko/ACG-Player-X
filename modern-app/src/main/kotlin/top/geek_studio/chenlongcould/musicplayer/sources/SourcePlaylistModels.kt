package top.geek_studio.chenlongcould.musicplayer.sources

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

internal const val MAX_SOURCE_PLAYLIST_TRACKS = 10_000
internal const val SOURCE_PLAYLIST_PAGE_SIZE = 100

/** An ordered, public playlist snapshot. Track IDs are positions, so duplicates are intentional. */
data class SourcePlaylist(
    val sourceId: String,
    val id: String,
    val title: String,
    val creator: String,
    val description: String,
    val trackIds: List<String>,
    val artworkUrl: String? = null,
    val fetchedAtMs: Long,
) {
    val key: String get() = "source-playlist:$sourceId:$id"
    val total: Int get() = trackIds.size
}

/** In-memory configuration lease; a changed/disabled/deleted source invalidates further requests. */
data class SourcePlaylistSession(val source: MusicSource, val playlist: SourcePlaylist)

/** Position is zero-based in the original snapshot, including missing or unavailable tracks. */
data class SourcePlaylistEntry(
    val position: Int,
    val trackId: String,
    val track: SourceTrack?,
    val unavailableReason: String? = null,
) {
    val canQueue: Boolean get() = track != null && unavailableReason == null
}

data class SourcePlaylistPage(
    val entries: List<SourcePlaylistEntry>,
    val nextOffset: Int,
    val hasMore: Boolean,
)

/** Local metadata only. Neither this snapshot nor its entries contain playable URLs or cookies. */
data class SavedSourcePlaylist(
    val playlist: SourcePlaylist,
    val entries: List<SourcePlaylistEntry>,
    val savedAtMs: Long,
) {
    val key: String get() = playlist.key
}

/**
 * Only extracts an ID; the supplied URL is NEVER fetched. Requests still go to the selected
 * source. Short links need to be expanded by the user to a music.163.com playlist link.
 */
internal fun parseNeteasePlaylistId(input: String): String {
    val value = input.trim()
    if (value.length > 4_096) throw invalidPlaylistInput()
    if (isNeteasePlaylistId(value)) return value
    // Count schemes before finding the end of a link. Two URLs pasted with only a comma
    // between them must not become one URL with the second hidden in an unrelated query field.
    val start = PLAYLIST_LINK_SCHEME.findAll(value).singleOrNull()?.range?.first ?: throw invalidPlaylistInput()
    val link = value.substring(start).takeWhile { !it.isWhitespace() && it !in "<>\"'“”" }
        .trimEnd(')', '）', '。', ',', '，', '；', ';')
    val uri = runCatching { URI(link) }.getOrNull() ?: throw invalidPlaylistInput()
    val host = uri.host?.lowercase(Locale.ROOT)
    if (
        host !in setOf("music.163.com", "y.music.163.com", "m.music.163.com") ||
        !uri.rawAuthority.equals(host, ignoreCase = true) ||
        uri.rawUserInfo != null || uri.port != -1
    ) throw invalidPlaylistInput()

    val route = if (uri.rawFragment?.startsWith("/playlist?") == true) {
        if (uri.rawPath !in setOf("", "/") || uri.rawQuery != null) throw invalidPlaylistInput()
        runCatching { URI(uri.rawFragment) }.getOrNull() ?: throw invalidPlaylistInput()
    } else {
        if (uri.rawFragment != null) throw invalidPlaylistInput()
        uri
    }
    if (route.rawPath !in setOf("/playlist", "/m/playlist")) throw invalidPlaylistInput()
    val ids = try {
        route.rawQuery.orEmpty().split('&').mapNotNull { pair ->
            val key = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
            if (key == "id") URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8") else null
        }
    } catch (_: IllegalArgumentException) {
        throw invalidPlaylistInput()
    }
    return ids.singleOrNull()?.takeIf(::isNeteasePlaylistId) ?: throw invalidPlaylistInput()
}

internal fun isNeteasePlaylistId(value: String): Boolean =
    value.length in 1..20 && value[0] in '1'..'9' && value.all { it in '0'..'9' }

private val PLAYLIST_LINK_SCHEME = Regex("https?://", RegexOption.IGNORE_CASE)

private fun invalidPlaylistInput() = SourceException(
    SourceErrorKind.CONFIGURATION,
    "请输入歌单数字 ID 或 music.163.com 的完整歌单链接；短链接请先在浏览器中展开",
)
