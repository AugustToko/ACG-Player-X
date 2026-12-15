package top.geek_studio.chenlongcould.musicplayer.playback

import android.content.ContextWrapper
import android.content.Intent
import android.media.audiofx.AudioEffect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SmallTest
class AudioEffectSessionInstrumentedTest {
    @Test
    fun sessionChangesPairDistinctOpensWithClosesAndIgnoreUnsetIds() {
        val context = RecordingContext()
        val effects = AudioEffectSession(context)
        for (id in listOf(null, 0, -1, 41, 41, 72, null, null)) effects.update(id)
        val open = AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION
        val close = AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION
        assertEquals(
            listOf(open to 41, close to 41, open to 72, close to 72),
            context.events.map { it.action to it.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, -1) },
        )
        for (intent in context.events) {
            assertEquals(context.packageName, intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME))
            assertEquals(AudioEffect.CONTENT_TYPE_MUSIC, intent.getIntExtra(AudioEffect.EXTRA_CONTENT_TYPE, -1))
        }
    }

    @Test
    fun rejectedOpenDoesNotBlockPlaybackOrSendAnUnmatchedClose() {
        val context = RecordingContext()
        val effects = AudioEffectSession(context)
        context.reject = true
        effects.update(31)
        context.reject = false
        effects.update(null)
        assertTrue(context.events.isEmpty())
        effects.update(32)
        effects.update(null)
        assertEquals(2, context.events.size)
    }

    private class RecordingContext : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        val events = mutableListOf<Intent>()
        var reject = false

        override fun sendBroadcast(intent: Intent) {
            if (reject) throw SecurityException("Test device rejected broadcast")
            events.add(intent)
        }
    }
}
