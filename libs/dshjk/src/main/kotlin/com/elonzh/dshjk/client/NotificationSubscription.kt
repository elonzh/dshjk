package com.elonzh.dshjk.client

import com.elonzh.dshjk.error.*
import com.elonzh.dshjk.protocol.HarnessNotification
import com.elonzh.dshjk.protocol.isAssistantStream
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.jdk9.asPublisher
import kotlinx.coroutines.time.withTimeoutOrNull
import java.time.Duration
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Eagerly registered, independently buffered stream of [HarnessNotification] items.
 *
 * Attach at most one consumer per subscription (create separate subscriptions for multiple consumers) and call [close]
 * when done. Durable native notifications are bounded by [com.elonzh.dshjk.configuration.HarnessConfig.notificationBufferCapacity]
 * and fail this subscription with [SlowConsumerException] if exhausted; live assistant stream frames share FIFO order
 * with a separate drop-on-full quota (`minOf(capacity, 256)`) so high-frequency deltas never evict durable events.
 */
class NotificationSubscription internal constructor(
    capacity: Int,
    private val filter: (HarnessNotification) -> Boolean,
    private val detach: (NotificationSubscription) -> Unit,
) : AutoCloseable {
    private val notificationSlots = Semaphore(capacity)
    private val assistantStreamSlots = Semaphore(minOf(capacity, 256))
    // Both budgets share FIFO delivery so live text precedes the recorded message.
    private val queue = Channel<HarnessNotification>(Channel.UNLIMITED, onUndeliveredElement = { slots(it).release() })
    private val closed = AtomicBoolean(false)
    internal fun push(notification: HarnessNotification) {
        if (closed.get()) return
        try {
            if (!filter(notification)) return
            val slots = slots(notification)
            if (!slots.tryAcquire()) {
                if (slots === notificationSlots) fail(SlowConsumerException())
                return
            }
            if (queue.trySend(notification).isFailure) slots.release()
        } catch (error: Throwable) { fail(error) }
    }
    private fun slots(notification: HarnessNotification) =
        if (notification.isAssistantStream) assistantStreamSlots else notificationSlots

    internal fun fail(error: Throwable) {
        if (closed.compareAndSet(false, true)) { detach(this); queue.close(error) }
    }

    /**
     * Suspends until the next matching notification arrives.
     *
     * @param timeout Optional wait limit (`>= 1 ms`). Timing out throws [RequestTimeoutException] without closing the subscription.
     */
    @JvmSynthetic suspend fun next(timeout: Duration? = null): HarnessNotification =
        if (timeout == null) receive() else {
            require(timeout >= Duration.ofMillis(1))
            withTimeoutOrNull(timeout) { receive() }
                ?: throw RequestTimeoutException("Notification wait timed out")
        }
    private suspend fun receive(): HarnessNotification = queue.receive().also { slots(it).release() }

    /** Returns the next buffered notification immediately, or `null` if the queue is currently empty. */
    fun tryNext(): HarnessNotification? = queue.tryReceive().getOrNull()?.also { slots(it).release() }

    /** Cold Kotlin [Flow] reading sequentially from this subscription until it fails or is closed. */
    @get:JvmSynthetic val events: Flow<HarnessNotification> get() = flow { while (true) emit(next()) }

    /** JDK 9 [java.util.concurrent.Flow.Publisher] view for Java consumers with reactive demand backpressure. */
    fun events(): java.util.concurrent.Flow.Publisher<HarnessNotification> = events.asPublisher(Dispatchers.IO)

    /** Blocking equivalent of [next] for Java callers. */
    @JvmName("next") @JvmOverloads
    fun nextBlocking(timeout: Duration? = null): HarnessNotification = runBlocking { next(timeout) }

    /** Detaches this subscription and discards any unread buffered notifications. */
    override fun close() {
        closed.set(true)
        detach(this)
        queue.cancel(CancellationException("Notification subscription closed"))
    }
}
