package top.geek_studio.chenlongcould.musicplayer.sources

import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

enum class SourceType { NETEASE, JSON_CATALOG }

data class MusicSource(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: SourceType,
    val baseUrl: String,
    val enabled: Boolean = true,
)

data class SourceTrack(
    val sourceId: String,
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val artworkUrl: String? = null,
) {
    private val identity = SourceLocator(sourceId, id)
    val locator: String get() = identity.uri
    val mediaId: String = identity.mediaId
}

data class SourcePage(val tracks: List<SourceTrack>, val hasMore: Boolean)

data class ResolvedSourceTrack(val url: String, val isPreview: Boolean = false)

enum class SourceErrorKind {
    CONFIGURATION, STORAGE, DISABLED, NETWORK, TIMEOUT, HTTP, PROTOCOL,
    UNAVAILABLE, RESPONSE_TOO_LARGE,
}

/** Messages are safe for UI display: response bodies, signed URLs and credentials are excluded. */
class SourceException(
    val kind: SourceErrorKind,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/** Stable identity, independent of a provider's expiring stream URL and local MediaStore IDs. */
data class SourceLocator(val sourceId: String, val trackId: String) {
    init {
        require(isSourceId(sourceId)) { "音乐源 ID 无效" }
        require(isTrackId(trackId)) { "歌曲 ID 无效" }
    }

    val uri: String get() = "$SCHEME://$sourceId/${encodeSourceComponent(trackId)}"
    val mediaId: String get() = "source:$sourceId:$trackId"

    companion object {
        const val SCHEME = "acg-source"

        fun parse(value: String): SourceLocator? = runCatching {
            if (value.length > 4_096) return null
            val parsed = URI(value)
            if (
                parsed.scheme != SCHEME || parsed.rawUserInfo != null || parsed.port != -1 ||
                parsed.rawQuery != null || parsed.rawFragment != null
            ) return null
            val sourceId = parsed.host ?: return null
            if (!isSourceId(sourceId) || parsed.rawAuthority != sourceId) return null
            val path = parsed.rawPath ?: return null
            if (!path.startsWith('/') || path.length < 2 || '/' in path.substring(1)) return null
            val encoded = path.substring(1)
            // A plus is a literal ID character, never form-encoded whitespace. Reject malformed
            // UTF-8 and alternate encodings by requiring our canonical round trip.
            val trackId = URLDecoder.decode(encoded.replace("+", "%2B"), "UTF-8")
            if (encodeSourceComponent(trackId) != encoded) return null
            SourceLocator(sourceId, trackId)
        }.getOrNull()
    }
}

internal fun isSourceId(value: String): Boolean =
    value.length == 36 && runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

internal fun isTrackId(value: String): Boolean {
    if (value.isBlank() || value.length > 256 || value.trim() != value) return false
    value.forEachIndexed { index, char ->
        if (char.code < 32 || char.code == 127) return false
        if (Character.isHighSurrogate(char) &&
            (index == value.lastIndex || !Character.isLowSurrogate(value[index + 1]))
        ) return false
        if (Character.isLowSurrogate(char) &&
            (index == 0 || !Character.isHighSurrogate(value[index - 1]))
        ) return false
    }
    return true
}

internal fun encodeSourceComponent(value: String): String =
    URLEncoder.encode(value, "UTF-8").replace("+", "%20")

internal fun validateSource(source: MusicSource): MusicSource {
    if (!isSourceId(source.id)) throw SourceException(SourceErrorKind.CONFIGURATION, "音乐源 ID 无效")
    val name = source.name.trim()
    if (name.length > 80 || !isTrackId(name)) {
        throw SourceException(SourceErrorKind.CONFIGURATION, "音乐源名称需要 1–80 个字符")
    }
    val uri = requireHttpsUri(source.baseUrl.trim(), allowQuery = false)
    return source.copy(name = name, baseUrl = uri.toASCIIString())
}

internal fun requireHttpsUri(value: String, allowQuery: Boolean = true): URI {
    val uri = runCatching { URI(value) }.getOrNull()
    if (
        value.length > 8_192 || uri == null || !uri.scheme.equals("https", ignoreCase = true) ||
        uri.host.isNullOrBlank() || uri.rawUserInfo != null || uri.rawFragment != null ||
        (uri.port != -1 && uri.port !in 1..65_535) ||
        (!allowQuery && uri.rawQuery != null) || value.any { it.code < 32 || it.code == 127 } ||
        uri.toASCIIString().length > 8_192
    ) {
        throw SourceException(
            SourceErrorKind.CONFIGURATION,
            if (allowQuery) "音乐源只接受不含账号或片段的 HTTPS 地址"
            else "请输入 HTTPS 地址，不要包含账号、查询参数或 # 片段",
        )
    }
    return uri
}

/** Appending, rather than URI.resolve("/route"), preserves a reverse proxy's path prefix. */
internal fun sourceEndpoint(source: MusicSource, route: String, parameters: Map<String, String>): URI {
    val base = requireHttpsUri(source.baseUrl, allowQuery = false).toASCIIString().trimEnd('/')
    require(route.matches(Regex("[a-zA-Z0-9/_]+")) && !route.startsWith('/'))
    val query = parameters.entries.joinToString("&") {
        "${encodeSourceComponent(it.key)}=${encodeSourceComponent(it.value)}"
    }
    return requireHttpsUri("$base/$route${if (query.isEmpty()) "" else "?$query"}")
}

/** NetEase's API still returns some HTTP CDN links; only known music CDNs may be upgraded. */
internal fun neteaseHttpsUrl(value: String): String {
    val uri = runCatching { URI(value) }.getOrNull()
        ?: throw SourceException(SourceErrorKind.PROTOCOL, "音乐服务返回了无效的媒体地址")
    val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
    val knownCdn = host.endsWith(".music.126.net") || host == "music.126.net" ||
        host.endsWith(".music.163.com") || host == "music.163.com"
    val candidate = if (uri.scheme.equals("http", ignoreCase = true) && knownCdn && uri.port == -1) {
        "https" + value.substring(value.indexOf(':'))
    } else value
    return requireHttpsUri(candidate).toASCIIString()
}
