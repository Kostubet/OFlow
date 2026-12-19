package com.cosmod.launcherglass.util

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.SystemClock
import com.cosmod.launcherglass.xposed.ColorDepthEffect
import com.cosmod.launcherglass.xposed.PrefsHelper
import kotlin.math.roundToInt

/** Accessed only by CosmodWallpaper's single worker, never by the UI thread. */
object GpuWallpaperBlur {
    private class Target(private val name: String, private val material: Boolean = false) {
        private var reader: ImageReader? = null
        private var renderer: HardwareRenderer? = null
        private val node = RenderNode(name)
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val destination = RectF()
        private val zoomSrcRect = Rect()
        private var effectRadius = -1f
        private var effectOpacity = -1
        private var effectTone = Int.MIN_VALUE
        private var effectVibrancy = -1
        private var effectDepthBits = -1
        private var effectDepthStage = -1
        private var effectTileMode = Shader.TileMode.CLAMP
        private var effectGlaze = 0
        private var outputWidth = 0
        private var outputHeight = 0

        fun render(
            source: Bitmap,
            width: Int,
            height: Int,
            radius: Float,
            level: Int = 50,
            vibrancy: Int = 0,
            opacity: Int = 100,
            tileMode: Shader.TileMode = Shader.TileMode.CLAMP,
            glazeArgb: Int = 0,
            zoomFactor: Float = 1f,
        ): Bitmap {
            // ColorOS UniRender supports this GPU entry point directly, while
            // a standalone ImageReader renderer can submit no output at all.
            if (hardwareBitmapMethod != null) {
                if (width != outputWidth || height != outputHeight) {
                    node.setPosition(0, 0, width, height)
                    outputWidth = width
                    outputHeight = height
                }
                record(source, width, height, radius, level, vibrancy, opacity, tileMode, glazeArgb, zoomFactor)
                return hardwareBitmapMethod.invoke(null, node, width, height) as? Bitmap
                    ?: error("GPU $name produced no hardware bitmap")
            }
            var images = reader
            if (images == null || images.width != width || images.height != height) {
                close()
                images = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3,
                    HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)
                reader = images
                renderer = HardwareRenderer().apply {
                    setSurface(images.surface)
                    setContentRoot(node)
                    setOpaque(false)
                }
                node.setPosition(0, 0, width, height)
            }
            record(source, width, height, radius, level, vibrancy, opacity, tileMode, glazeArgb, zoomFactor)
            val result = renderer!!.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            val image = images.acquireLatestImage() ?: error("GPU $name produced no image (sync=$result)")
            image.use {
                val buffer = it.hardwareBuffer ?: error("GPU $name produced no hardware buffer")
                buffer.use { hardware ->
                    val wrapped = Bitmap.wrapHardwareBuffer(hardware, ColorSpace.get(ColorSpace.Named.SRGB))
                        ?: error("Cannot wrap GPU $name buffer")
                    try {
                        // Own the GPU texture before returning the ImageReader's
                        // slot; cached folder display lists must not see it reused.
                        return wrapped.copy(Bitmap.Config.HARDWARE, false)
                            ?: error("Cannot retain GPU $name image")
                    } finally { wrapped.recycle() }
                }
            }
        }

        private fun record(
            source: Bitmap,
            width: Int,
            height: Int,
            radius: Float,
            level: Int,
            vibrancy: Int,
            opacity: Int,
            tileMode: Shader.TileMode,
            glazeArgb: Int,
            zoomFactor: Float,
        ) {
            val actualRadius = radius
            val bits = if (material) PrefsHelper.colorDepthBits else 24
            val stage = if (material) PrefsHelper.colorDepthStage else ColorDepthEffect.FINISHED_PLATE
            if (effectRadius != actualRadius || effectOpacity != opacity || effectTone != level ||
                effectVibrancy != vibrancy || effectDepthBits != bits || effectDepthStage != stage ||
                effectTileMode != tileMode || effectGlaze != glazeArgb) {
                val vivid = BackdropVibrancy.effect(vibrancy)
                val color = if (material) ColorDepthEffect.at(vivid, ColorDepthEffect.BEFORE_BLUR) else vivid
                val blur = GlassBlur.effect(actualRadius, opacity, color, tileMode)
                val glazed = if (glazeArgb != 0) {
                    val filter = PorterDuffColorFilter(glazeArgb, PorterDuff.Mode.SRC_ATOP)
                    if (blur != null) RenderEffect.createColorFilterEffect(filter, blur)
                    else RenderEffect.createColorFilterEffect(filter)
                } else blur
                val toned = ShadowTone.effect(glazed, level)
                node.setRenderEffect(if (material) ColorDepthEffect.at(toned, ColorDepthEffect.AFTER_BLUR) else toned)
                effectRadius = actualRadius
                effectOpacity = opacity
                effectTone = level
                effectVibrancy = vibrancy
                effectDepthBits = bits
                effectDepthStage = stage
                effectTileMode = tileMode
                effectGlaze = glazeArgb
            }
            val canvas = node.beginRecording(width, height)
            try {
                destination.set(0f, 0f, width.toFloat(), height.toFloat())
                if (zoomFactor > 1.001f && source.width > 2 && source.height > 2) {
                    val cropW = (source.width / zoomFactor).coerceAtLeast(1f)
                    val cropH = (source.height / zoomFactor).coerceAtLeast(1f)
                    val left = ((source.width - cropW) * 0.5f).roundToInt().coerceIn(0, source.width - 1)
                    val top = ((source.height - cropH) * 0.5f).roundToInt().coerceIn(0, source.height - 1)
                    val right = (left + cropW.roundToInt()).coerceIn(left + 1, source.width)
                    val bottom = (top + cropH.roundToInt()).coerceIn(top + 1, source.height)
                    zoomSrcRect.set(left, top, right, bottom)
                    canvas.drawBitmap(source, zoomSrcRect, destination, paint)
                } else {
                    canvas.drawBitmap(source, null, destination, paint)
                }
            } finally { node.endRecording() }
        }

