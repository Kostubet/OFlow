package com.cosmod.launcherglass.camera

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.math.max

/** Re-encodes the video on codec surfaces while copying the original audio packets. */
internal object RecordedVideoEncoder {
    data class Source(
        val videoIndex: Int,
        val audioIndex: Int?,
        val video: MediaFormat,
        val audio: MediaFormat?,
        val width: Int,
        val height: Int,
        val rotation: Int,
        val frameRate: Int,
    )

    fun encode(
        file: File,
        destination: File,
        source: Source,
        location: Pair<Float, Float>?,
        transform: (Long) -> RecordedLensAlignment.Transform,
    ) {
        val mime = checkNotNull(source.video.getString(MediaFormat.KEY_MIME))
        val input = MediaExtractor()
        val audio = source.audioIndex?.let { MediaExtractor() }
        try {
            input.setDataSource(file.path)
            input.selectTrack(source.videoIndex)
            if (audio != null) {
                audio.setDataSource(file.path)
                audio.selectTrack(checkNotNull(source.audioIndex))
            }
            val settings = MediaFormat.createVideoFormat(mime, source.width, source.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE,
                    source.video.getInteger(MediaFormat.KEY_BIT_RATE, 16_000_000).coerceIn(8_000_000, 55_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, source.frameRate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                for (key in listOf(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.KEY_COLOR_RANGE)) {
                    if (source.video.containsKey(key)) setInteger(key, source.video.getInteger(key))
                }
            }
            val encoder = MediaCodec.createEncoderByType(mime)
            try {
                tune(encoder, settings, source)
                encoder.configure(settings, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val target = encoder.createInputSurface()
                try {
                    Frames().use { frames ->
                        frames.attach(target, source.width, source.height)
                        val decoder = MediaCodec.createDecoderByType(mime)
                        try {
                            val format = input.getTrackFormat(source.videoIndex)
                            format.setInteger(MediaFormat.KEY_ROTATION, 0)
                            tune(decoder, format, source)
                            decoder.configure(format, frames.input, null, 0)
                            decoder.start()
                            encoder.start()
                            val muxer = MediaMuxer(destination.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                            try {
                                muxer.setOrientationHint(source.rotation)
                                location?.let { (latitude, longitude) -> muxer.setLocation(latitude, longitude) }
                                pump(input, audio, decoder, encoder, frames, muxer, source, transform)
                                muxer.stop()
                            } finally {
                                muxer.release()
                            }
                        } finally {
                            decoder.release()
                        }
                    }
                } finally {
                    target.release()
                }
            } finally {
                encoder.release()
            }
        } finally {
            audio?.release()
            input.release()
        }
    }

    private fun tune(codec: MediaCodec, format: MediaFormat, source: Source) {
        val mime = format.getString(MediaFormat.KEY_MIME) ?: return
        val maxRate = runCatching {
            codec.codecInfo.getCapabilitiesForType(mime).videoCapabilities
                ?.getSupportedFrameRatesFor(source.width, source.height)?.upper
        }.getOrNull() ?: return
        if (maxRate > source.frameRate) {
            format.setInteger(MediaFormat.KEY_PRIORITY, 1)
            format.setFloat(MediaFormat.KEY_OPERATING_RATE, minOf(maxRate, 2.0 * source.frameRate).toFloat())
        }
    }

    private fun pump(
        input: MediaExtractor,
        audio: MediaExtractor?,
        decoder: MediaCodec,
        encoder: MediaCodec,
        frames: Frames,
        muxer: MediaMuxer,
        source: Source,
        transform: (Long) -> RecordedLensAlignment.Transform,
    ) {
        val audioTrack = source.audio?.let(muxer::addTrack)
        val audioBuffer = audio?.let {
            val size = source.audio?.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024) ?: 64 * 1024
            ByteBuffer.allocateDirect(max(64 * 1024, size))
        }
        val decoded = MediaCodec.BufferInfo()
        val encoded = MediaCodec.BufferInfo()
        val audioInfo = MediaCodec.BufferInfo()
        var videoTrack = -1
        var fed = false
        var end = false
        var lastProgress = SystemClock.elapsedRealtime()

        fun copyAudio(throughUs: Long) {
            if (audio == null || audioTrack == null || audioBuffer == null) return
            while (audio.sampleTime in 0..throughUs) {
                audioBuffer.clear()
                val count = audio.readSampleData(audioBuffer, 0)
                check(count > 0 && count <= audioBuffer.capacity())
                val sampleFlags = audio.sampleFlags
                check(sampleFlags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) == 0)
                val flags = if (sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                audioInfo.set(0, count, audio.sampleTime, flags)
                muxer.writeSampleData(audioTrack, audioBuffer, audioInfo)
                audio.advance()
            }
        }

        while (true) {
            var packet = encoder.dequeueOutputBuffer(encoded, if (end) 10_000 else 0)
            while (packet != MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (packet == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    check(videoTrack < 0)
                    videoTrack = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                    lastProgress = SystemClock.elapsedRealtime()
                }
                if (packet < 0) {
                    packet = encoder.dequeueOutputBuffer(encoded, 0)
                    continue
                }
                try {
                    if (encoded.size > 0 && encoded.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        check(videoTrack >= 0)
                        copyAudio(encoded.presentationTimeUs)
                        muxer.writeSampleData(videoTrack, checkNotNull(encoder.getOutputBuffer(packet)), encoded)
                    }
                    if (encoded.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        check(videoTrack >= 0)
                        copyAudio(Long.MAX_VALUE)
                        return
                    }
                } finally {
                    encoder.releaseOutputBuffer(packet, false)
                }
                lastProgress = SystemClock.elapsedRealtime()
                packet = encoder.dequeueOutputBuffer(encoded, 0)
            }
            var queued = 0
            while (!fed && queued < 4) {
                val index = decoder.dequeueInputBuffer(0)
                if (index < 0) break
                val buffer = checkNotNull(decoder.getInputBuffer(index)).apply { clear() }
                val length = input.readSampleData(buffer, 0)
                if (length < 0) {
                    decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    fed = true
                } else {
                    decoder.queueInputBuffer(index, 0, length, input.sampleTime, 0)
                    input.advance()
                }
                queued++
                lastProgress = SystemClock.elapsedRealtime()
            }
            if (!end) {
                val index = decoder.dequeueOutputBuffer(decoded, 2_000)
                if (index >= 0) {
                    val render = decoded.size > 0 && decoded.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                    decoder.releaseOutputBuffer(index, render)
                    if (render) {
                        frames.draw(decoded.presentationTimeUs, transform(decoded.presentationTimeUs))
                    }
                    if (decoded.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        encoder.signalEndOfInputStream()
                        end = true
                    }
                    lastProgress = SystemClock.elapsedRealtime()
                }
            }
            check(SystemClock.elapsedRealtime() - lastProgress < 8_000) { "Video codec stalled" }
        }
    }

    private class Frames : Closeable {
        private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private var context = EGL14.EGL_NO_CONTEXT
        private var output = EGL14.EGL_NO_SURFACE
        private var program = 0
        private var texture = 0
        private var image: SurfaceTexture? = null
        private var surface: Surface? = null
        private var width = 0
        private var height = 0
        private var positionAttribute = -1
        private var matrixUniform = -1
        private var warpUniform = -1
        private val matrix = FloatArray(16)
        private val ready = Semaphore(0)
        private val callbacks = HandlerThread("OFlow-video-frame")
        private val quad = ByteBuffer.allocateDirect(8 * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
            }

        val input: Surface get() = checkNotNull(surface)

        fun attach(target: Surface, width: Int, height: Int) {
            this.width = width
            this.height = height
            check(display != EGL14.EGL_NO_DISPLAY)
            check(EGL14.eglInitialize(display, null, 0, null, 0))
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            val configSpec = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, 0x3142, 1, EGL14.EGL_NONE,
            )
            check(EGL14.eglChooseConfig(display, configSpec, 0, configs, 0, configs.size, count, 0) && count[0] == 1)
            val config = checkNotNull(configs[0])
            context = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
            )
            check(context != EGL14.EGL_NO_CONTEXT)
            output = EGL14.eglCreateWindowSurface(display, config, target, intArrayOf(EGL14.EGL_NONE), 0)
            check(output != EGL14.EGL_NO_SURFACE)
            check(EGL14.eglMakeCurrent(display, output, output, context))
            program = program()
            GLES20.glUseProgram(program)
            positionAttribute = GLES20.glGetAttribLocation(program, "position")
            matrixUniform = GLES20.glGetUniformLocation(program, "textureMatrix")
            warpUniform = GLES20.glGetUniformLocation(program, "warp")
            val textures = IntArray(1)
            GLES20.glGenTextures(1, textures, 0)
            texture = textures[0]
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "video"), 0)
            GLES20.glViewport(0, 0, width, height)
            GLES20.glEnableVertexAttribArray(positionAttribute)
            GLES20.glVertexAttribPointer(positionAttribute, 2, GLES20.GL_FLOAT, false, 0, quad)
            check(GLES20.glGetError() == GLES20.GL_NO_ERROR)
            callbacks.start()
            image = SurfaceTexture(texture).apply {
                setDefaultBufferSize(width, height)
                setOnFrameAvailableListener({ ready.release() }, Handler(callbacks.looper))
            }
            surface = Surface(image)
        }

        fun draw(timeUs: Long, transform: RecordedLensAlignment.Transform) {
            check(ready.tryAcquire(2, TimeUnit.SECONDS)) { "Decoder did not deliver a frame" }
            val frame = checkNotNull(image)
            frame.updateTexImage()
            frame.getTransformMatrix(matrix)
            GLES20.glUniformMatrix4fv(matrixUniform, 1, false, matrix, 0)
            GLES20.glUniform3f(warpUniform, transform.scale.toFloat(),
                (transform.x * 2 / width).toFloat(), (-transform.y * 2 / height).toFloat())
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            check(EGLExt.eglPresentationTimeANDROID(display, output, timeUs * 1000))
            check(EGL14.eglSwapBuffers(display, output))
        }

        override fun close() {
            surface?.release()
            image?.release()
            if (callbacks.isAlive) callbacks.quitSafely()
            if (context == EGL14.EGL_NO_CONTEXT) return
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (output != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, output)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            // System camera can have other EGL contexts on the default display.
        }

        private fun program(): Int {
            fun compile(type: Int, source: String): Int {
                val shader = GLES20.glCreateShader(type)
                GLES20.glShaderSource(shader, source)
                GLES20.glCompileShader(shader)
                val status = IntArray(1)
                GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
                check(status[0] != 0) { GLES20.glGetShaderInfoLog(shader) }
                return shader
            }
            val vertex = compile(GLES20.GL_VERTEX_SHADER, """
                attribute vec2 position;
                uniform mat4 textureMatrix;
                uniform vec3 warp;
                varying vec2 uv;
                void main() {
                    gl_Position = vec4(position * warp.x + warp.yz, 0.0, 1.0);
                    uv = (textureMatrix * vec4(position * .5 + .5, 0.0, 1.0)).xy;
                }
            """.trimIndent())
            val fragment = compile(GLES20.GL_FRAGMENT_SHADER, """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                uniform samplerExternalOES video;
                varying vec2 uv;
                void main() { gl_FragColor = texture2D(video, uv); }
            """.trimIndent())
            val result = GLES20.glCreateProgram()
            GLES20.glAttachShader(result, vertex)
            GLES20.glAttachShader(result, fragment)
            GLES20.glLinkProgram(result)
            GLES20.glDeleteShader(vertex)
            GLES20.glDeleteShader(fragment)
            val status = IntArray(1)
            GLES20.glGetProgramiv(result, GLES20.GL_LINK_STATUS, status, 0)
            check(status[0] != 0) { GLES20.glGetProgramInfoLog(result) }
            return result
        }
    }
}
