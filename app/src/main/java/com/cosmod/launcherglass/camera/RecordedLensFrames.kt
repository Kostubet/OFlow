package com.cosmod.launcherglass.camera

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import java.io.Closeable
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/** Decodes short windows in the video's presentation timebase and encoded orientation. */
internal class RecordedLensFrames : Closeable {
    private val source = MediaExtractor()
    private var decoder: MediaCodec? = null
    private var anchor = Long.MIN_VALUE
    private var lastOutputUs = -1L
    private var exhausted = false
    private val cache = LinkedHashMap<Long, RecordedLensAlignment.Frame>()
    private var width = 0
    private var height = 0

    fun open(file: File, track: RecordedVideoEncoder.Source) {
        source.setDataSource(file.path)
        source.selectTrack(track.videoIndex)
        val longestEdge = max(track.width, track.height)
        width = (320.0 * track.width / longestEdge).roundToInt()
        height = (320.0 * track.height / longestEdge).roundToInt()
        val format = source.getTrackFormat(track.videoIndex).apply {
            setInteger(MediaFormat.KEY_ROTATION, 0)
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        }
        val codec = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
        decoder = codec
        codec.configure(format, null, null, 0)
        codec.start()
    }

    fun read(timestamps: List<Long>, syncUs: Long): List<RecordedLensAlignment.Frame>? {
        val codec = checkNotNull(decoder)
        if (anchor != syncUs || timestamps.any { it <= lastOutputUs && it !in cache }) {
            if (anchor != Long.MIN_VALUE) codec.flush()
            source.seekTo(syncUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            anchor = syncUs
            lastOutputUs = -1L
            exhausted = false
            cache.clear()
        }
        val wanted = timestamps.filterNot(cache::containsKey).toHashSet()
        var lastProgress = SystemClock.elapsedRealtime()
        val info = MediaCodec.BufferInfo()
        while (wanted.isNotEmpty()) {
            var queued = 0
            while (!exhausted && queued < 4) {
                val index = codec.dequeueInputBuffer(0)
                if (index < 0) break
                val buffer = checkNotNull(codec.getInputBuffer(index)).apply { clear() }
                val size = source.readSampleData(buffer, 0)
                if (size < 0) {
                    codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    exhausted = true
                } else {
                    codec.queueInputBuffer(index, 0, size, source.sampleTime, 0)
                    source.advance()
                }
                lastProgress = SystemClock.elapsedRealtime()
                queued++
            }
            val index = codec.dequeueOutputBuffer(info, 2_000)
            if (index >= 0) {
                try {
                    val pts = info.presentationTimeUs
                    if (info.size > 0) lastOutputUs = maxOf(pts, lastOutputUs)
                    if (info.size > 0 && wanted.remove(pts)) {
                        val image = codec.getOutputImage(index) ?: return null
                        image.use { cache[pts] = sample(it) ?: return null }
                    }
                } finally {
                    codec.releaseOutputBuffer(index, false)
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                lastProgress = SystemClock.elapsedRealtime()
            }
            if (SystemClock.elapsedRealtime() - lastProgress > 2_500) return null
        }
        val result = timestamps.map { cache[it] ?: return null }
        while (cache.size > 16) cache.remove(cache.keys.first())
        return result
    }

    private fun sample(image: Image): RecordedLensAlignment.Frame? {
        val crop = image.cropRect
        if (crop.width() < width || crop.height() < height) return null
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixels = ByteArray(width * height)
        val base = buffer.position()
        val columns = IntArray(width) { x ->
            (crop.left + (2 * x + 1) * crop.width() / (2 * width)) * plane.pixelStride
        }
        for (y in 0 until height) {
            val row = base + (crop.top + (2 * y + 1) * crop.height() / (2 * height)) * plane.rowStride
            if (row + columns.last() >= buffer.limit()) return null
            for (x in columns.indices) pixels[y * width + x] = buffer.get(row + columns[x])
        }
        return RecordedLensAlignment.Frame(width, height, pixels)
    }

    override fun close() {
        try {
            decoder?.release()
        } finally {
            source.release()
        }
    }
}
