package top.geek_studio.chenlongcould.musicplayer.widget

import kotlinx.coroutines.CompletableDeferred

/** A single widget tap waits until restore settles. Disconnect and failure are terminal. */
internal class WidgetQueueGate {
    private val settled = CompletableDeferred<Unit>()
    private var failure = false

    fun update(ready: Boolean, failed: Boolean) {
        if (failed) failure = true
        if (ready || failed) settled.complete(Unit)
    }

    suspend fun awaitReady(): Boolean {
        settled.await()
        return !failure
    }
}
