package dev.anilbeesetti.nextplayer.feature.player.screenshot

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenshotCaptureQueueTest {

    @Test
    fun `rapid captures enqueue immediately and run sequentially in FIFO order`() = runTest {
        val gates = listOf(
            CompletableDeferred<Unit>(),
            CompletableDeferred<Unit>(),
            CompletableDeferred<Unit>(),
        )
        val started = mutableListOf<Int>()
        val completed = mutableListOf<Pair<Long, Int>>()
        val states = mutableListOf<ScreenshotQueueState>()
        val activeCount = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)

        val queue = ScreenshotCaptureQueue<Int>(
            scope = this,
            executor = { index ->
                val active = activeCount.incrementAndGet()
                maxConcurrent.accumulateAndGet(
                    active,
                    Math::max,
                )
                started += index
                try {
                    gates[index].await()
                    FrameCaptureResult(
                        success = true,
                        fileName = "frame_$index.png",
                        formatLabel = "3840x2160 · PNG (L6)",
                    )
                } finally {
                    activeCount.decrementAndGet()
                }
            },
            onStateChanged = { states += it },
            onCompleted = { id, payload, _ ->
                completed += id to payload
            },
        )

        val first = queue.enqueue(payload = 0)
        val second = queue.enqueue(payload = 1)
        val third = queue.enqueue(payload = 2)

        assertTrue(first.accepted)
        assertTrue(second.accepted)
        assertTrue(third.accepted)
        assertEquals(
            1L,
            first.requestId,
        )
        assertEquals(
            2L,
            second.requestId,
        )
        assertEquals(
            3L,
            third.requestId,
        )
        assertEquals(
            1,
            first.pendingCount,
        )
        assertEquals(
            2,
            second.pendingCount,
        )
        assertEquals(
            3,
            third.pendingCount,
        )

        runCurrent()
        assertEquals(
            listOf(0),
            started,
        )
        assertEquals(
            1,
            maxConcurrent.get(),
        )

        gates[0].complete(value = Unit)
        runCurrent()
        assertEquals(
            listOf(
                0,
                1,
            ),
            started,
        )
        assertEquals(
            2,
            queue.currentState().pendingCount,
        )
        assertEquals(
            1L,
            queue.currentState().lastCompletedId,
        )

        gates[1].complete(value = Unit)
        runCurrent()
        assertEquals(
            listOf(
                0,
                1,
                2,
            ),
            started,
        )
        assertEquals(
            1,
            queue.currentState().pendingCount,
        )

        gates[2].complete(value = Unit)
        runCurrent()
        assertEquals(
            0,
            queue.currentState().pendingCount,
        )
        assertEquals(
            1,
            maxConcurrent.get(),
        )
        assertEquals(
            listOf(
                1L to 0,
                2L to 1,
                3L to 2,
            ),
            completed,
        )
        assertTrue(states.last().lastSuccess)
        assertNull(states.last().lastErrorMessage)
        queue.cancel()
    }

    @Test
    fun `capture errors do not stall or corrupt subsequent queued screenshots`() = runTest {
        val observedStates = mutableListOf<ScreenshotQueueState>()
        val completedResults = mutableListOf<FrameCaptureResult>()

        val queue = ScreenshotCaptureQueue<String>(
            scope = this,
            executor = { label ->
                when (label) {
                    "throw" -> throw IllegalStateException("Decoder hiccup")

                    "fail" -> FrameCaptureResult(
                        success = false,
                        errorMessage = "Storage full",
                    )

                    else -> FrameCaptureResult(
                        success = true,
                        fileName = "$label.png",
                    )
                }
            },
            onStateChanged = { observedStates += it },
            onCompleted = { _, _, result ->
                completedResults += result
            },
        )

        assertTrue(queue.enqueue(payload = "throw").accepted)
        assertTrue(queue.enqueue(payload = "fail").accepted)
        assertTrue(queue.enqueue(payload = "ok").accepted)

        runCurrent()

        assertEquals(
            3,
            completedResults.size,
        )
        assertFalse(completedResults[0].success)
        assertEquals(
            "Decoder hiccup",
            completedResults[0].errorMessage,
        )
        assertFalse(completedResults[1].success)
        assertEquals(
            "Storage full",
            completedResults[1].errorMessage,
        )
        assertTrue(completedResults[2].success)
        assertEquals(
            "ok.png",
            completedResults[2].fileName,
        )
        assertEquals(
            0,
            queue.currentState().pendingCount,
        )
        assertTrue(queue.currentState().lastSuccess)
        assertNull(queue.currentState().lastErrorMessage)
        assertTrue(
            observedStates.any { state ->
                !state.lastSuccess && state.lastErrorMessage == "Decoder hiccup"
            },
        )
        assertTrue(
            observedStates.any { state ->
                !state.lastSuccess && state.lastErrorMessage == "Storage full"
            },
        )
        queue.cancel()
    }

    @Test
    fun `awaitIdle waits for pending captures and keeps queue reusable`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val queue = ScreenshotCaptureQueue<String>(
            scope = this,
            executor = { label ->
                if (label == "first") {
                    gate.await()
                }
                FrameCaptureResult(
                    success = true,
                    fileName = "$label.png",
                )
            },
        )

        queue.awaitIdle()

        assertTrue(queue.enqueue(payload = "first").accepted)
        runCurrent()

        var idleFinished = false
        val waiter = launch {
            queue.awaitIdle()
            idleFinished = true
        }
        runCurrent()
        assertFalse(idleFinished)

        gate.complete(value = Unit)
        runCurrent()
        assertTrue(idleFinished)
        assertTrue(waiter.isCompleted)

        val reuse = queue.enqueue(payload = "second")
        assertTrue(reuse.accepted)
        runCurrent()
        assertEquals(
            0,
            queue.currentState().pendingCount,
        )
        assertEquals(
            2L,
            queue.currentState().lastCompletedId,
        )
        queue.cancel()
    }

    @Test
    fun `queue enforces maxPendingCaptures cap and rejects new captures after cancel`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val queue = ScreenshotCaptureQueue<Int>(
            scope = this,
            executor = {
                gate.await()
                FrameCaptureResult(success = true)
            },
            maxPendingCaptures = 2,
        )

        assertTrue(queue.enqueue(payload = 1).accepted)
        assertTrue(queue.enqueue(payload = 2).accepted)
        val overflow = queue.enqueue(payload = 3)
        assertFalse(overflow.accepted)
        assertEquals(
            2,
            overflow.pendingCount,
        )

        queue.cancel()
        assertEquals(
            0,
            queue.currentState().pendingCount,
        )
        val afterCancel = queue.enqueue(payload = 4)
        assertFalse(afterCancel.accepted)
    }
}
