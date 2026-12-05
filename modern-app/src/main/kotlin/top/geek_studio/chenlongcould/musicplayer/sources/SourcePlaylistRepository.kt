package top.geek_studio.chenlongcould.musicplayer.sources

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONTokener

private val Context.sourcePlaylistStore by preferencesDataStore(name = "acg_source_playlists")

/**
 * Complete, ordered metadata snapshots. Source UUIDs remain authoritative even after a source
 * is deleted; this store never finds a replacement source by its name or endpoint.
 */
class SourcePlaylistRepository internal constructor(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.sourcePlaylistStore)

    val playlists: Flow<List<SavedSourcePlaylist>> = store.data
        .map { decode(it[PLAYLISTS]) }
        .catch { throw storageFailure(it) }
        .flowOn(Dispatchers.IO)

    suspend fun save(playlist: SourcePlaylist, entries: List<SourcePlaylistEntry>): Unit = withContext(Dispatchers.IO) {
        try {
            val snapshot = snapshotForStorage(playlist, entries)
            store.edit { preferences ->
                // Decode inside the transaction: corruption/unknown versions must not become an
                // empty library, and concurrent saves must not overwrite one another's snapshots.
                val saved = decode(preferences[PLAYLISTS]).toMutableList()
                val index = saved.indexOfFirst { it.key == snapshot.key }
                if (index < 0 && saved.size >= MAX_PLAYLISTS) {
                    throw SourceException(SourceErrorKind.CONFIGURATION, "最多保存 50 个在线歌单，请先移除部分歌单")
                }
                if (index < 0) saved.add(0, snapshot) else saved[index] = snapshot
                if (saved.sumOf { it.entries.size } > MAX_TOTAL_TRACKS) {
                    throw SourceException(SourceErrorKind.CONFIGURATION, "在线歌单合计最多保存 20000 首歌曲位置")
                }
                val encoded = encode(saved)
                currentCoroutineContext().ensureActive()
                preferences[PLAYLISTS] = encoded
            }
        } catch (failure: Exception) {
            throw storageFailure(failure)
        }
    }

    suspend fun delete(key: String): Unit = withContext(Dispatchers.IO) {
        if (!validKey(key)) throw SourceException(SourceErrorKind.CONFIGURATION, "歌单标识无效")
        try {
            store.edit { preferences ->
                val saved = decode(preferences[PLAYLISTS])
                val remaining = saved.filterNot { it.key == key }
                if (remaining.size == saved.size) return@edit
                val encoded = if (remaining.isEmpty()) null else encode(remaining)
                currentCoroutineContext().ensureActive()
                if (encoded == null) preferences.remove(PLAYLISTS) else preferences[PLAYLISTS] = encoded
            }
        } catch (failure: Exception) {
            throw storageFailure(failure)
        }
    }

    private suspend fun snapshotForStorage(
        playlist: SourcePlaylist,
        entries: List<SourcePlaylistEntry>,
    ): SavedSourcePlaylist {
        try {
            require(playlist.total <= MAX_SOURCE_PLAYLIST_TRACKS && entries.size == playlist.total)
            val context = currentCoroutineContext()
            context.ensureActive()
            val copiedIds = playlist.trackIds.toList()
            val copiedEntries = entries.map { entry ->
                context.ensureActive()
                // Even artwork paths may contain temporary credentials. Only metadata and stable
                // source/track identities are persisted, never remote artwork or playable URLs.
                entry.copy(track = entry.track?.copy(artworkUrl = null))
            }
            return SavedSourcePlaylist(
                playlist = playlist.copy(trackIds = copiedIds, artworkUrl = null),
                entries = copiedEntries,
                savedAtMs = System.currentTimeMillis().coerceAtLeast(0L),
            ).also { validateSnapshot(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw SourceException(SourceErrorKind.CONFIGURATION, "只能保存完整且顺序一致的歌单，请重新读取后再试", failure)
        }
    }

    private suspend fun validateSnapshot(saved: SavedSourcePlaylist) {
        val playlist = saved.playlist
        require(isSourceId(playlist.sourceId) && isNeteasePlaylistId(playlist.id))
        require(validText(playlist.title, 1024, required = true))
        require(validText(playlist.creator, 1024) && validText(playlist.description, 4096))
        require(playlist.fetchedAtMs >= 0L && saved.savedAtMs >= 0L)
        require(playlist.total <= MAX_SOURCE_PLAYLIST_TRACKS && saved.entries.size == playlist.total)
        val context = currentCoroutineContext()
        for ((index, entry) in saved.entries.withIndex()) {
            context.ensureActive()
            require(entry.position == index && entry.trackId == playlist.trackIds[index])
            require(isNeteasePlaylistId(entry.trackId))
            require(entry.unavailableReason == null || validText(entry.unavailableReason, 256, required = true))
            val track = entry.track
            if (track == null) {
                require(entry.unavailableReason != null)
            } else {
                require(track.sourceId == playlist.sourceId && track.id == entry.trackId)
                require(validText(track.title, 1024, required = true))
                require(validText(track.artist, 1024) && validText(track.album, 1024))
                require(track.durationMs in 0..MAX_DURATION_MS)
            }
        }
    }

    private suspend fun encode(saved: List<SavedSourcePlaylist>): String {
        val output = BoundedJson()
        val context = currentCoroutineContext()
        output.append("{\"version\":1,\"playlists\":[")
        for ((playlistIndex, item) in saved.withIndex()) {
            context.ensureActive()
            if (playlistIndex > 0) output.append(",")
            val playlist = item.playlist
            val metadata = JSONObject()
                .put("sourceId", playlist.sourceId)
                .put("id", playlist.id)
                .put("title", playlist.title)
                .put("creator", playlist.creator)
                .put("description", playlist.description)
                .put("fetchedAtMs", playlist.fetchedAtMs)
                .put("savedAtMs", item.savedAtMs)
                .toString()
            output.append(metadata.dropLast(1))
            output.append(",\"trackIds\":[")
            for ((index, id) in playlist.trackIds.withIndex()) {
                context.ensureActive()
                if (index > 0) output.append(",")
                output.append(JSONObject.quote(id))
            }
            output.append("],\"entries\":[")
            for ((index, entry) in item.entries.withIndex()) {
                context.ensureActive()
                if (index > 0) output.append(",")
                val track = entry.track?.let {
                    JSONObject()
                        .put("title", it.title)
                        .put("artist", it.artist)
                        .put("album", it.album)
                        .put("durationMs", it.durationMs)
                }
                output.append(JSONObject()
                    .put("position", entry.position)
                    .put("trackId", entry.trackId)
                    .put("track", track ?: JSONObject.NULL)
                    .put("unavailableReason", entry.unavailableReason ?: JSONObject.NULL)
                    .toString())
            }
            output.append("]}")
        }
        output.append("]}")
        context.ensureActive()
        return output.toString()
    }

    private suspend fun decode(raw: String?): List<SavedSourcePlaylist> {
        if (raw == null) return emptyList()
        try {
            val context = currentCoroutineContext()
            context.ensureActive()
            require(raw.length <= MAX_BYTES && raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
            checkSourceJsonDepth(raw)
            val tokens = JSONTokener(raw)
            val root = tokens.nextValue() as? JSONObject ?: error("Missing document")
            context.ensureActive()
            require(tokens.nextClean() == '\u0000')
            requireKeys(root, ROOT_KEYS)
            require(integer(root, "version") == 1L)
            val values = root.getJSONArray("playlists")
            require(values.length() <= MAX_PLAYLISTS)
            val seen = HashSet<String>()
            var totalTracks = 0
            return List(values.length()) { playlistIndex ->
                context.ensureActive()
                val item = values.getJSONObject(playlistIndex)
                requireKeys(item, PLAYLIST_KEYS)
                val ids = item.getJSONArray("trackIds")
                val entryValues = item.getJSONArray("entries")
                require(ids.length() <= MAX_SOURCE_PLAYLIST_TRACKS && entryValues.length() == ids.length())
                totalTracks += ids.length()
                require(totalTracks <= MAX_TOTAL_TRACKS)
                val sourceId = string(item, "sourceId")
                require(isSourceId(sourceId))
                val trackIds = List(ids.length()) { index ->
                    context.ensureActive()
                    (ids.opt(index) as? String ?: error("Invalid track ID"))
                        .also { require(isNeteasePlaylistId(it)) }
                }
                val playlist = SourcePlaylist(
                    sourceId = sourceId,
                    id = string(item, "id"),
                    title = string(item, "title"),
                    creator = string(item, "creator"),
                    description = string(item, "description"),
                    trackIds = trackIds,
                    fetchedAtMs = integer(item, "fetchedAtMs"),
                )
                require(seen.add(playlist.key))
                val entries = List(entryValues.length()) { position ->
                    context.ensureActive()
                    val entry = entryValues.getJSONObject(position)
                    requireKeys(entry, ENTRY_KEYS)
                    require(integer(entry, "position") == position.toLong())
                    val trackId = string(entry, "trackId")
                    require(trackId == trackIds[position])
                    val metadata = entry.opt("track")
                    val track = if (metadata === JSONObject.NULL) null else {
                        require(metadata is JSONObject)
                        requireKeys(metadata, TRACK_KEYS)
                        SourceTrack(
                            sourceId = sourceId,
                            id = trackId,
                            title = string(metadata, "title"),
                            artist = string(metadata, "artist"),
                            album = string(metadata, "album"),
                            durationMs = integer(metadata, "durationMs"),
                        )
                    }
                    val reason = entry.opt("unavailableReason")
                    SourcePlaylistEntry(
                        position = position,
                        trackId = trackId,
                        track = track,
                        unavailableReason = if (reason === JSONObject.NULL) null else reason as String,
                    )
                }
                SavedSourcePlaylist(playlist, entries, integer(item, "savedAtMs"))
                    .also { validateSnapshot(it) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: StackOverflowError) {
            throw SourceException(SourceErrorKind.STORAGE, "本地歌单数据嵌套过深，已保留原数据", failure)
        } catch (failure: Exception) {
            throw SourceException(SourceErrorKind.STORAGE, "本地歌单无法读取，已保留原数据", failure)
        }
    }

    /** Build incrementally so oversized metadata cannot allocate a huge intermediate JSON tree. */
    private class BoundedJson {
        private val text = StringBuilder()
        private var bytes = 0

        fun append(value: String) {
            val addedBytes = value.toByteArray(Charsets.UTF_8).size
            if (text.length.toLong() + value.length > MAX_BYTES ||
                bytes.toLong() + addedBytes > MAX_BYTES
            ) {
                throw SourceException(SourceErrorKind.CONFIGURATION, "本地歌单已达到 8 MiB 容量上限，请移除部分歌单")
            }
            bytes += addedBytes
            text.append(value)
        }

        override fun toString(): String = text.toString()
    }

    private fun requireKeys(value: JSONObject, expected: Set<String>) {
        require(value.length() == expected.size && expected.all(value::has))
    }

    private fun integer(value: JSONObject, key: String): Long {
        val number = value.opt(key)
        require(number is Int || number is Long)
        return (number as Number).toLong()
    }

    private fun string(value: JSONObject, key: String): String =
        value.opt(key) as? String ?: error("Invalid metadata type")

    private fun validText(value: String, limit: Int, required: Boolean = false): Boolean {
        if (value.length > limit || (required && value.isBlank())) return false
        value.forEachIndexed { index, char ->
            if ((char.code < 32 && char !in "\n\r\t") || char.code == 127) return false
            if (Character.isHighSurrogate(char) &&
                (index == value.lastIndex || !Character.isLowSurrogate(value[index + 1]))
            ) return false
            if (Character.isLowSurrogate(char) &&
                (index == 0 || !Character.isHighSurrogate(value[index - 1]))
            ) return false
        }
        return true
    }

    private fun validKey(value: String): Boolean {
        if (value.length > 80) return false
        val parts = value.split(':')
        return parts.size == 3 && parts[0] == "source-playlist" &&
            isSourceId(parts[1]) && isNeteasePlaylistId(parts[2])
    }

    private fun storageFailure(failure: Throwable): Throwable = when (failure) {
        is CancellationException, is SourceException -> failure
        is Exception -> SourceException(SourceErrorKind.STORAGE, "本地歌单读写失败，已保留原数据", failure)
        else -> failure
    }

    private companion object {
        val PLAYLISTS = stringPreferencesKey("source_playlists")
        const val MAX_PLAYLISTS = 50
        const val MAX_TOTAL_TRACKS = 20_000
        const val MAX_BYTES = 8 * 1024 * 1024
        const val MAX_DURATION_MS = 30L * 24 * 60 * 60 * 1000
        val ROOT_KEYS = setOf("version", "playlists")
        val PLAYLIST_KEYS = setOf(
            "sourceId", "id", "title", "creator", "description", "fetchedAtMs", "savedAtMs", "trackIds", "entries",
        )
        val ENTRY_KEYS = setOf("position", "trackId", "track", "unavailableReason")
        val TRACK_KEYS = setOf("title", "artist", "album", "durationMs")
    }
}
