package com.example.vision

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Lock-free single-slot "newest frame wins" mailbox decoupling screen capture from detection.
 * If a slow phone is still running detection, any intermediate frame replaces the unread slot
 * rather than queueing up, ensuring results are never older than one detection cycle.
 */
class LatestMailbox<T> {
    private val slot = AtomicReference<T?>(null)
    private val droppedCount = AtomicLong(0L)

    fun publish(item: T, onDiscard: ((T) -> Unit)? = null) {
        val prev = slot.getAndSet(item)
        if (prev != null) {
            droppedCount.incrementAndGet()
            onDiscard?.invoke(prev)
        }
    }

    fun takeLatest(): T? = slot.getAndSet(null)

    fun peekDroppedCount(): Long = droppedCount.get()

    fun clear(onDiscard: ((T) -> Unit)? = null) {
        val prev = slot.getAndSet(null)
        if (prev != null) {
            onDiscard?.invoke(prev)
        }
    }
}
