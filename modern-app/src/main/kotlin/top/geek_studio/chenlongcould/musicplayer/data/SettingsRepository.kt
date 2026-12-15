package top.geek_studio.chenlongcould.musicplayer.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

private val Context.settingsDataStore by preferencesDataStore(name = "acg_player_settings")

class SettingsRepository(
    private val context: Context,
) {
    private val preferences: Flow<Preferences> =
        context.settingsDataStore.data
            .catch { throwable ->
                if (throwable is IOException) {
                    emit(androidx.datastore.preferences.core.emptyPreferences())
                } else {
                    throw throwable
                }
            }

    val themeMode: Flow<ThemeMode> =
        preferences.map { preferences ->
                preferences[THEME_MODE]
                    ?.let { stored -> ThemeMode.entries.firstOrNull { it.name == stored } }
                    ?: ThemeMode.SYSTEM
            }

    // Editing a complete rule set requires a successful initial read. A read error must not
    // expose defaults that could later overwrite existing settings as if they were empty.
    val libraryPreferences: Flow<LibraryPreferences> = context.settingsDataStore.data.map { stored ->
        LibraryPreferences(
            sortOrder = LibrarySortOrder.entries.firstOrNull { it.name == stored[SORT_ORDER] }
                ?: LibrarySortOrder.DEFAULT,
            favoritesOnly = stored[FAVORITES_ONLY] ?: false,
            listeningFilter = ListeningFilter.entries.firstOrNull { it.name == stored[LISTENING_FILTER] }
                ?: ListeningFilter.ALL,
            minimumDurationMinutes = stored[MINIMUM_DURATION] ?: 0,
            maximumDurationMinutes = stored[MAXIMUM_DURATION] ?: 0,
            playedWithinDays = stored[PLAYED_WITHIN_DAYS] ?: 0,
            folderQuery = stored[FOLDER_QUERY].orEmpty(),
        ).normalized()
    }

    suspend fun setLibraryPreferences(preferences: LibraryPreferences) {
        val normalized = preferences.normalized()
        context.settingsDataStore.edit { stored ->
            stored[SORT_ORDER] = normalized.sortOrder.name
            stored[FAVORITES_ONLY] = normalized.favoritesOnly
            stored[LISTENING_FILTER] = normalized.listeningFilter.name
            stored[MINIMUM_DURATION] = normalized.minimumDurationMinutes
            stored[MAXIMUM_DURATION] = normalized.maximumDurationMinutes
            stored[PLAYED_WITHIN_DAYS] = normalized.playedWithinDays
            stored[FOLDER_QUERY] = normalized.folderQuery
        }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.settingsDataStore.edit { preferences ->
            preferences[THEME_MODE] = mode.name
        }
    }

    private companion object {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val SORT_ORDER = stringPreferencesKey("library_sort_order")
        val FAVORITES_ONLY = booleanPreferencesKey("library_favorites_only")
        val LISTENING_FILTER = stringPreferencesKey("library_listening_filter")
        val MINIMUM_DURATION = intPreferencesKey("library_minimum_duration_minutes")
        val MAXIMUM_DURATION = intPreferencesKey("library_maximum_duration_minutes")
        val PLAYED_WITHIN_DAYS = intPreferencesKey("library_played_within_days")
        val FOLDER_QUERY = stringPreferencesKey("library_folder_query")
    }
}
