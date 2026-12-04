package top.geek_studio.chenlongcould.musicplayer.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import top.geek_studio.chenlongcould.musicplayer.MainActivity
import top.geek_studio.chenlongcould.musicplayer.sources.SourceFavoritesRepository
import top.geek_studio.chenlongcould.musicplayer.sources.SourceTrack

@RunWith(AndroidJUnit4::class)
@LargeTest
class SourceFavoritesUiInstrumentedTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun removedSourceFavoriteSurvivesNavigationAndCanStillBeRemoved() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val favorites = SourceFavoritesRepository(context)
        // A new UUID with no source configuration skips all network operations.
        val sourceId = UUID.randomUUID().toString()
        val track = SourceTrack(
            sourceId = sourceId,
            id = "saved-song",
            title = "收藏回归 ${sourceId.take(8)}",
            artist = "测试歌手",
            album = "",
            durationMs = 120_000,
        )
        val removedLabel = "${sourceId.take(8)} · 来源已移除"
        try {
            runBlocking { favorites.setFavorite(track, true) }

            openDestination("音乐源")
            compose.onNodeWithText("在线收藏").performClick()
            waitForText(removedLabel)
            compose.onNodeWithText(track.title).assertIsNotEnabled()
            compose.onNodeWithContentDescription("${track.title} 的更多操作").assertIsNotEnabled()

            openDestination("设置")
            compose.onNodeWithText("音乐来源").assertIsDisplayed()
            openDestination("音乐源")
            // The favorite row must return without another click on the favorites tab.
            waitForText(removedLabel)
            compose.onNodeWithContentDescription("取消收藏 ${track.title}")
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsOn()
                .assertIsEnabled()
                .performClick()

            compose.waitUntil(timeoutMillis = 10_000L) {
                compose.onAllNodesWithText(track.title).fetchSemanticsNodes().isEmpty()
            }
            val persisted = runBlocking {
                withTimeout(10_000L) { SourceFavoritesRepository(context).tracks.first() }
            }
            assertFalse("Removed favorite is still stored", persisted.any { it.mediaId == track.mediaId })
        } finally {
            runBlocking { favorites.setFavorite(track, false) }
        }
    }

    private fun openDestination(label: String) {
        compose.onNode(hasText(label) and hasClickAction()).performClick()
    }

    private fun waitForText(text: String) {
        compose.waitUntil(timeoutMillis = 10_000L) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(text).assertIsDisplayed()
    }
}