        fun close() {
            renderer?.destroy()
            renderer = null
            reader?.close()
            reader = null
            node.discardDisplayList()
            effectRadius = -1f
        }
    }

    // Optional OEM GPU path; lookup failure selects ImageReader, rendering failure uses the caller's CPU fallback.
    @android.annotation.SuppressLint("BlockedPrivateApi")
    private val hardwareBitmapMethod = try {
        HardwareRenderer::class.java.getDeclaredMethod("createHardwareBitmap",
            RenderNode::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }
    } catch (_: Throwable) { null }
    // Reuse the OEM snapshot entry point for transparent, pre-rendered card materials.
    internal fun snapshot(node: RenderNode): Bitmap? =
        hardwareBitmapMethod?.invoke(null, node, node.width, node.height) as? Bitmap

    private val blurTarget = Target("CosmodBlur",true)
    private val folderTarget = Target("CherryPickFolderBlur",true)
    private val dockTarget = Target("CherryPickDockBlur")
    private val photoTarget = Target("CherryPickPhotoBlur")
    private val sampleTarget = Target("CosmodMotionSample")
    private val motionPixels = IntArray(12 * 12)
    private var count = 0
    private var elapsedMs = 0L

    fun blur(source: Bitmap, width: Int, height: Int, radius: Float): Bitmap {
        val start = SystemClock.uptimeMillis()
        val result = blurTarget.render(source, width, height, radius, PrefsHelper.blurLightening,
            PrefsHelper.blurVibrancy, opacity = PrefsHelper.iconWallpaperBlurOpacity)
        elapsedMs += SystemClock.uptimeMillis() - start
        count++
        if (count == 1 || count % 60 == 0) {
            GlassLogger.i("GpuBlur", "GPU blur active: ${width}x$height, output=${result.config}, frames=$count, avg=${elapsedMs / count}ms")
        }
        return result
    }

    fun blurFolder(source:Bitmap,width:Int,height:Int,radius:Float,level:Int,vibrancy:Int,opacity:Int)=folderTarget.render(source,width,height,radius,level,vibrancy,opacity)
    fun blurDock(source:Bitmap,width:Int,height:Int,radius:Float,opacity:Int=100)=dockTarget.render(source,width,height,radius,opacity=opacity)

    fun blurPhoto(source:Bitmap,width:Int,height:Int,radius:Float,opacity:Int=100)=photoTarget.render(source,width,height,radius,opacity=opacity)
    fun blurWithColorOs(
        source: Bitmap,
        width: Int,
        height: Int,
        sigma: Float,
        mix: Int,
        tileMode: Shader.TileMode,
        glazeArgb: Int,
        zoomFactor: Float,
        level: Int = PrefsHelper.blurLightening,
        vibrancy: Int = PrefsHelper.blurVibrancy,
        slot: Int = 0,
    ): Bitmap {
        val target = when (slot) {
            1 -> folderTarget
            2 -> dockTarget
            3 -> photoTarget
            else -> blurTarget
        }
        val start = SystemClock.uptimeMillis()
        val result = target.render(
            source = source,
            width = width,
            height = height,
            radius = sigma,
            level = level,
            vibrancy = vibrancy,
            opacity = mix,
            tileMode = tileMode,
            glazeArgb = glazeArgb,
            zoomFactor = zoomFactor,
        )
        if (slot == 0) {
            elapsedMs += SystemClock.uptimeMillis() - start
            count++
            if (count == 1 || count % 60 == 0) {
                GlassLogger.i("GpuBlur", "ColorOS GPU blur: ${width}x$height, frames=$count, avg=${elapsedMs / count}ms")
            }
        }
        return result
    }
    fun closePhoto()=photoTarget.close()

    fun fingerprint(source: Bitmap): Long {
        val thumbnail = sampleTarget.render(source, 12, 12, 0f)
        try {
            val pixels = thumbnail.copy(Bitmap.Config.ARGB_8888, false) ?: error("Cannot read motion thumbnail")
            try {
                pixels.getPixels(motionPixels, 0, 12, 0, 0, 12, 12)
                var signature = 17L
                for (pixel in motionPixels) {
                    signature = signature * 31L + (pixel and 0x00F8F8F8)
                }
                return signature
            } finally { pixels.recycle() }
        } finally { thumbnail.recycle() }
    }

    fun close() {
        blurTarget.close()
        folderTarget.close()
        dockTarget.close()
        photoTarget.close()
        sampleTarget.close()
    }
}
