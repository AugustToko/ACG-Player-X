package top.geek_studio.chenlongcould.musicplayer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import top.geek_studio.chenlongcould.musicplayer.data.LibraryPreferences
import top.geek_studio.chenlongcould.musicplayer.data.LibrarySortOrder

class LibraryPreferencesInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun cancelDoesNotApplyRulesAndInvalidRangesCannotCommit() {
        var preferences by mutableStateOf(LibraryPreferences())
        compose.setContent {
            MaterialTheme { LibraryPreferencesControls(preferences) { preferences = it } }
        }
        compose.onNodeWithText("智能筛选").performClick()
        compose.onNodeWithText("最短（分钟）").performTextInput("30")
        compose.onNodeWithText("最长（分钟）").performTextInput("10")
        compose.onNodeWithText("应用筛选").assertIsNotEnabled()
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle { assertFalse(preferences.hasRules) }
    }

    @Test fun applyingAndClearingRulesPreservesSortChoice() {
        var preferences by mutableStateOf(LibraryPreferences(sortOrder = LibrarySortOrder.LONGEST))
        compose.setContent {
            MaterialTheme { LibraryPreferencesControls(preferences) { preferences = it } }
        }
        compose.onNodeWithText("智能筛选").performClick()
        compose.onNodeWithText("最短（分钟）").performTextInput("20")
        compose.onNodeWithText("应用筛选").performClick()
        compose.runOnIdle { assertEquals(20, preferences.minimumDurationMinutes) }
        compose.onNodeWithText("清除筛选").performClick()
        compose.runOnIdle {
            assertFalse(preferences.hasRules)
            assertEquals(LibrarySortOrder.LONGEST, preferences.sortOrder)
        }
    }
}
