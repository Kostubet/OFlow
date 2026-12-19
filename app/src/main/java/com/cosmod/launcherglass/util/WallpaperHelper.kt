package com.cosmod.launcherglass.util



import android.app.WallpaperManager

import android.content.Context

import android.graphics.Bitmap

import android.graphics.BitmapFactory

import android.graphics.BitmapShader

import android.graphics.Canvas

import java.util.WeakHashMap

import android.graphics.Point

import android.os.Handler

import android.os.Looper

import android.os.SystemClock

import android.os.ParcelFileDescriptor

import android.provider.Settings

import java.util.concurrent.Executors

import android.graphics.Matrix

import android.graphics.Shader

import com.cosmod.launcherglass.xposed.PrefsHelper
import com.cosmod.launcherglass.xposed.FolderSettings
import com.cosmod.launcherglass.xposed.GlassSurface
import com.cosmod.launcherglass.xposed.KyantGlassEngine
import com.cosmod.launcherglass.xposed.NeutralBackdrop
import com.cosmod.launcherglass.xposed.PhotoWidgetMaterial
import com.cosmod.launcherglass.xposed.WidgetMaterialSettings
import com.cosmod.launcherglass.xposed.ColorDepthEffect
import com.cosmod.launcherglass.xposed.DrawerGlass

import java.io.File

import java.lang.ref.WeakReference

import kotlin.math.roundToInt



object WallpaperHelper {



    @Volatile

    var appContext: Context? = null



    @Volatile private var folderWallpaper:Bitmap?=null
    @Volatile private var widgetWallpaper:Bitmap?=null
    private data class PhotoSource(val raw:WeakReference<Bitmap>,val generation:Int,val height:Int,
                                   val radius:Float,val opacity:Int,val gpu:Boolean,val image:Bitmap)
    private var widgetSource:PhotoSource?=null
    @Volatile private var largeFolderWallpaper:Bitmap?=null
    @Volatile private var openFolderWallpaper:Bitmap?=null
    @Volatile internal var openFolderVisible=false
    private data class DrawerBlur(
        val revision: Long,
        val height: Int,
        val radius: Float,
        val opacity: Int,
    )
    @Volatile private var drawerBlur: DrawerBlur? = null
    @Volatile private var drawerBackdrop: Bitmap? = null
    private var drawerRequestPending = false
    private var drawerRetryAt = 0L

    @androidx.annotation.RequiresApi(33)
    internal fun getDrawerBackdrop(
        context: Context,
        radiusPx: Float,
        opacity: Int,
    ): Bitmap? {
        val metrics = context.resources.displayMetrics
        val height = metrics.heightPixels.coerceIn(1, 1080)
        val blur = DrawerBlur(sourceRevision, height, radiusPx * height / metrics.heightPixels.coerceAtLeast(1), opacity)
        drawerBackdrop?.takeIf { !it.isRecycled && drawerBlur == blur }?.let { return it }
        synchronized(this) {
            if (drawerBlur == blur) drawerBackdrop?.takeUnless { it.isRecycled }?.let { return it }
            if (drawerRequestPending || SystemClock.uptimeMillis() < drawerRetryAt) return drawerBackdrop?.takeUnless { it.isRecycled }
            drawerRequestPending = true
        }
        val ctx = context.applicationContext ?: context
        loader.execute {
            var sourceRaw: Bitmap? = null
            val prepared = runCatching {
                val raw = synchronized(this) { wallpaperInput?.let { it.reuse(it.key) } ?: systemSnapshot }?.takeUnless { it.isRecycled }
                    ?: loadRawWallpaper(ctx) ?: return@runCatching null
                sourceRaw = raw
                val h = minOf(raw.height, blur.height)
                val w = (raw.width.toLong() * h / raw.height).toInt().coerceAtLeast(1)
                val radius = blur.radius * h / blur.height
                if (radius <= 0f || blur.opacity == 0) return@runCatching Bitmap.createScaledBitmap(raw, w, h, true)
                runCatching { GpuWallpaperBlur.blurPhoto(raw, w, h, radius, blur.opacity) }.getOrElse {
                    val scaled = Bitmap.createScaledBitmap(raw, w, h, true)
                    val software = if (scaled.config == Bitmap.Config.HARDWARE) {
                        scaled.copy(Bitmap.Config.ARGB_8888, false)
                    } else scaled
                    try {
                        if (software == null) return@runCatching null
                        GlassBlur.bitmap(software, radius, blur.opacity)
                    } finally {
                        if (software != null && software !== scaled && software !== raw) software.recycle()
                        if (scaled !== raw && scaled !== software) scaled.recycle()
                    }
                }
            }.onFailure {
                GlassLogger.limited("DrawerGlass", "source") { "Drawer card sample unavailable: ${it.message}" }
            }.getOrNull()
            var adopted = false
            synchronized(this) {
                drawerRequestPending = false
                if (prepared == null) {
                    drawerRetryAt = SystemClock.uptimeMillis() + 500L
                } else if (drawerBlur != blur && blur.revision == sourceRevision && DrawerGlass.categoriesEnabled) {
                    drawerBlur = blur
                    if (sourceRaw?.let(::isViewportBackdrop) == true) rememberViewportImage(prepared)
                    drawerBackdrop = prepared
                    adopted = true
                }
            }
            if (!adopted && prepared != null && prepared !== sourceRaw && prepared !== systemSnapshot && !prepared.isRecycled) {
                prepared.recycle()
            }
            if (adopted) mainHandler.post { DrawerGlass.invalidateCards() }
        }
        return drawerBackdrop?.takeUnless { it.isRecycled }
    }

    @Synchronized
    internal fun clearDrawerBackdrop() {
        drawerBlur = null
        drawerBackdrop = null
        drawerRetryAt = 0L
    }

    private data class Backdrops(val icons:Bitmap?,val folder:Bitmap?,val widgets:Bitmap?,val largeFolder:Bitmap?,
        val neutral:NeutralBackdrop.Images,val openFolder:Bitmap?=null, val borrowed:Bitmap?=null,
        val viewport: Boolean = false){
        fun discard(){
            // The widget cache can still reference a texture also used by
            // the dock or indicator.
            val released=hashSetOf<Bitmap>()
            borrowed?.let(released::add)
            widgets?.let(released::add)
            for(image in listOfNotNull(icons,folder,largeFolder,openFolder)) {
                if(released.add(image))image.recycle()
            }
            neutral.discard(released)
        }
    }

    fun getWidgetWallpaper(context:Context):Bitmap? {
        val shared=getBlurredWallpaper(context)
        return widgetWallpaper?.takeUnless {it.isRecycled} ?: shared
    }

