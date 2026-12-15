package top.geek_studio.chenlongcould.musicplayer.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsRepositoryInstrumentedTest {
    @Test fun savedLibraryRulesSurviveRepositoryRecreationWithoutChangingTheme() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val repository = SettingsRepository(context)
        val previous = repository.libraryPreferences.first()
        val previousTheme = repository.themeMode.first()
        try {
            repository.setThemeMode(ThemeMode.DARK)
            val rules = LibraryPreferences(sortOrder = LibrarySortOrder.NEWEST, favoritesOnly = true,
                listeningFilter = ListeningFilter.IN_PROGRESS, minimumDurationMinutes = 20,
                maximumDurationMinutes = 120, playedWithinDays = 30, folderQuery = "播客")
            repository.setLibraryPreferences(rules)
            val reopened = SettingsRepository(context)
            assertEquals(rules, reopened.libraryPreferences.first())
            assertEquals(ThemeMode.DARK, reopened.themeMode.first())
        } finally {
            repository.setLibraryPreferences(previous)
            repository.setThemeMode(previousTheme)
        }
    }
}
