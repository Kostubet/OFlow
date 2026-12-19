package com.cosmod.launcherglass.util

/** Lower the capture resolution only while frames regularly overrun their budget. */
internal class MirrorResolution {
    var scale = PREFERRED_SCALE
        private set
    private var overruns = 0
    private var samples = 0

    fun record(durationNanos: Long, budgetNanos: Long) {
        if (scale == PREFERRED_SCALE) {
            if (durationNanos > budgetNanos) overruns++
            if (++samples < 32) return
            if (overruns >= 12) scale = REDUCED_SCALE
        } else {
            if (durationNanos > budgetNanos * 3 / 4) overruns++
            if (++samples < 120) return
            if (overruns <= 6) scale = PREFERRED_SCALE
        }
        samples = 0
        overruns = 0
    }

    companion object {
        const val PREFERRED_SCALE = 0.5f
        const val REDUCED_SCALE = 0.375f
    }
}
