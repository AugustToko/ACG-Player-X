package top.geek_studio.chenlongcould.musicplayer.data

import java.util.Locale

// Only an exact MediaStore audio row shares the positive IDs used by MusicRepository.
// Other providers can use arbitrary numeric path segments, including IDs from another library.
private val mediaStoreAudioRow =
    Regex("""content://media/(?:external|external_primary)/audio/media/([1-9][0-9]*)""")
private val audioMime = Regex("""audio/(?:\*|[a-z0-9][a-z0-9.!#$&^_+-]*)""")
private val playlistTypes = setOf("audio/x-mpegurl", "audio/mpegurl", "audio/x-scpls")

internal fun externalAudioId(uri: String): Long =
    mediaStoreAudioRow.matchEntire(uri)?.groupValues?.get(1)?.toLongOrNull()
        ?: stableDocumentSongId(uri)

internal fun supportsExternalAudio(declaredType: String?, providerType: String?): Boolean {
    val types = listOfNotNull(declaredType, providerType)
        .map { it.substringBefore(';').trim().lowercase(Locale.ROOT) }
        .filterNot { it.isEmpty() || it == "*/*" || it == "application/octet-stream" }
    // A provider reporting a concrete non-audio MIME type overrides a misleading intent.
    return types.isNotEmpty() && types.all { type ->
        type == "application/ogg" || type == "application/x-ogg" ||
            (audioMime.matches(type) && type !in playlistTypes)
    }
}

internal fun String?.externalAudioText(): String? =
    this?.take(256)
        ?.replace(Regex("""[\p{Cc}\p{Cf}\s]+"""), " ")
        ?.trim()
        ?.takeUnless { it.isEmpty() || it == "<unknown>" }
