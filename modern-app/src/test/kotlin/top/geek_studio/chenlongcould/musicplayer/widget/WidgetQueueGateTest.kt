package top.geek_studio.chenlongcould.musicplayer.widget

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetQueueGateTest {
    @Test
    fun aColdClickWaitsForRestorationInsteadOfTreatingTheQueueAsEmpty() = runBlocking {
        val gate = WidgetQueueGate()
        val result = async(start = CoroutineStart.UNDISPATCHED) { gate.awaitReady() }
        gate.update(ready = false, failed = false)
        assertFalse(result.isCompleted)
        gate.update(ready = true, failed = false)
        assertTrue(withTimeout(1000L) { result.await() })
    }

    @Test
    fun aWarmControllerSeesAnAlreadyReadyQueue() = runBlocking {
        val gate = WidgetQueueGate()
        gate.update(ready = true, failed = false)
        assertTrue(withTimeout(1000L) { gate.awaitReady() })
    }

    @Test
    fun restorationFailureOrDisconnectionCannotBeUndoneByLateReady() = runBlocking {
        for (ready in listOf(false, true)) {
            val gate = WidgetQueueGate()
            gate.update(ready = ready, failed = true)
            gate.update(ready = true, failed = false)
            assertFalse(withTimeout(1000L) { gate.awaitReady() })
        }
    }

    @Test
    fun cancellationDropsTheClickEvenWhenTheSessionFinishesLater() = runBlocking {
        val gate = WidgetQueueGate()
        var delivered = false
        val click = async(start = CoroutineStart.UNDISPATCHED) { delivered = gate.awaitReady() }
        click.cancelAndJoin()
        gate.update(ready = true, failed = false)
        assertFalse(delivered)
    }
}
