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
    private var firstWindow = true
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

    fun read(timestamps: List<Long>): List<RecordedLensAlignment.Frame>? {
        val codec = checkNotNull(decoder)
        if (!firstWindow) codec.flush()
        firstWindow = false
        source.seekTo(timestamps.first(), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val wanted = timestamps.toHashSet()
        val results = HashMap<Long, RecordedLensAlignment.Frame>()
        var exhausted = false
        var lastProgress = SystemClock.elapsedRealtime()
        val info = MediaCodec.BufferInfo()
        while (wanted.isNotEmpty()) {
            if (!exhausted) {
                val index = codec.dequeueInputBuffer(0)
                if (index >= 0) {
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
                }
            }
            val index = codec.dequeueOutputBuffer(info, 10_000)
            if (index >= 0) {
                try {
                    val pts = info.presentationTimeUs
                    if (info.size > 0 && wanted.remove(pts)) {
                        val image = codec.getOutputImage(index) ?: return null
                        image.use { results[pts] = sample(it) ?: return null }
                    }
                } finally {
                    codec.releaseOutputBuffer(index, false)
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                lastProgress = SystemClock.elapsedRealtime()
            }
            if (SystemClock.elapsedRealtime() - lastProgress > 2_500) return null
        }
        return timestamps.map { results[it] ?: return null }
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