    private fun widgetBackdrop(raw:Bitmap,settings:WidgetMaterialSettings,live:Boolean,
        renderGpu:((Int,Int,Float,Int)->Bitmap)?=null):Bitmap? {
        if(!settings.enabled)return null
        val h = minOf(raw.height, 1080, PerformancePolicy.wallpaperHeightLimit(live, settings.radius))
        val w=(raw.width.toFloat()*h/raw.height).roundToInt().coerceAtLeast(1)
        val radius=settings.radius*(h/800f)*(if(settings.liquid).28f else 1f)
        val opacity=KyantGlassEngine.optics(GlassSurface.WIDGETS).blur.opacity
        val gpu=PrefsHelper.gpuEffects
        val generation=raw.generationId
        widgetSource?.takeIf {it.raw.get()===raw && it.generation==generation && it.height==h &&
            it.radius==radius && it.opacity==opacity && it.gpu==gpu && !it.image.isRecycled}?.let {return it.image}
        val accelerated=if(gpu)runCatching {
            renderGpu?.invoke(w,h,radius,opacity) ?: GpuWallpaperBlur.blurPhoto(raw,w,h,radius,opacity)
        }.getOrNull()else null
        val image=accelerated ?: run {
            val scaled=Bitmap.createScaledBitmap(raw,w,h,true)
            val input=if(scaled.config==Bitmap.Config.HARDWARE)scaled.copy(Bitmap.Config.ARGB_8888,false)else scaled
            try {
                if(input==null)return null
                GlassBlur.bitmap(input,radius,opacity)
            }finally{
                if(input!=null && input!==raw && input!==scaled)input.recycle()
                if(scaled!==raw)scaled.recycle()
            }
        }
        widgetSource=PhotoSource(WeakReference(raw),generation,h,radius,opacity,gpu,image)
        return image
    }
    fun getFolderWallpaper(context:Context?=null,large:Boolean=false):Bitmap? {
        val shared=getBlurredWallpaper(context)
        if(large)largeFolderWallpaper?.takeUnless {it.isRecycled}?.let {return it}
        return folderWallpaper?.takeUnless {it.isRecycled} ?: shared
    }
    internal fun getOpenFolderWallpaper(context: Context): Bitmap? {
        getBlurredWallpaper(context)
        return openFolderWallpaper?.takeUnless { it.isRecycled }
    }
    @Volatile private var liveRawBackdrop: Bitmap? = null
    // A callback may publish the next frame while pre-draw still holds the previous one.
    @Volatile private var previousRawBackdrop: WeakReference<Bitmap>? = null
    internal fun isRawLiveBackdrop(bitmap: Bitmap?): Boolean =
        bitmap != null && (bitmap === liveRawBackdrop || bitmap === previousRawBackdrop?.get())

    private val viewportImages = WeakHashMap<Bitmap, Boolean>()

    internal fun isViewportBackdrop(bitmap: Bitmap): Boolean =
        isRawLiveBackdrop(bitmap) || bitmap === systemSnapshot || synchronized(viewportImages) {
            viewportImages.containsKey(bitmap)
        }

    private fun rememberViewportImage(bitmap: Bitmap) {
        synchronized(viewportImages) { viewportImages[bitmap] = true }
    }

    private fun publishBackdrops(candidate:Backdrops, coalesced: Boolean = false, rawLive: Bitmap? = null){
        if (candidate.viewport) {
            val images = listOfNotNull(candidate.icons, candidate.folder, candidate.widgets, candidate.largeFolder,
                candidate.openFolder, candidate.neutral.dock, candidate.neutral.indicator)
            synchronized(viewportImages) { for (image in images) viewportImages[image] = true }
        }
        previousRawBackdrop = liveRawBackdrop?.let { WeakReference(it) }
        liveRawBackdrop = rawLive
        openFolderWallpaper=candidate.openFolder
        largeFolderWallpaper=candidate.largeFolder
        blurredWallpaper=candidate.icons
        folderWallpaper=candidate.folder
        val neutralChange = NeutralBackdrop.publish(candidate.neutral, notify = !coalesced)
        val widgetsChanged = candidate.widgets!==widgetWallpaper
        if (widgetsChanged) widgetWallpaper = candidate.widgets
        if (coalesced) {
            if (neutralChange.dockChanged) pendingDockChanged = true
            if (neutralChange.indicatorChanged) pendingIndicatorChanged = true
            if (widgetsChanged) pendingWidgetsChanged = true
        } else if (widgetsChanged) {
            mainHandler.post {PhotoWidgetMaterial.onBackdropChanged()}
        }
    }
    fun getNeutralWallpaper(context:Context?=null):Bitmap? {
        getBlurredWallpaper(context)
        return NeutralBackdrop.image
    }
    fun getIndicatorWallpaper(context:Context):Bitmap? {
        getBlurredWallpaper(context)
        return NeutralBackdrop.indicatorImage?.takeUnless {it.isRecycled}
    }

    private fun folderBackdrop(raw:Bitmap,w:Int,h:Int,radius:Float,options:FolderSettings.Processing,opacity:Int):Bitmap? {
        val gpuImage=if(PrefsHelper.gpuEffects)try {
            val input=if(android.os.Build.VERSION.SDK_INT<33)BackdropVibrancy.applyCpu(raw,options.vibrancy)else raw
            val gpu=try {GpuWallpaperBlur.blurFolder(input,w,h,radius,options.lightening,options.vibrancy,opacity)}finally{if(input!==raw)input.recycle()}
            if(ShadowTone.gpuSupported)gpu else ShadowTone.applyCpu(gpu,options.lightening).also {if(it!==gpu)gpu.recycle()}
        }catch(t:Throwable){
            GlassLogger.e("FolderMaterial","Folder GPU processing unavailable; using CPU",t)
            null
        }else null
        val image=gpuImage ?: run {
            val scaled=Bitmap.createScaledBitmap(raw,w,h,true)
            val software=if(scaled.config==Bitmap.Config.HARDWARE)scaled.copy(Bitmap.Config.ARGB_8888,false) ?: return null else scaled
            val vivid=BackdropVibrancy.applyCpu(software,options.vibrancy)
            val input=ColorDepthEffect.atCpu(vivid,ColorDepthEffect.BEFORE_BLUR)
            val actualRadius=radius
            val blurred=GlassBlur.bitmap(input,actualRadius,opacity)
            val toned=ShadowTone.applyCpu(blurred,options.lightening)
            val output=ColorDepthEffect.atCpu(toned,ColorDepthEffect.AFTER_BLUR)
            if(toned!==blurred && output!==toned)toned.recycle()
            if(output!==blurred)blurred.recycle()
            if(input!==vivid)input.recycle()
            if(vivid!==software)vivid.recycle()
            if(software!==raw)software.recycle()
            if(scaled!==raw && scaled!==software)scaled.recycle()
            output
        }
        return image
    }
    @Volatile private var blurredWallpaper: Bitmap? = null

    @Volatile

    private var cachedBlurRadius: Int = -1

