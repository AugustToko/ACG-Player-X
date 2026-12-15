package top.geek_studio.chenlongcould.musicplayer.ui

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import top.geek_studio.chenlongcould.musicplayer.data.ExternalAudioRequest
import top.geek_studio.chenlongcould.musicplayer.data.ExternalAudioResult
import top.geek_studio.chenlongcould.musicplayer.data.externalAudioItem

@RunWith(AndroidJUnit4::class)
class ExternalAudioViewModelInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun request(id: Int) =
        ExternalAudioRequest(Uri.parse("content://external.audio.test/music/$id"), "audio/wav", true)

    private fun ready(request: ExternalAudioRequest) = ExternalAudioResult.Ready(
        externalAudioItem(requireNotNull(request.uri), "Title", null, null),
    )

    @Test
    fun newerViewWinsEvenIfFirstProviderIgnoresCancellationAndDeliveryIsOnce() {
        val slow = CompletableDeferred<Unit>()
        val first = request(1)
        val second = request(2)
        val model = ExternalAudioViewModel {
            if (it == first) withContext(NonCancellable) { slow.await() }
            ready(it)
        }
        instrumentation.runOnMainSync {
            model.open(first)
            assertTrue(model.state.value.loading)
            model.open(second)
            slow.complete(Unit)
        }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            val delivered = mutableListOf<String>()
            repeat(2) {
                model.deliver { delivered.add(it.mediaId) }
            }
            assertEquals(listOf(ready(second).item.mediaId), delivered)
            assertNull(model.state.value.item)
            assertFalse(model.state.value.loading)
        }
    }

    @Test
    fun dismissalAndCommandFailureCannotReplayAnItem() {
        val model = ExternalAudioViewModel { ready(it) }
        instrumentation.runOnMainSync {
            model.open(request(1))
            model.dismiss()
            model.deliver { error("Cancelled audio was delivered") }
            model.open(request(2))
            model.deliver { false }
            assertTrue(!model.state.value.error.isNullOrBlank())
            assertNull(model.state.value.item)
            model.deliver { error("Rejected audio was replayed") }
            model.dismiss()
            assertEquals(ExternalAudioUiState(), model.state.value)
        }
    }
}
