package top.geek_studio.chenlongcould.musicplayer.data

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import top.geek_studio.chenlongcould.musicplayer.launchFieldsOnly
import top.geek_studio.chenlongcould.musicplayer.model.MEDIA_EXTRA_CONTENT_URI
import top.geek_studio.chenlongcould.musicplayer.playback.captureQueueSnapshot

@RunWith(AndroidJUnit4::class)
class ExternalAudioInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val uri = Uri.parse("content://external.audio.test/document/42")
    private val request = ExternalAudioRequest(uri, "audio/wav", true)

    @Test
    fun onlyFreshViewIntentsOfferAnAudioRequest() {
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "audio/wav")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        val launch = view.putExtra("navigation.destination", 42).launchFieldsOnly()
        assertFalse(launch.hasExtra("navigation.destination"))
        assertEquals(request, ExternalAudioRequest.from(launch))
        assertNull(ExternalAudioRequest.from(view.addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)))
        assertNull(ExternalAudioRequest.from(Intent(Intent.ACTION_MAIN)))
        assertNull(ExternalAudioRequest.from(null))
    }

    @Test
    fun rejectsUnknownSchemesAndMissingOrForgedReadGrants() = runBlocking {
        val rejected = listOf(
            request.copy(uri = null),
            request.copy(uri = Uri.parse("file:///tmp/private.mp3")),
            request.copy(uri = Uri.parse("https://example.org/a.mp3")),
            request.copy(uri = Uri.parse("content:///no-authority")),
            request.copy(readGrantOffered = false),
            request, // Nobody granted this app access to the synthetic test URI.
        )
        rejected.forEach {
            val error = openExternalAudio(context, it) as ExternalAudioResult.Error
            assertTrue(error.message.isNotBlank())
            assertFalse(error.message.contains("://"))
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun readsGrantedMetadataOffMainAndExcludesTemporaryItemFromRestoration() = runBlocking {
        val file = File.createTempFile("external-audio", ".wav", context.cacheDir)
        try {
            file.writeBytes(silentWave())
            val provider = AudioProvider(file)
            val wrapped = ContentResolver.wrap(provider)
            val granted = object : ContextWrapper(context) {
                override fun getApplicationContext(): Context = this
                override fun getContentResolver(): ContentResolver = wrapped
                override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int): Int =
                    if (uri == this@ExternalAudioInstrumentedTest.uri &&
                        modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION
                    ) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
            }
            val item = (openExternalAudio(granted, request) as ExternalAudioResult.Ready).item
            assertFalse(provider.openedOnMain)
            assertEquals("示例音乐.wav", item.mediaMetadata.title.toString())
            assertEquals(stableDocumentSongId(uri.toString()).toString(), item.mediaId)
            assertEquals(uri.toString(), item.mediaMetadata.extras?.getString(MEDIA_EXTRA_CONTENT_URI))
            assertTrue(item.mediaMetadata.extras?.getBoolean(MEDIA_EXTRA_TRANSIENT_AUDIO) == true)
            instrumentation.runOnMainSync {
                val player = ExoPlayer.Builder(context).build()
                try {
                    player.setMediaItem(item)
                    val captured = player.captureQueueSnapshot()
                    assertTrue(captured.snapshot.items.isEmpty())
                    assertNull(captured.positions.capture(player))
                } finally {
                    player.release()
                }
            }
        } finally {
            file.delete()
        }
    }

    private class AudioProvider(private val file: File) : ContentProvider() {
        var openedOnMain = true
        override fun onCreate() = true
        override fun getType(uri: Uri) = "audio/wav"
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            check(mode == "r")
            openedOnMain = Looper.myLooper() == Looper.getMainLooper()
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun query(
            uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?,
        ) = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply {
            addRow(arrayOf("示例音乐.wav"))
        }

        override fun insert(uri: Uri, values: ContentValues?): Uri = error("Read-only")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("Read-only")
        override fun update(
            uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?,
        ): Int = error("Read-only")
    }

    private fun silentWave(): ByteArray =
        ByteBuffer.allocate(44 + 1600).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + 1600)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(8000)
            putInt(16000)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(1600)
        }.array()
}