    private val loader = Executors.newSingleThreadExecutor { runnable ->

        Thread(runnable, "CosmodWallpaper").apply { isDaemon = true }

    }

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var isReloading = false

    @Volatile private var sourceRevision = 0L

    @Volatile private var cachedRevision = -1L
    @Volatile private var appearanceReloadAt = 0L

    private data class WallpaperInputKey(
        val wallpaperId: Int, val width: Int, val height: Int, val scroll: Float, val systemEffect: Boolean,
    )
    private class WallpaperInput(val key: WallpaperInputKey, bitmap: Bitmap) {
        private val image = WeakReference(bitmap)
        private val generation = bitmap.generationId

        fun reuse(key: WallpaperInputKey?): Bitmap? = image.get()?.takeIf {
            this.key == key && !it.isRecycled && generation == it.generationId
        }
    }
    private var wallpaperInput: WallpaperInput? = null
    private val reloadAppearanceBackdrop = Runnable {
        synchronized(this) { appContext?.let(::requestLoad) }
    }

    @Volatile private var retryAfterMs = 0L

    private var launcherWallpaper: WeakReference<Bitmap>? = null
    private var launcherGeneration = 0

    @Volatile private var systemSnapshot: Bitmap? = null

    @Volatile private var snapshotTimeMs = 0L

    private var logCount = 0

    @Volatile private var liveFrameSignature: Long? = null

    private var livePublishSerial=0L

    private val softwareSnapshots = WeakHashMap<Bitmap, Bitmap>()

    private var gpuFailureLogged = false



    @Volatile private var lastLiveFingerprint = 0L
    @Volatile private var fingerprintIntervalMs = 240L
    private var pendingDockChanged = false
    private var pendingIndicatorChanged = false
    private var pendingWidgetsChanged = false
    private var notificationQueued = false
    private val notifyWallpaperFrame=Runnable {
        val dockChanged: Boolean
        val indicatorChanged: Boolean
        val widgetsChanged: Boolean
        synchronized(this) {
            notificationQueued = false
            dockChanged = pendingDockChanged; pendingDockChanged = false
            indicatorChanged = pendingIndicatorChanged; pendingIndicatorChanged = false
            widgetsChanged = pendingWidgetsChanged; pendingWidgetsChanged = false
        }
        if (!PrefsHelper.enabled) return@Runnable
        if (dockChanged) com.cosmod.launcherglass.xposed.DockMaterial.onBackdropChanged()
        if (indicatorChanged) com.cosmod.launcherglass.xposed.PageIndicatorGlass.onBackdropChanged()
        if (widgetsChanged) PhotoWidgetMaterial.onBackdropChanged(liveFrame = true)
        if(((LiveBlurEngine.isResumed && !LiveBlurEngine.isAppLaunchInProgress) ||
                com.cosmod.launcherglass.xposed.NativeSurfaceLive.active))refreshLiveFrame()
    }
    fun resetLiveFrameSignature() {
        lastLiveFingerprint = 0L
        fingerprintIntervalMs = 240L
        liveFrameSignature = null
    }

