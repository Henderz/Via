package com.via.link

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Lets one thread stop what another one is doing. */
internal class Cancellation {
    private val latch = CountDownLatch(1)
    private var action: (() -> Unit)? = null

    val isCancelled get() = latch.count == 0L

    fun cancel() {
        val run = synchronized(this) {
            latch.countDown()
            action.also { action = null }
        }
        run?.invoke()
    }

    /** [action] replaces the previous one. Runs at once if already cancelled. */
    fun onCancel(action: () -> Unit) {
        synchronized(this) {
            if (!isCancelled) {
                this.action = action
                return
            }
        }
        action()
    }

    /** Waits, but stops waiting when cancelled. */
    fun sleep(ms: Long) {
        latch.await(ms, TimeUnit.MILLISECONDS)
    }
}
