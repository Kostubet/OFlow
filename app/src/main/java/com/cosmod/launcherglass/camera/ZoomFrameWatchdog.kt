package com.cosmod.launcherglass.camera

internal class ZoomFrameWatchdog(
    openedAt: Long,
    private val timeoutMs: Long = TIMEOUT_MS,
) {
    private var lastFrame = openedAt

    fun acceptFrame(at: Long): Boolean {
        if (at < lastFrame) return false
        lastFrame = at
        return true
    }

    fun remaining(at: Long): Long = (timeoutMs - (at - lastFrame)).coerceIn(0L, timeoutMs)

    companion object {
        const val TIMEOUT_MS = 300L
        const val PHOTO_SWITCH_TIMEOUT_MS = 750L
    }
}
