package dev.anilbeesetti.nextplayer.feature.player.screenshot

import androidx.compose.runtime.Stable
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Stable
data class ScreenshotQueueState(
    val pendingCount: Int = 0,
    val lastCompletedId: Long = 0L,
    val lastSuccess: Boolean = true,
    val lastErrorMessage: String? = null,
)

data class ScreenshotEnqueueResult(
    val accepted: Boolean,
    val requestId: Long = 0L,
    val pendingCount: Int = 0,
    val errorMessage: String? = null,
)

/**
 * Serializes background screenshot captures through a single FIFO coroutine worker so the player
 * UI stays responsive while decoding and PNG encoding run one frame at a time (avoiding OOM and
 * exceeding hardware 4K video decoder instance limits).
 */
class ScreenshotCaptureQueue<T>(
    private val scope: CoroutineScope,
    private val executor: suspend (T) -> FrameCaptureResult,
    private val onStateChanged: (ScreenshotQueueState) -> Unit = {},
    private val onCompleted: (Long, T, FrameCaptureResult) -> Unit = { _, _, _ -> },
    private val maxPendingCaptures: Int = DEFAULT_MAX_PENDING_CAPTURES,
    private val formatError: (Throwable) -> String = { error ->
        error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName.ifBlank { "Error" }
    },
) {
    private val channel = Channel<QueuedCapture<T>>(capacity = Channel.UNLIMITED)
    private val nextId = AtomicLong(0L)
    private val lock = Any()
    private val idleFlow = MutableStateFlow(value = true)

    private var closed = false
    private var pendingCount = 0
    private var lastCompletedId = 0L
    private var lastSuccess = true
    private var lastErrorMessage: String? = null
    private var workerJob: Job? = null

    fun currentState(): ScreenshotQueueState = synchronized(lock) {
        snapshotLocked()
    }

    fun enqueue(payload: T): ScreenshotEnqueueResult {
        var stateToPublish: ScreenshotQueueState? = null
        val enqueueResult = synchronized(lock) {
            if (closed) {
                return@synchronized ScreenshotEnqueueResult(
                    accepted = false,
                    pendingCount = pendingCount,
                    errorMessage = "Player session is closing",
                )
            }
            if (pendingCount >= maxPendingCaptures) {
                return@synchronized ScreenshotEnqueueResult(
                    accepted = false,
                    pendingCount = pendingCount,
                    errorMessage = "Too many screenshots queued (max $maxPendingCaptures)",
                )
            }
            val id = nextId.incrementAndGet()
            val sendResult = channel.trySend(
                QueuedCapture(
                    id = id,
                    payload = payload,
                ),
            )
            if (!sendResult.isSuccess) {
                return@synchronized ScreenshotEnqueueResult(
                    accepted = false,
                    pendingCount = pendingCount,
                    errorMessage = "Screenshot queue unavailable",
                )
            }
            pendingCount += 1
            idleFlow.value = false
            ensureWorkerStartedLocked()
            stateToPublish = snapshotLocked()
            ScreenshotEnqueueResult(
                accepted = true,
                requestId = id,
                pendingCount = pendingCount,
            )
        }
        stateToPublish?.let(onStateChanged)
        return enqueueResult
    }

    suspend fun awaitIdle() {
        if (idleFlow.value) return
        idleFlow.first { it }
    }

    fun cancel() {
        val jobToCancel = synchronized(lock) {
            closed = true
            channel.close()
            pendingCount = 0
            idleFlow.value = true
            workerJob.also { workerJob = null }
        }
        jobToCancel?.cancel()
    }

    private fun ensureWorkerStartedLocked() {
        if (workerJob?.isActive == true) return
        workerJob = scope.launch {
            try {
                for (item in channel) {
                    val result = try {
                        executor(item.payload)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (error: Throwable) {
                        FrameCaptureResult(
                            success = false,
                            errorMessage = formatError(error),
                        )
                    }

                    val updatedState = synchronized(lock) {
                        pendingCount = (pendingCount - 1).coerceAtLeast(minimumValue = 0)
                        lastCompletedId = item.id
                        lastSuccess = result.success
                        lastErrorMessage = if (result.success) {
                            null
                        } else {
                            result.errorMessage?.takeIf { it.isNotBlank() } ?: "Unknown error"
                        }
                        if (pendingCount == 0) {
                            idleFlow.value = true
                        }
                        snapshotLocked()
                    }
                    onStateChanged(updatedState)
                    onCompleted(
                        item.id,
                        item.payload,
                        result,
                    )
                }
            } finally {
                val resetState = synchronized(lock) {
                    val changed = pendingCount > 0
                    pendingCount = 0
                    idleFlow.value = true
                    if (changed) snapshotLocked() else null
                }
                resetState?.let(onStateChanged)
            }
        }
    }

    private fun snapshotLocked(): ScreenshotQueueState = ScreenshotQueueState(
        pendingCount = pendingCount,
        lastCompletedId = lastCompletedId,
        lastSuccess = lastSuccess,
        lastErrorMessage = lastErrorMessage,
    )

    private class QueuedCapture<T>(
        val id: Long,
        val payload: T,
    )

    companion object {
        const val DEFAULT_MAX_PENDING_CAPTURES = 20
    }
}
