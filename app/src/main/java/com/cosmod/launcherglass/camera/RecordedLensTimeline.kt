package com.cosmod.launcherglass.camera

import kotlin.math.abs

/** Bridges sensor timestamps to the exact timebase used by the stock MP4 muxer. */
internal class RecordedLensTimeline(private val platformRecorder: Boolean = false) {
    private val camera = LongArray(128)
    private val video = LongArray(128)
    private var cameraIndex = 0
    private var videoIndex = 0
    private var activeId: String? = null
    private var candidateId: String? = null
    private var candidateAt = 0L
    private var lastCamera = 0L
    private var firstKeyFrameUs = -1L
    private var lastVideo = 0L
    private var matched = 0
    private var valid = true
    private val pending = ArrayList<Long>()
    private val resolved = ArrayList<Long>()
    private var recorderFrames = LongArray(if (platformRecorder) 256 else 0)
    private var recorderCount = 0

    @Synchronized
    fun capture(id: String?, timeNs: Long) {
        if (!valid || timeNs <= 0L) return
        val now = timeNs / 1000
        if (now <= lastCamera) return
        lastCamera = now
        if (platformRecorder) {
            if (recorderCount == recorderFrames.size) {
                if (recorderFrames.size >= 1_048_576) {
                    valid = false
                    return
                }
                recorderFrames = recorderFrames.copyOf(recorderFrames.size * 2)
            }
            recorderFrames[recorderCount++] = now
        } else {
            camera[cameraIndex++ % camera.size] = now
            if (video.any { it > 0 && abs(it - now) <= SAME_FRAME_US }) matched++
        }
        if (id.isNullOrEmpty()) {
            candidateId = null
            resolve()
            return
        }
        when (id) {
            activeId -> candidateId = null
            candidateId -> {
                if (activeId != null) {
                    if (pending.size + resolved.size >= MAX_TRANSITIONS) {
                        valid = false
                        return
                    }
                    pending += candidateAt
                }
                activeId = id
                candidateId = null
            }
            else -> {
                candidateId = id
                candidateAt = now
            }
        }
        resolve()
    }

    @Synchronized
    fun packet(absoluteUs: Long, baseUs: Long) {
        if (!valid || baseUs < 0 || absoluteUs < baseUs || absoluteUs <= lastVideo) return
        if (firstKeyFrameUs != -1L && firstKeyFrameUs != baseUs) {
            valid = false
            return
        }
        firstKeyFrameUs = baseUs
        video[videoIndex++ % video.size] = absoluteUs
        lastVideo = absoluteUs
        if (camera.any { it > 0 && abs(it - absoluteUs) <= SAME_FRAME_US }) matched++
        resolve()
    }

    private fun resolve() {
        if (firstKeyFrameUs < 0) return
        val iterator = pending.iterator()
        while (iterator.hasNext()) {
            val seam = iterator.next()
            if (lastVideo + SAME_FRAME_US < seam) continue
            val exact = video.minOf { if (it >= seam - SAME_FRAME_US) it else Long.MAX_VALUE }
            if (exact != Long.MAX_VALUE && exact - seam <= MAX_FRAME_SKIP_US &&
                camera.any { it > 0 && abs(exact - it) <= SAME_FRAME_US }) {
                resolved += exact - firstKeyFrameUs
                iterator.remove()
            } else if (lastVideo - seam > MAX_FRAME_SKIP_US || seam < firstKeyFrameUs) {
                iterator.remove()
            }
        }
    }

    @Synchronized
    fun invalidate() {
        valid = false
    }

    @Synchronized
    fun snapshot(): List<Long> = if (valid && matched >= 4) {
        resolved.filter { it > 0 }.distinct().sorted()
    } else emptyList()

    @Synchronized
    fun recorderSnapshot(): RecorderLensClock.Capture? = if (valid && platformRecorder && pending.isNotEmpty()) {
        RecorderLensClock.Capture(recorderFrames.copyOf(recorderCount), pending.toList())
    } else null

    private companion object {
        const val SAME_FRAME_US = 1_000L
        const val MAX_FRAME_SKIP_US = 39_000L
        const val MAX_TRANSITIONS = 96
    }
}
