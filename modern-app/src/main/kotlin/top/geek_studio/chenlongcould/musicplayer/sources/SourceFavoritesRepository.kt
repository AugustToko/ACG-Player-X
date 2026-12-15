package top.geek_studio.chenlongcould.musicplayer.sources

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private val Context.sourceFavoritesStore by preferencesDataStore(name = "acg_source_favorites")

class SourceFavoritesRepository internal constructor(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.sourceFavoritesStore)

    val tracks: Flow<List<SourceTrack>> = store.data
        .map { decode(it[TRACKS]) }
        .catch { throw storageFailure(it) }
        .flowOn(Dispatchers.IO)

    suspend fun setFavorite(track: SourceTrack, favorite: Boolean) = withContext(Dispatchers.IO) {
        try {
            store.edit { preferences ->
                val saved = decode(preferences[TRACKS]).toMutableList()
                val index = saved.indexOfFirst { it.sourceId == track.sourceId && it.id == track.id }
                if (favorite == (index >= 0)) return@edit
                if (favorite) {
                    if (saved.size >= MAX_TRACKS) {
                        throw SourceException(SourceErrorKind.CONFIGURATION, "在线收藏最多可保存 2000 首歌曲")
                    }
                    if (!validMetadata(track)) {
                        throw SourceException(SourceErrorKind.CONFIGURATION, "曲目信息无效，无法收藏")
                    }
                    // Artwork URLs can contain expiring credentials in the path as well as the query.
                    saved.add(0, track.copy(artworkUrl = null))
                } else {
                    saved.removeAt(index)
                }
                if (saved.isEmpty()) preferences.remove(TRACKS) else preferences[TRACKS] = encode(saved)
            }
        } catch (failure: Exception) {
            throw storageFailure(failure)
        }
        Unit
    }

    private fun encode(saved: List<SourceTrack>): String {
        val items = JSONArray()
        for (track in saved) {
            items.put(JSONObject()
                .put("locator", track.locator)
                .put("title", track.title)
                .put("artist", track.artist)
                .put("album", track.album)
                .put("durationMs", track.durationMs))
        }
        val raw = JSONObject().put("version", 1).put("tracks", items).toString()
        if (!fitsInStore(raw)) {
            throw SourceException(SourceErrorKind.CONFIGURATION, "在线收藏已达到容量上限，请移除部分歌曲")
        }
        return raw
    }

    private fun decode(raw: String?): List<SourceTrack> {
        if (raw == null) return emptyList()
        try {
            require(fitsInStore(raw))
            val json = storedSourceDocument(raw)
            json.requireStoredKeys(ROOT_KEYS)
            require(json.opt("version") == 1)
            val items = json.getJSONArray("tracks")
            require(items.length() <= MAX_TRACKS)
            val identities = HashSet<SourceLocator>()
            return List(items.length()) { index ->
                val item = items.getJSONObject(index)
                item.requireStoredKeys(TRACK_KEYS)
                val locator = requireNotNull(SourceLocator.parse(item.opt("locator") as? String ?: ""))
                require(identities.add(locator))
                val duration = item.opt("durationMs")
                require(duration is Int || duration is Long)
                SourceTrack(
                    sourceId = locator.sourceId,
                    id = locator.trackId,
                    title = item.opt("title") as String,
                    artist = item.opt("artist") as String,
                    album = item.opt("album") as String,
                    durationMs = (duration as Number).toLong(),
                ).also { require(validMetadata(it)) }
            }
        } catch (failure: Exception) {
            throw SourceException(SourceErrorKind.STORAGE, "在线收藏无法读取，已保留原数据", failure)
        }
    }

    private fun validMetadata(track: SourceTrack): Boolean =
        track.title.isNotBlank() && track.title.length <= 1024 &&
            track.artist.length <= 1024 && track.album.length <= 1024 &&
            track.durationMs in 0..(30L * 24 * 60 * 60 * 1000)

    private fun fitsInStore(raw: String): Boolean =
        raw.length <= MAX_BYTES && raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES

    private fun storageFailure(failure: Throwable): Throwable = when (failure) {
        is CancellationException, is SourceException -> failure
        is Exception -> SourceException(SourceErrorKind.STORAGE, "在线收藏读写失败，已保留原数据", failure)
        else -> failure
    }

    private companion object {
        val TRACKS = stringPreferencesKey("source_favorites")
        val ROOT_KEYS = setOf("version", "tracks")
        val TRACK_KEYS = setOf("locator", "title", "artist", "album", "durationMs")
        const val MAX_TRACKS = 2000
        const val MAX_BYTES = 2 * 1024 * 1024
    }
}
