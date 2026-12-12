package com.cosmod.launcherglass.camera

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal object RecordedLensProcessor {
    private const val WINDOW_FRAMES = 4
    private const val SENSOR_SETTLE_FRAMES = 2
    private const val FADE_US = 180_000L
    private const val MAX_TIMESTAMP_ERROR_US = 1_500L

    data class Result(val applied: Int, val matched: Int)

    private data class FileStamp(val device: Long, val inode: Long, val size: Long, val modified: Long)
    private data class Correction(val timeUs: Long, val warp: RecordedLensAlignment.Transform)
    private data class Audio(val pts: List<Long>, val hash: List<Byte>)
    private data class Media(
        val source: RecordedVideoEncoder.Source,
        val pts: List<Long>,
        val syncPts: List<Long>,
        val durationUs: Long,
    )

    fun process(file: File, seams: List<Long>): Result = process(file, seams, null)

    fun process(file: File, seams: List<Long>, recorder: RecorderLensClock.Capture?): Result {
        if (seams.isEmpty() && recorder == null) return Result(0, 0)
        val original = stamp(file) ?: return Result(0, 0)
        val input = read(file) ?: return Result(0, 0)
        val mapped = if (recorder == null) seams else RecorderLensClock.map(recorder, input.pts)
        if (mapped.isEmpty()) return Result(0, 0)
        val skipped = Result(0, mapped.size)
        val source = input.source
        val corrections = RecordedLensFrames().use { frames ->
            frames.open(file, source)
            analyse(frames, input, mapped)
        }
        if (corrections.isEmpty() || stamp(file) != original) return skipped
        val originalAudio = input.source.audioIndex?.let { readAudio(file, it) ?: return skipped }
        val location = MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(file.path)
            readLocation(retriever)
        }

        val crop = corrections.maxOf { it.warp.crop(source.width, source.height) }
            .coerceAtLeast(1.0) + .002
        val temporary = File.createTempFile(".oflow-lens-", ".tmp", file.parentFile)
        try {
            var current = 0
            RecordedVideoEncoder.encode(file, temporary, source, location) { time ->
                while (current + 1 < corrections.size && corrections[current + 1].timeUs <= time) current++
                val correction = corrections[current]
                val warp = if (time < correction.timeUs || time >= correction.timeUs + FADE_US) {
                    RecordedLensAlignment.Transform.IDENTITY
                } else {
                    correction.warp.at(RecordedLensAlignment.remaining(time - correction.timeUs, FADE_US))
                }
                RecordedLensAlignment.Transform(warp.scale * crop, warp.x * crop, warp.y * crop)
            }
            val output = read(temporary) ?: return skipped
            if (!verified(input, output) || stamp(file) != original) return skipped
            val outputAudio = output.source.audioIndex?.let { readAudio(temporary, it) ?: return skipped }
            if (originalAudio != outputAudio) return skipped
            FileOutputStream(temporary, true).use { it.fd.sync() }
            if (stamp(file) != original) return skipped
            Os.rename(temporary.path, file.path)
            return Result(corrections.size, mapped.size)
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun stamp(file: File): FileStamp? = Os.lstat(file.path).takeIf {
        OsConstants.S_ISREG(it.st_mode) && it.st_size > 0
    }?.let { FileStamp(it.st_dev, it.st_ino, it.st_size, it.st_mtime) }

    private fun verified(input: Media, output: Media): Boolean =
        input.source.width == output.source.width && input.source.height == output.source.height &&
            input.source.rotation == output.source.rotation &&
            input.source.video.getString(MediaFormat.KEY_MIME) == output.source.video.getString(MediaFormat.KEY_MIME) &&
            input.source.audio?.getString(MediaFormat.KEY_MIME) == output.source.audio?.getString(MediaFormat.KEY_MIME) &&
            input.pts.size == output.pts.size &&
            input.pts.indices.all { abs(input.pts[it] - output.pts[it]) <= MAX_TIMESTAMP_ERROR_US } &&
            abs(input.durationUs - output.durationUs) <= 1_000_000L / input.source.frameRate

    private fun read(file: File): Media? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            var videoIndex = -1
            var audioIndex: Int? = null
            var video: MediaFormat? = null
            var audio: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val track = extractor.getTrackFormat(i)
                val mime = track.getString(MediaFormat.KEY_MIME) ?: return null
                when {
                    mime in setOf(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_VIDEO_HEVC) && video == null -> {
                        videoIndex = i
                        video = track
                    }
                    mime == MediaFormat.MIMETYPE_AUDIO_AAC && audio == null -> {
                        audioIndex = i
                        audio = track
                    }
                    else -> return null
                }
            }
            video ?: return null
            val width = video.getInteger(MediaFormat.KEY_WIDTH)
            val height = video.getInteger(MediaFormat.KEY_HEIGHT)
            val rotation = video.getInteger(MediaFormat.KEY_ROTATION, 0)
            if (max(width, height) !in 640..1920 || min(width, height) !in 360..1080 ||
                rotation !in setOf(0, 90, 180, 270) ||
                video.getInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                    != MediaFormat.COLOR_TRANSFER_SDR_VIDEO ||
                video.containsKey(MediaFormat.KEY_HDR_STATIC_INFO)) return null
            extractor.selectTrack(videoIndex)
            val pts = ArrayList<Long>()
            val syncPts = ArrayList<Long>()
            while (extractor.sampleTime >= 0) {
                if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0) return null
                pts += extractor.sampleTime
                if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) syncPts += extractor.sampleTime
                extractor.advance()
            }
            pts.sort()
            syncPts.sort()
            if (syncPts.isEmpty() || pts.size < 2 * WINDOW_FRAMES || pts.first() < 0 ||
                pts.zipWithNext().any { (a, b) -> b <= a }) return null
            val cadence = (1_000_000.0 * (pts.size - 1) / (pts.last() - pts.first())).roundToInt()
            if (cadence !in 24..60) return null
            val source = RecordedVideoEncoder.Source(videoIndex, audioIndex, video, audio, width, height, rotation, cadence)
            return Media(source, pts, syncPts, video.getLong(MediaFormat.KEY_DURATION))
        } finally {
            extractor.release()
        }
    }

    private fun readAudio(file: File, track: Int): Audio? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val digest = MessageDigest.getInstance("SHA-256")
            val positions = ArrayList<Long>()
            val buffer = ByteBuffer.allocateDirect(
                max(64 * 1024, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)),
            )
            while (extractor.sampleTime >= 0) {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size <= 0 || size > buffer.capacity() ||
                    extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0) return null
                buffer.position(0).limit(size)
                digest.update(buffer)
                positions += extractor.sampleTime
                extractor.advance()
            }
            return if (positions.isEmpty()) null else Audio(positions, digest.digest().toList())
        } finally {
            extractor.release()
        }
    }

    private fun analyse(
        reader: RecordedLensFrames,
        media: Media,
        seams: List<Long>,
    ): List<Correction> = buildList {
        val pts = media.pts
        val source = media.source
        val indices = seams.mapNotNull { seam ->
            val search = pts.binarySearch(seam)
            val index = if (search >= 0) search else {
                val insertion = -search - 1
                (insertion - 1..insertion).filter { it in pts.indices }
                    .minByOrNull { abs(pts[it] - seam) } ?: return@mapNotNull null
            }
            index.takeIf { abs(pts[it] - seam) <= MAX_TIMESTAMP_ERROR_US }
        }.distinct().sorted()
        for ((position, index) in indices.withIndex()) {
            val start = max(index - WINDOW_FRAMES, indices.getOrNull(position - 1) ?: 0)
            val end = min(index + WINDOW_FRAMES + SENSOR_SETTLE_FRAMES, indices.getOrNull(position + 1) ?: pts.size)
            val before = index - start
            if (before < 3 || end - index < 3) continue
            val window = pts.subList(start, end)
            if (window.zipWithNext().any { (a, b) -> b - a > 2_000_000L / source.frameRate }) continue
            val syncIndex = media.syncPts.binarySearch(window.first()).let { if (it >= 0) it else -it - 2 }
            val syncUs = media.syncPts.getOrNull(syncIndex) ?: continue
            val frames = reader.read(window, syncUs) ?: continue
            val measured = RecordedLensAlignment.seam(
                frames.subList(0, before), frames.subList(before, frames.size),
            ) ?: continue
            val warp = measured.warp
            val full = RecordedLensAlignment.Transform(warp.scale,
                warp.x * source.width / frames[0].width, warp.y * source.height / frames[0].height)
            val timeUs = pts[index + measured.delayFrames]
            val previous = lastOrNull()
            val combined = if (previous != null && timeUs - previous.timeUs < FADE_US) {
                previous.warp.at(RecordedLensAlignment.remaining(timeUs - previous.timeUs, FADE_US)).after(full)
            } else full
            if (combined.crop(source.width, source.height) in 0.0..RecordedLensAlignment.MAX_CROP) {
                add(Correction(timeUs, combined))
            }
        }
    }

    private fun readLocation(retriever: MediaMetadataRetriever): Pair<Float, Float>? {
        val raw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION) ?: return null
        val parts = Regex("([+-][0-9.]+)([+-][0-9.]+)/?").matchEntire(raw) ?: return null
        val latitude = parts.groupValues[1].toFloatOrNull() ?: return null
        val longitude = parts.groupValues[2].toFloatOrNull() ?: return null
        return (latitude to longitude).takeIf { latitude in -90f..90f && longitude in -180f..180f }
    }
}