    internal fun canUseDirectRawLiveBackdrop(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 33 || !PrefsHelper.gpuEffects ||
            (PrefsHelper.colorDepthBits < 24 && PrefsHelper.colorDepthStage <= ColorDepthEffect.AFTER_BLUR)
        ) return false
        // Both OFlow and the optical overlay on a compositor blur sample the
        // latest frame. Never block all surfaces on one native lens.
        return true
    }

    /** A frame transferred by the mirror is consumed even if publication is rejected. */
    internal fun publishRawLiveFrame(
        frame: Bitmap,
        movingWallpaper: Boolean,
        valid: () -> Boolean,
        finished: (Long?) -> Unit,
        takeOwnership: Boolean = false,
    ): Boolean {
        if (!canUseDirectRawLiveBackdrop()) {
            if (takeOwnership) frame.recycle()
            return false
        }
        if (!valid() || !PrefsHelper.enabled || !PrefsHelper.wallpaperEffectsEnabled ||
            (!LiveBlurEngine.isResumed && !com.cosmod.launcherglass.xposed.NativeSurfaceLive.active) ||
            (LiveBlurEngine.isAppLaunchInProgress && !com.cosmod.launcherglass.xposed.NativeSurfaceLive.active)
        ) {
            if (takeOwnership) frame.recycle()
            return false
        }
        val copy = if (takeOwnership) frame else {
            (if (frame.config == Bitmap.Config.HARDWARE) runCatching {
                frame.hardwareBuffer.use { Bitmap.wrapHardwareBuffer(it, frame.colorSpace) }
            }.getOrNull() else null)
                ?: runCatching { frame.copy(Bitmap.Config.HARDWARE, false) }.getOrNull()
                ?: return false
        }

        var retained = false
        var runImmediate = false
        try {
            val icons = if (PrefsHelper.iconsNeedWallpaper) copy else null
            val folders = if (PrefsHelper.foldersNeedWallpaper) copy else null
            val largeFolders = folders // Large folders sample the same frame with their own lens parameters.
            val widgets = if (PrefsHelper.widgetsNeedWallpaper) copy else null
            val neutral = NeutralBackdrop.Images(
                dock = copy.takeIf {
                    com.cosmod.launcherglass.xposed.DockMaterial.hasAttachedSurface && PrefsHelper.dockNeedsWallpaper
                },
                indicator = copy.takeIf {
                    com.cosmod.launcherglass.xposed.PageIndicatorGlass.hasAttachedIndicator && PrefsHelper.indicatorNeedsWallpaper
                },
                cached = true,
            )
            val open = if (openFolderVisible && FolderSettings.openStyle != null) copy else null
            val candidate = Backdrops(icons, folders, widgets, largeFolders, neutral, open, copy)
            val radius = PrefsHelper.blurRadius.coerceIn(0, 50)
            synchronized(this) {
                if (valid() && PrefsHelper.enabled &&
                    ((LiveBlurEngine.isResumed && !LiveBlurEngine.isAppLaunchInProgress) ||
                        com.cosmod.launcherglass.xposed.NativeSurfaceLive.active)
                ) {
                    systemSnapshot = copy
                    snapshotTimeMs = SystemClock.uptimeMillis()
                    retained = true
                    publishBackdrops(candidate, coalesced = true, rawLive = copy)
                    cachedBlurRadius = radius
                    cachedRevision = sourceRevision
                    livePublishSerial++
                    runImmediate = Looper.myLooper() == Looper.getMainLooper()
                    if (runImmediate) {
                        mainHandler.removeCallbacks(notifyWallpaperFrame)
                        notificationQueued = false
                    } else if (!notificationQueued) {
                        notificationQueued = mainHandler.postAtFrontOfQueue(notifyWallpaperFrame)
                    }
                } else {
                    candidate.discard()
                }
            }
            if (!retained) return true
            if (runImmediate) notifyWallpaperFrame.run()

            val now = SystemClock.uptimeMillis()
            if (!movingWallpaper && (PrefsHelper.idlePause || PerformancePolicy.economy) &&
                now - lastLiveFingerprint >= fingerprintIntervalMs && copy.config == Bitmap.Config.HARDWARE
            ) {
                val probeCopy = runCatching {
                    copy.hardwareBuffer.use { Bitmap.wrapHardwareBuffer(it, copy.colorSpace) }
                }.getOrNull()
                if (probeCopy != null) {
                    lastLiveFingerprint = now
                    loader.execute {
                        var sig: Long? = null
                        try {
                            if (valid() && !probeCopy.isRecycled) {
                                sig = runCatching { GpuWallpaperBlur.fingerprint(probeCopy) }.onFailure {
                                    GlassLogger.limited("WallpaperHelper", "live-fingerprint") { "Live wallpaper motion probe unavailable" }
                                }.getOrNull()
                                if (sig != null) {
                                    fingerprintIntervalMs = if (sig == liveFrameSignature) 240L
                                    else minOf(3000L, fingerprintIntervalMs * 2L)
                                    liveFrameSignature = sig
                                }
                            }
                        } finally {
                            if (!probeCopy.isRecycled) probeCopy.recycle()
                            finished(sig)
                        }
                    }
                }
            }
            return true
        } finally {
            if (!retained && !copy.isRecycled) copy.recycle()
        }
    }



    fun processLiveFrame(frame: Bitmap, movingWallpaper: Boolean, valid:()->Boolean, finished: (Long?) -> Unit) {

        loader.execute {

            var signature: Long? = null

            var retained = false

            try {

                if (!valid() || !PrefsHelper.enabled || !PrefsHelper.wallpaperEffectsEnabled ||
                    (!LiveBlurEngine.isResumed && !com.cosmod.launcherglass.xposed.NativeSurfaceLive.active) ||

                    (LiveBlurEngine.isAppLaunchInProgress && !com.cosmod.launcherglass.xposed.NativeSurfaceLive.active)) return@execute

                val now = SystemClock.uptimeMillis()
                // The thumbnail reads GPU pixels back to the CPU. Back off probes
                // while a live wallpaper is actively animating to avoid stalling the GPU pipeline.
                if (!movingWallpaper && (PrefsHelper.idlePause || PerformancePolicy.economy) &&
                    now - lastLiveFingerprint >= fingerprintIntervalMs
                ) {
                    lastLiveFingerprint = now
                    signature = runCatching {GpuWallpaperBlur.fingerprint(frame)}.onFailure {
                        GlassLogger.limited("WallpaperHelper","live-fingerprint") {"Live wallpaper motion probe unavailable"}
                    }.getOrNull()
                    if (signature != null) {
                        fingerprintIntervalMs = if (signature == liveFrameSignature) 240L
                        else minOf(3000L, fingerprintIntervalMs * 2L)
                    }
                }

                val radius = PrefsHelper.blurRadius.coerceIn(0, 50)

                val revision = synchronized(this) { sourceRevision }

                if (signature == null || signature != liveFrameSignature || cachedBlurRadius != radius || cachedRevision != revision) {

                    val candidate = if (appContext != null) loadAndBlurWallpaper(radius, frame, live = true) else null

                    if (candidate != null) synchronized(this) {

                        if (valid() && revision == sourceRevision && radius == PrefsHelper.blurRadius.coerceIn(0, 50) &&
                            PrefsHelper.enabled && ((LiveBlurEngine.isResumed && !LiveBlurEngine.isAppLaunchInProgress) || com.cosmod.launcherglass.xposed.NativeSurfaceLive.active)) {

                            systemSnapshot = frame

                            snapshotTimeMs = SystemClock.uptimeMillis()

                            retained = true

                            publishBackdrops(candidate, coalesced = true)

                            cachedBlurRadius = radius

                            cachedRevision = revision

                            if (signature != null) liveFrameSignature = signature

                            livePublishSerial++

                            // Do not move an already scheduled dispatch to the back of a busy queue.
                            if (!notificationQueued) notificationQueued = mainHandler.post(notifyWallpaperFrame)

                        } else candidate.discard()

                    }

                }

            } catch (t: Throwable) {

                GlassLogger.e("WallpaperHelper", "Failed to process live wallpaper frame", t)

            } finally {

                if (!retained && !frame.isRecycled) frame.recycle()

                finished(signature)

            }

        }

    }



    private fun refreshLiveFrame() {

        LiveBlurEngine.onWallpaperFrameReady()

    }



    fun forCanvas(bitmap: Bitmap, canvas: Canvas?): Bitmap {

        if (canvas == null || canvas.isHardwareAccelerated) return bitmap
        return forSoftwareCanvas(bitmap) ?: bitmap
    }

    internal fun forSoftwareCanvas(bitmap: Bitmap): Bitmap? {
        if (bitmap.isRecycled) return null
        if (bitmap.config != Bitmap.Config.HARDWARE) return bitmap
        synchronized(softwareSnapshots){softwareSnapshots[bitmap]?.takeUnless {it.isRecycled}?.let {return it}}
        val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        if (isViewportBackdrop(bitmap)) rememberViewportImage(copy)
        synchronized(softwareSnapshots){softwareSnapshots[bitmap]=copy}
        return copy

    }



    @Volatile private var processingActive=false
    private var photoProcessingActive=false
    fun onProcessingSettingsChanged() {

        val active=PrefsHelper.enabled && PrefsHelper.wallpaperEffectsEnabled
        val photoActive=PrefsHelper.enabled && PrefsHelper.widgetGlassEnabled
        if(photoProcessingActive && !photoActive){
            widgetWallpaper=null
            loader.execute {
                widgetSource=null
                GpuWallpaperBlur.closePhoto()
            }
        }
        photoProcessingActive=photoActive
        if(processingActive && !active){
            synchronized(this){
                sourceRevision++
                cachedRevision=-1
                blurredWallpaper=null
                folderWallpaper=null
                largeFolderWallpaper=null
                openFolderWallpaper=null
                widgetWallpaper=null
                systemSnapshot=null
                liveRawBackdrop=null
                snapshotTimeMs=0L
                wallpaperInput=null
            }
            synchronized(softwareSnapshots){softwareSnapshots.clear()}
            loader.execute {
                GpuWallpaperBlur.close()
            }
        }
        processingActive=active

    }



    @Synchronized

    fun invalidate() {

        // Keep the last completed bitmap until its replacement is ready. Display

        // lists may still reference it, so never recycle a published wallpaper.

        sourceRevision++

        retryAfterMs = 0L
        appearanceReloadAt = 0L
        wallpaperInput = null
        mainHandler.removeCallbacks(reloadAppearanceBackdrop)

        appContext?.let { requestLoad(it) }
        if (android.os.Build.VERSION.SDK_INT >= 33 && DrawerGlass.categoriesEnabled)
            mainHandler.post { DrawerGlass.invalidateCards() }

    }



    @Synchronized
    fun invalidateForAppearance() {
        // Keep the currently published blur available during a burst of style changes.
        sourceRevision++
        retryAfterMs = 0L
        appearanceReloadAt = SystemClock.uptimeMillis() + 96L
        mainHandler.removeCallbacks(reloadAppearanceBackdrop)
        mainHandler.postAtTime(reloadAppearanceBackdrop, appearanceReloadAt)
    }



    @Synchronized

    fun onSystemWallpaperChanged() {

        launcherWallpaper = null

        systemSnapshot = null

        snapshotTimeMs = 0L

        invalidate()

        LiveBlurEngine.resetWallpaperOffsets()
        LauncherWallpaperCapture.onWallpaperChanged()
        mainHandler.post { LauncherWallpaperCapture.startMotionWatch() }

    }



    fun hasSystemWallpaperEffect(context: Context): Boolean = try {

        Settings.Secure.getInt(context.contentResolver, "is_desktop_wallpaper_blur_enable", 0) != 0 ||

            Settings.Secure.getInt(context.contentResolver, "com.oplus.wallpapers.isLauncherEffectWallpaper", 0) != 0 ||

            WallpaperManager.getInstance(context).wallpaperInfo != null

    } catch (_: Throwable) { false }



    // This API opens the system's wallpaper-only screenshot. It neither hides

    // launcher surfaces nor captures icons, unlike a full-screen screenshot.

    fun readSystemSnapshot(context: Context, fresh: Boolean = false, maxSide: Int = 0): Bitmap? {

        val cached = systemSnapshot?.takeUnless { it.isRecycled }

        if (Looper.myLooper() == Looper.getMainLooper()) {

            return cached?.copy(Bitmap.Config.ARGB_8888, false)

        }

        if (!fresh && cached != null && SystemClock.uptimeMillis() - snapshotTimeMs < 500L) {

            return cached.copy(Bitmap.Config.ARGB_8888, false)

        }

        return try {

            val managerClass = Class.forName("android.app.OplusWallpaperManager")

            val manager = managerClass.getDeclaredConstructor().newInstance()

            val userClass = Class.forName("android.os.UserHandle")

            val userId = userClass.getDeclaredMethod("myUserId").invoke(null) as Int

            val descriptor = managerClass.getMethod("getWallpaperScreenShot", Int::class.javaPrimitiveType)

                .invoke(manager, userId) as? ParcelFileDescriptor

            descriptor?.use {

                val options = BitmapFactory.Options()
                if (maxSide > 0) {
                    options.inJustDecodeBounds = true
                    BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, options)
                    options.inSampleSize = Integer.highestOneBit((maxOf(options.outWidth, options.outHeight) / maxSide).coerceAtLeast(1))
                    options.inJustDecodeBounds = false
                    runCatching { android.system.Os.lseek(it.fileDescriptor, 0L, android.system.OsConstants.SEEK_SET) }
                }
                BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, options)
                    ?.takeUnless { bitmap -> bitmap.isRecycled }

            } ?: LauncherWallpaperCapture.capture(context)

        } catch (t: Throwable) {

            if (logCount < 3) GlassLogger.i("WallpaperHelper", "System screenshot unavailable: ${t.javaClass.simpleName}")

            LauncherWallpaperCapture.capture(context)

        }

    }



    @Synchronized

    fun onLauncherWallpaper(bitmap: Bitmap) {

        if (bitmap.isRecycled) return

        if (launcherWallpaper?.get() === bitmap && launcherGeneration == bitmap.generationId) return
        launcherGeneration = bitmap.generationId
        launcherWallpaper = WeakReference(bitmap)
        systemSnapshot = null
        snapshotTimeMs = 0L

        invalidate()

        LiveBlurEngine.resetWallpaperOffsets()
        LauncherWallpaperCapture.onWallpaperChanged()
        mainHandler.post { LauncherWallpaperCapture.startMotionWatch() }

    }



    @Synchronized

    fun onLauncherWindowReady() {

        if (!hasBackdropForActiveEffects() || cachedRevision != sourceRevision ||

            cachedBlurRadius != PrefsHelper.blurRadius.coerceIn(0, 50)) {

            sourceRevision++

            retryAfterMs = 0L

            appContext?.let { requestLoad(it) }

        }

    }



    fun getBlurredWallpaper(context: Context? = null): Bitmap? {
        val ctx = context ?: appContext ?: return blurredWallpaper?.takeUnless { it.isRecycled }
        if (appContext == null) appContext = ctx.applicationContext ?: ctx
        val current = blurredWallpaper?.takeUnless { it.isRecycled }
        if (current != null &&
            cachedRevision == sourceRevision &&
            cachedBlurRadius == PrefsHelper.blurRadius.coerceIn(0, 50) &&
            appearanceReloadAt == 0L &&
            !isReloading &&
            hasBackdropForActiveEffects()
        ) {
            return current
        }
        requestLoad(ctx)
        return blurredWallpaper?.takeUnless { it.isRecycled }
    }



    private fun requestLoad(context: Context) {

        if (!PrefsHelper.enabled || !PrefsHelper.wallpaperEffectsEnabled) return

        val radius = PrefsHelper.blurRadius.coerceIn(0, 50)
        val revision: Long
        val liveSerial: Long
        val appearanceReload: Boolean
        val previousInput: WallpaperInput?
        synchronized(this) {
            if (isReloading || SystemClock.uptimeMillis() < maxOf(retryAfterMs, appearanceReloadAt) ||
                (cachedRevision == sourceRevision && cachedBlurRadius == radius && hasBackdropForActiveEffects())
            ) return
            isReloading = true
            revision = sourceRevision
            liveSerial = livePublishSerial
            appearanceReload = appearanceReloadAt != 0L
            previousInput = wallpaperInput.takeIf { appearanceReload }
        }
        val scroll = LiveBlurEngine.wallpaperScrollRatio

        val ctx = context.applicationContext ?: context

        loader.execute {
            val systemEffect = hasSystemWallpaperEffect(ctx)
            val key = staticWallpaperInputKey(ctx, scroll, systemEffect)
            // ColorOS enables the effect flag for static depth wallpapers too. After
            // a fresh wallpaper frame or while the desktop is moving, recapture it.
            val retained = previousInput?.reuse(key)?.takeIf {
                !systemEffect || it === systemSnapshot && !LiveBlurEngine.hasRecentMotion
            }
            val raw = retained ?: runCatching { loadRawWallpaper(ctx, systemEffect) }
                .onFailure { GlassLogger.limited("WallpaperHelper", "wallpaper-input") { "Wallpaper capture failed: $it" } }
                .getOrNull()
            // A rapid style change can supersede this request during wallpaper capture.
            val current = synchronized(this) { revision == sourceRevision && liveSerial == livePublishSerial }
            val candidate = if (raw != null && current) loadAndBlurWallpaper(radius, raw, live = false,
                reuseStatic = key != null) else null

            var published = false
            var discardedCandidate: Backdrops? = null
            var shouldRetry = false

            synchronized(this) {

                isReloading = false

                if (PrefsHelper.enabled && PrefsHelper.wallpaperEffectsEnabled && revision == sourceRevision &&
                    radius == PrefsHelper.blurRadius.coerceIn(0, 50) && liveSerial==livePublishSerial) {

                    if (candidate != null) {

                        publishBackdrops(candidate)
                        wallpaperInput = if (key != null && raw != null) WallpaperInput(key, raw) else null
                        appearanceReloadAt = 0L
                        retryAfterMs=if(hasBackdropForActiveEffects())0L else SystemClock.uptimeMillis()+2000L

                        cachedBlurRadius = radius

                        cachedRevision = revision

                        published = true

                    } else {

                        retryAfterMs = SystemClock.uptimeMillis() + 2000L

                    }

                } else {

                    discardedCandidate = candidate
                    shouldRetry = true

                }

            }

            discardedCandidate?.discard()
            if (shouldRetry) requestLoad(ctx)

            if (published) mainHandler.post {

                val streaming = com.cosmod.launcherglass.xposed.NativeSurfaceLive.active
                if (PrefsHelper.enabled && ((LiveBlurEngine.isResumed && !LiveBlurEngine.isAppLaunchInProgress) || streaming)) {
                    if (appearanceReload && PrefsHelper.gpuEffects && !streaming &&
                        !LiveBlurEngine.deferWorkspaceSampling) {
                        // Refresh the sampler textures after a style change without forcing all
                        // launcher items to re-record their display lists again.
                        LiveBlurEngine.onWallpaperFrameReady()
                    } else {
                        LiveBlurEngine.invalidate()
                    }
                }

            }

        }

    }

    private fun hasBackdropForActiveEffects()=
        (!PrefsHelper.iconsNeedWallpaper || blurredWallpaper?.isRecycled == false) &&
            (!PrefsHelper.foldersNeedWallpaper || folderWallpaper?.isRecycled == false || blurredWallpaper?.isRecycled == false) &&
            (!openFolderVisible || FolderSettings.openStyle == null || openFolderWallpaper?.isRecycled == false) &&
            (!PrefsHelper.widgetsNeedWallpaper || widgetWallpaper?.isRecycled == false) &&
            (!PrefsHelper.dockNeedsWallpaper || NeutralBackdrop.image?.isRecycled == false) &&
            (!PrefsHelper.indicatorNeedsWallpaper || NeutralBackdrop.indicatorImage?.isRecycled == false)


    // The launcher uses its own wallpaper access. If Android rejects it, use the snapshot below.
    @android.annotation.SuppressLint("MissingPermission")
    internal fun getPickerWallpaper(context: Context): Bitmap? {
        val maxSide = maxOf(context.resources.displayMetrics.widthPixels,
            context.resources.displayMetrics.heightPixels).coerceIn(1920, 3072)
        val manager = WallpaperManager.getInstance(context)
        // ColorOS also sets its wallpaper-effect flag for static depth wallpapers.
        // The editor's effect frame is often lower resolution than the static crop.
        if (runCatching { manager.wallpaperInfo == null }.getOrDefault(false)) {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching {
                manager.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)?.use {
                    BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, options)
                    if (options.outWidth > 0 && options.outHeight > 0) {
                        options.inSampleSize = Integer.highestOneBit(
                            (maxOf(options.outWidth, options.outHeight) / maxSide).coerceAtLeast(1))
                        options.inJustDecodeBounds = false
                        runCatching { android.system.Os.lseek(it.fileDescriptor, 0L, android.system.OsConstants.SEEK_SET) }
                        BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, options)
                    } else null
                }
            }.getOrNull()?.let(::forSoftwareCanvas)?.let { image ->
                image.prepareToDraw()
                GlassLogger.i("DesktopAppearance", "Eyedropper uses static wallpaper ${image.width}x${image.height}")
                return image
            }
        }
        val bitmap = readSystemSnapshot(context, fresh = true, maxSide = maxSide)
            ?: loadRawWallpaper(context) ?: return null
        return forSoftwareCanvas(bitmap)?.also {
            it.prepareToDraw()
            GlassLogger.i("DesktopAppearance", "Eyedropper uses wallpaper snapshot ${it.width}x${it.height}")
        }
    }

    fun getRawScaledWallpaper(context: Context): Bitmap? {

        val raw = loadRawWallpaper(context) ?: return null

        val targetH = 800

        val targetW = ((raw.width.toFloat() / raw.height.toFloat()) * targetH).roundToInt().coerceAtLeast(360)

        return Bitmap.createScaledBitmap(raw, targetW, targetH, true)

    }



    @Synchronized

    fun getShader(context: Context, screenWidth: Int, screenHeight: Int, screenX: Int, screenY: Int): BitmapShader? {

        var blurred = getBlurredWallpaper(context) ?: return null



        val shader = BitmapShader(blurred, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)

        val matrix = Matrix()

        val scaleX = screenWidth.toFloat() / blurred.width

        val scaleY = screenHeight.toFloat() / blurred.height

        matrix.postScale(scaleX, scaleY)

        matrix.postTranslate(-screenX.toFloat(), -screenY.toFloat())

        shader.setLocalMatrix(matrix)

        return shader

    }



    private fun staticWallpaperInputKey(
        context: Context, scroll: Float, systemEffect: Boolean,
    ): WallpaperInputKey? = runCatching {
        val manager = WallpaperManager.getInstance(context)
        val id = manager.getWallpaperId(WallpaperManager.FLAG_SYSTEM)
        if (id <= 0 || manager.wallpaperInfo != null) return null
        val metrics = context.resources.displayMetrics
        WallpaperInputKey(id, metrics.widthPixels, metrics.heightPixels, scroll, systemEffect)
    }.getOrNull()

    private fun loadAndBlurWallpaper(radius: Int, rawBitmap: Bitmap, live: Boolean, reuseStatic: Boolean = false): Backdrops? {

        try {

            val viewport = live || isViewportBackdrop(rawBitmap)
            data class BlurCacheKey(
                val width: Int,
                val height: Int,
                val radius: Float,
                val opacity: Int,
                val level: Int,
                val vibrancy: Int,
                val material: Boolean,
                val tileMode: Int = 1,
                val glazeArgb: Int = 0,
                val zoomPercent: Int = 100,
            )
            val gpuCache = if (PrefsHelper.gpuEffects) HashMap<BlurCacheKey, Bitmap>(6) else null
            val depthActive = PrefsHelper.colorDepthBits < 24 && PrefsHelper.colorDepthStage <= ColorDepthEffect.AFTER_BLUR
            val renderNeutral: ((Int, Int, Float, Int) -> Bitmap)? = gpuCache?.let { cache ->
                { w, h, r, opacity ->
                    val cacheKey = BlurCacheKey(w, h, r, opacity, 50, 0, material = false)
                    cache.getOrPut(cacheKey) {
                        GpuWallpaperBlur.blurDock(rawBitmap, w, h, r, opacity)
                    }
                }
            }
            val folderTextures = HashMap<Pair<FolderSettings.Processing, Int>, Bitmap?>(3)
            fun renderFolder(settings: FolderSettings.Processing, opacity: Int): Bitmap? {
                val key = settings to opacity
                return folderTextures.getOrPut(key) {
                    runCatching {
                        val h = minOf(
                            (if (PerformancePolicy.economy) 720 else 1080) + settings.quality * 12,
                            rawBitmap.height,
                            PerformancePolicy.wallpaperHeightLimit(live, settings.radius),
                        )
                        val w = (rawBitmap.width.toFloat() * h / rawBitmap.height).roundToInt().coerceAtLeast(1)
                        val r = settings.radius * (h / 800f) * (if (settings.liquid) .28f else 1f)
                        val cacheKey = BlurCacheKey(w, h, r, opacity, settings.lightening, settings.vibrancy, material = depthActive)
                        gpuCache?.get(cacheKey)
                            ?: folderBackdrop(rawBitmap, w, h, r, settings, opacity)?.also { out ->
                                gpuCache?.put(cacheKey, out)
                            }
                    }.onFailure {
                        GlassLogger.limited("FolderMaterial", "wallpaper-processing") { "Folder backdrop unavailable: $it" }
                    }.getOrNull()
                }
            }
            fun withSurfaces(processed: Bitmap?): Backdrops {
                val icons = processed
                val openFolder = FolderSettings.openStyle?.takeIf { !live || openFolderVisible }?.let { style ->
                    renderFolder(FolderSettings.Processing(style.radius, 0, 0, 50, false), style.engineOptics.blur.opacity)
                }
                val widgets = if (live && !PhotoWidgetMaterial.hasAttachedStyledHosts) widgetWallpaper
                else runCatching { widgetBackdrop(rawBitmap, PrefsHelper.widgets, live, renderNeutral) }.onFailure {
                    GlassLogger.limited("PhotoWidget", "backdrop") { "Widget wallpaper processing failed: $it" }
                }.getOrNull()
                val neutral = NeutralBackdrop.prepare(
                    rawBitmap,
                    live,
                    reuseStatic,
                    renderNeutral,
                    skipDock = live && !com.cosmod.launcherglass.xposed.DockMaterial.hasAttachedSurface,
                    skipIndicator = live && !com.cosmod.launcherglass.xposed.PageIndicatorGlass.hasAttachedIndicator,
                )
                if (processed == null || !PrefsHelper.folderBlurEnabled || !PrefsHelper.enabled) {
                    return Backdrops(icons, null, widgets, null, neutral, openFolder, rawBitmap, viewport)
                }
                val folder = FolderSettings.backdrop()
                val separate = FolderSettings.own
                val opacity = KyantGlassEngine.optics(if (separate) GlassSurface.FOLDERS else 0).blur.opacity
                val normal = if (separate) renderFolder(folder, opacity) else null
                val large = FolderSettings.largeBackdrop()?.let { settings ->
                    val largeOpacity = KyantGlassEngine.largeFolderOptics().blur.opacity
                    if (settings == folder && largeOpacity == opacity) normal ?: icons.takeUnless { separate }
                        ?: renderFolder(settings, largeOpacity)
                    else renderFolder(settings, largeOpacity)
                }
                return Backdrops(icons, normal, widgets, large, neutral, openFolder, rawBitmap, viewport)
            }
            val sharedFolders = PrefsHelper.foldersNeedWallpaper && !FolderSettings.own
            if (!sharedFolders && live && !PrefsHelper.iconsNeedWallpaper) {
                return withSurfaces(null)
            }
            if(!PrefsHelper.blurEnabled && !sharedFolders)return withSurfaces(null).takeIf {
                it.folder!=null || it.widgets!=null || it.neutral.indicator!=null || it.neutral.dock!=null || it.openFolder!=null
            }

            // Never upscale the already downsampled live capture just to blur it.

            val baseHeight=if(PerformancePolicy.economy)720 else 1080
            val targetH = minOf(baseHeight + PrefsHelper.blurQuality * 12, rawBitmap.height,
                PerformancePolicy.wallpaperHeightLimit(live, radius))

            val targetW = ((rawBitmap.width.toFloat() / rawBitmap.height.toFloat()) * targetH).roundToInt().coerceAtLeast(1)

            val effectRadius = radius * (targetH / 800f) * (if(PrefsHelper.liquidGlass).28f else 1f)

            if(PrefsHelper.gpuEffects)try {

                val input=if(android.os.Build.VERSION.SDK_INT<33)BackdropVibrancy.applyCpu(rawBitmap,PrefsHelper.blurVibrancy)else rawBitmap
                val gpu=try {GpuWallpaperBlur.blur(input, targetW, targetH, effectRadius)}finally{if(input!==rawBitmap)input.recycle()}
                val finalIcons = if(ShadowTone.gpuSupported) gpu else ShadowTone.applyCpu(gpu,PrefsHelper.blurLightening).also {
                    if(it !== gpu)gpu.recycle()
                }
                if (ShadowTone.gpuSupported) {
                    gpuCache?.put(
                        BlurCacheKey(
                            targetW,
                            targetH,
                            effectRadius,
                            PrefsHelper.iconWallpaperBlurOpacity,
                            PrefsHelper.blurLightening,
                            PrefsHelper.blurVibrancy,
                            material = depthActive,
                        ),
                        finalIcons,
                    )
                }
                return withSurfaces(finalIcons)

            } catch (t: Throwable) {

                if (!gpuFailureLogged) {

                    GlassLogger.e("GpuBlur", "GPU blur failed; using compatibility CPU path", t)

                    gpuFailureLogged = true

                }

            }



            val scaled = Bitmap.createScaledBitmap(rawBitmap, targetW, targetH, true)

            val software = if (scaled.config == Bitmap.Config.HARDWARE) {

                scaled.copy(Bitmap.Config.ARGB_8888, false) ?: return null

            } else scaled

            val vibrant=BackdropVibrancy.applyCpu(software,PrefsHelper.blurVibrancy)
            val input=ColorDepthEffect.atCpu(vibrant,ColorDepthEffect.BEFORE_BLUR)
            val actualRadius=effectRadius

            var blurred = try {

                GlassBlur.bitmap(input, actualRadius, PrefsHelper.iconWallpaperBlurOpacity)

            } finally {

                if(input!==vibrant)input.recycle()
                if (vibrant !== software)vibrant.recycle()
                if (software !== rawBitmap) software.recycle()

                if (scaled !== rawBitmap && scaled !== software) scaled.recycle()

            }



            if (logCount < 5) {

                GlassLogger.i("WallpaperHelper", "Blurred wallpaper ready: ${blurred.width}x${blurred.height}, radius=$radius")

                logCount++

            }

            val toned=ShadowTone.applyCpu(blurred,PrefsHelper.blurLightening)
            val processed=ColorDepthEffect.atCpu(toned,ColorDepthEffect.AFTER_BLUR)
            if(toned!==blurred && processed!==toned)toned.recycle()
            if(processed!==blurred)blurred.recycle()
            return withSurfaces(processed)

        } catch (t: Throwable) {

            GlassLogger.e("WallpaperHelper", "Failed to blur wallpaper", t)

            return null

        }

    }



    // Wallpaper access uses the hooked launcher's permissions; denied fallback calls are caught.
    @android.annotation.SuppressLint("MissingPermission")
    private fun loadRawWallpaper(context: Context, systemEffect: Boolean = hasSystemWallpaperEffect(context)): Bitmap? {

        // A screen-sized screenshot has already discarded the sides that
        // become visible during a page swipe. Keep the full crop when the
        // static wallpaper file still contains that horizontal travel.
        val staticWideAllowed = !systemEffect || runCatching {
            WallpaperManager.getInstance(context).wallpaperInfo == null &&
                Settings.Secure.getInt(context.contentResolver, "is_desktop_wallpaper_blur_enable", 0) == 0
        }.getOrDefault(false)
        if(staticWideAllowed){
            val manager=WallpaperManager.getInstance(context)
            val metrics=context.resources.displayMetrics
            val dimensions=BitmapFactory.Options().apply {inJustDecodeBounds=true}
            val full=runCatching {
                manager.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)?.use {
                    BitmapFactory.decodeFileDescriptor(it.fileDescriptor,null,dimensions)
                }
                if(dimensions.outHeight>0 && dimensions.outWidth.toLong()*metrics.heightPixels*100L >
                    dimensions.outHeight.toLong()*metrics.widthPixels*103L){
                    val scale=(dimensions.outHeight/(PerformancePolicy.sourceHeight*2).coerceAtLeast(1)).coerceAtLeast(1)
                    val options=BitmapFactory.Options().apply {inSampleSize=Integer.highestOneBit(scale)}
                    manager.getWallpaperFile(WallpaperManager.FLAG_SYSTEM)?.use {
                        BitmapFactory.decodeFileDescriptor(it.fileDescriptor,null,options)
                    }
                }else null
            }.getOrNull()
            if(full!=null)return full
        }

        val captureRevision = synchronized(this) {
            systemSnapshot?.takeIf { !it.isRecycled && SystemClock.uptimeMillis() - snapshotTimeMs < 500L }
                ?.let { return it }
            sourceRevision
        }
        readSystemSnapshot(context, fresh = true)?.let {

            synchronized(this){
                if(captureRevision==sourceRevision){
                    systemSnapshot=it
                    snapshotTimeMs=SystemClock.uptimeMillis()
                }
            }

            GlassLogger.i("WallpaperHelper", "Loaded wallpaper-only system screenshot (${it.width}x${it.height})")

            return it

        }

        synchronized(this) { launcherWallpaper?.get()?.takeUnless { it.isRecycled } }?.let {

            GlassLogger.i("WallpaperHelper", "Using processed wallpaper delivered to launcher (${it.width}x${it.height})")

            return it

        }

        if (systemEffect) {

            // If we already have a valid blurred wallpaper, retain it and retry the screenshot.

            // If blurredWallpaper is null, allow initial static fallback so icons don't lose blur completely!

            if (blurredWallpaper?.isRecycled == false) {

                return null

            }

        }

        // ColorOS effects are rendered by a separate wallpaper service. Its

        // processed bitmap is exposed through the same OEM API the launcher uses;

        // WallpaperManager.drawable can return an unrelated static fallback.

        try {

            val managerClass = Class.forName("android.app.OplusWallpaperManager")

            val manager = managerClass.getDeclaredConstructor().newInstance()

            val userClass = Class.forName("android.os.UserHandle")

            val userId = userClass.getDeclaredMethod("myUserId").invoke(null) as Int

            val metrics = context.resources.displayMetrics

            val sizes = arrayListOf(Point(metrics.widthPixels, metrics.heightPixels))

            val method = managerClass.getMethod("getWallpaperBitmap", Context::class.java,

                java.util.List::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)

            val bitmap = method.invoke(manager, context, sizes, WallpaperManager.FLAG_SYSTEM, userId) as? Bitmap

            if (bitmap != null && !bitmap.isRecycled) {

                GlassLogger.i("WallpaperHelper", "Loaded processed system wallpaper from ColorOS (${bitmap.width}x${bitmap.height})")

                return bitmap

            }

        } catch (t: Throwable) {

            if (logCount < 3) GlassLogger.i("WallpaperHelper", "ColorOS wallpaper source unavailable: ${t.javaClass.simpleName}")

        }



        // Compatibility fallback for launchers without the ColorOS API.

        try {

            val wm = WallpaperManager.getInstance(context)

            val d = wm.drawable ?: wm.peekDrawable()

            if (d != null && d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {

                val scale = minOf(1f, 2048f / maxOf(d.intrinsicWidth, d.intrinsicHeight))
                val bw = (d.intrinsicWidth * scale).roundToInt().coerceAtLeast(1)
                val bh = (d.intrinsicHeight * scale).roundToInt().coerceAtLeast(1)
                val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)

                val c = Canvas(bmp)

                d.setBounds(0, 0, bw, bh)

                d.draw(c)

                GlassLogger.i("WallpaperHelper", "Loaded raw wallpaper from WallpaperManager (${bmp.width}x${bmp.height})")

                return bmp

            }

        } catch (t: Throwable) {

            GlassLogger.i("WallpaperHelper", "WallpaperManager.drawable fallback: ${t.message}")

        }



        // Source 2: Dynamic system wallpaper file / fallback cache

        try {

            val cacheFiles = listOf(

                File("/data/system/users/0/wallpaper"),

                File(context.cacheDir, "cosmod_wallpaper.png"),

                File(context.filesDir, "cosmod_wallpaper.png")

            )

            for (file in cacheFiles) {

                if (file.canRead() && file.length() > 1000) {

                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.absolutePath, bounds)
                    val sample = Integer.highestOneBit((maxOf(bounds.outWidth, bounds.outHeight) / 2048).coerceAtLeast(1))
                    val bmp = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })

                    if (bmp != null) {

                        GlassLogger.i("WallpaperHelper", "Loaded raw wallpaper from ${file.absolutePath} (${bmp.width}x${bmp.height})")

                        return bmp

                    }

                }

            }

        } catch (_: Throwable) {}



        return null

    }

}
