package com.cosmod.launcherglass.util

/** One queue per wallpaper session. Only the worker owns the in-flight frame. */
internal class LiveFrameQueue<T : Any>(
    private val release: (T) -> Unit,
    private val submit: (T, LiveFrameQueue<T>) -> Unit,
) {
    @Volatile var isOpen = true
        private set
    private var busy = false
    private var pending: T? = null

    fun offer(frame: T) {
        var start = false
        val discarded = synchronized(this) {
            when {
                !isOpen -> frame
                busy -> pending.also { pending = frame }
                else -> {
                    busy = true
                    start = true
                    null
                }
            }
        }
        discarded?.let(release)
        if (start) dispatch(frame)
    }

    fun close() {
        val discarded = synchronized(this) {
            isOpen = false
            pending.also { pending = null }
        }
        discarded?.let(release)
    }

    fun finished() {
        takeNext()?.let { dispatch(it) }
    }

    @Synchronized private fun takeNext(): T? {
        val next = pending
        pending = null
        busy = next != null
        return next
    }

    private fun dispatch(first: T) {
        var frame = first
        while (true) {
            try {
                submit(frame, this)
                return
            } catch (_: Throwable) {
                // The worker never took ownership if scheduling failed.
                release(frame)
                frame = takeNext() ?: return
            }
        }
    }
}
