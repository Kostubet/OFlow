package com.cosmod.launcherglass.util

import kotlin.math.ceil
import kotlin.math.roundToLong

internal class WallpaperFrequency {
    private var previous: Int? = null

    fun request(current: Int): Int? {
        if (current == 1) return null
        previous = null
        if (current != 2 && current != 4 && current != 6) return null
        previous = current
        return 1
    }

    fun restore(current: Int): Int? = previous.takeIf { current == 1 }
    fun clear() { previous = null }
}

/** Uses display timestamps, avoiding millisecond rounding that drops every other frame. */
class FramePacer {
    private var next=0L
    private var period=0L
    private var lastFps=-1
    private var lastRefreshHz=0f
    fun reset(){next=0L}
    fun remainingNs(time: Long) = (next - time).coerceAtLeast(0L)
    fun ready(time:Long,fps:Int,refreshHz:Float=0f,earlyToleranceNs:Long=500_000L):Boolean {
        if(fps!=lastFps || refreshHz!=lastRefreshHz){
            period=intervalNs(fps,refreshHz)
            lastFps=fps;lastRefreshHz=refreshHz
            next=0L
        }
        if(time+earlyToleranceNs<next)return false
        next=if(next==0L || time-next>period)time+period else next+period
        return true
    }

    companion object {
        fun intervalNs(fps:Int,refreshHz:Float):Long {
            val cap=fps.coerceIn(1,240)
            if(refreshHz !in 150f..240f)return 1_000_000_000L/cap
            val steps=ceil(refreshHz.toDouble()/cap-.001).coerceAtLeast(1.0)
            return (1_000_000_000.0*steps/refreshHz).roundToLong()
        }
    }
}

/** Factory callbacks arrive after composition, with more jitter than display timestamps. */
internal class WallpaperCadence {
    private val pacer = FramePacer()

    private var lastAccepted = Long.MIN_VALUE

    fun ready(timeNs: Long, fps: Int, refreshHz: Float): Boolean {
        // At native 120 Hz the producer already paces the stream. A late callback
        // must not push the next deadline forward and discard the following frame.
        if (fps == 120 && refreshHz in 119f..121f) {
            if (lastAccepted != Long.MIN_VALUE && timeNs - lastAccepted < 1_000_000L) return false
            lastAccepted = timeNs
            pacer.reset()
            return true
        }
        lastAccepted = Long.MIN_VALUE
        // A 120 fps stream on 165 Hz needs a mixture of one- and two-tick intervals.
        return pacer.ready(timeNs, fps, if (fps == 120) 0f else refreshHz,
            earlyToleranceNs = if (fps >= 90) 2_500_000L else 500_000L)
    }

    companion object {
        fun target(economy: Boolean, balanced: Boolean, hot: Boolean): Int = when {
            economy -> 30
            balanced || hot -> 45
            else -> 120
        }
    }
}
