package top.geek_studio.chenlongcould.musicplayer.ui

import androidx.lifecycle.SavedStateHandle

internal const val MAX_SAVED_QUERY_LENGTH = 500

/** Save small navigation inputs only. Media, permissions and playback always come from live data. */
internal fun restoreMainNavigation(handle: SavedStateHandle): MainUiState {
    val filterType = CollectionType.entries.firstOrNull { it.name == handle.get<String>(FILTER_TYPE) }
    val filterValue = handle.get<String>(FILTER_VALUE)?.take(4096)
    return MainUiState(
        destination = AppDestination.entries.firstOrNull { it.name == handle.get<String>(DESTINATION) }
            ?: AppDestination.LIBRARY,
        section = LibrarySection.entries.firstOrNull { it.name == handle.get<String>(SECTION) }
            ?: LibrarySection.SONGS,
        query = handle.get<String>(QUERY).orEmpty().take(MAX_SAVED_QUERY_LENGTH),
        activeFilter = if (filterType != null && filterValue != null) {
            CollectionFilter(filterType, filterValue, handle.get<String>(FILTER_LABEL)?.take(500) ?: filterValue)
        } else null,
        externalAudioLaunch = handle.get<Long>(EXTERNAL_LAUNCH) ?: 0L,
    )
}

internal fun saveMainNavigation(handle: SavedStateHandle, state: MainUiState) {
    handle[DESTINATION] = state.destination.name
    handle[SECTION] = state.section.name
    handle[QUERY] = state.query.take(MAX_SAVED_QUERY_LENGTH)
    handle[FILTER_TYPE] = state.activeFilter?.type?.name
    handle[FILTER_VALUE] = state.activeFilter?.value?.take(4096)
    handle[FILTER_LABEL] = state.activeFilter?.label?.take(500)
    handle[EXTERNAL_LAUNCH] = state.externalAudioLaunch
}

private const val DESTINATION = "navigation.destination"
private const val SECTION = "navigation.section"
private const val QUERY = "navigation.query"
private const val FILTER_TYPE = "navigation.filter.type"
private const val FILTER_VALUE = "navigation.filter.value"
private const val FILTER_LABEL = "navigation.filter.label"
private const val EXTERNAL_LAUNCH = "navigation.external_audio_launch"
