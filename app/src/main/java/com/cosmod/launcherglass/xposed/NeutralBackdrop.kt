package com.cosmod.launcherglass.xposed

import android.graphics.Bitmap
import com.cosmod.launcherglass.util.*
import java.lang.ref.WeakReference
import kotlin.math.roundToInt

/** Neutral dock source, produced on the existing wallpaper worker before icon color processing. */
internal object NeutralBackdrop {
    data class Images(val dock:Bitmap?=null,val indicator:Bitmap?=null,private val cached:Boolean=false) {
        fun discard(released:MutableSet<Bitmap>) {
            if(cached)return
            if(dock!=null && released.add(dock))dock.recycle()
            if(indicator!=null && released.add(indicator))indicator.recycle()
        }
    }

    private data class SurfaceBlur(val mode:Int,val radius:Int,val opacity:Int)
    private data class StaticInput(
        val dock:SurfaceBlur,
        val indicator:SurfaceBlur,
        val height:Int,
        val gpu:Boolean,
    )
    private data class StaticBlur(val source:WeakReference<Bitmap>,val generation:Int,val input:StaticInput,val images:Images)

    @Volatile private var staticBlur:StaticBlur?=null
    @Volatile private var images=Images()
    val image get()=images.dock
    val indicatorImage get()=images.indicator
    private var settings:List<Any>?=null
    private val main=android.os.Handler(android.os.Looper.getMainLooper())
    fun onSettingsChanged():Boolean{
        val indicator=PageIndicatorGlass.profile
        val current=listOf(PrefsHelper.enabled,PrefsHelper.dockStyle,PrefsHelper.dockBlur,indicator.mode,indicator.blur,
            KyantGlassEngine.optics(GlassSurface.DOCK).blur.opacity,indicator.style.engineOptics.blur.opacity)
        if(settings==current)return false
        settings=current
        staticBlur=null
        synchronized(WallpaperHelper){
            WallpaperHelper.invalidate()
            val currentImages=images
            publish(Images(currentImages.dock.takeIf {PrefsHelper.dockGlassEnabled},
                currentImages.indicator.takeIf {PrefsHelper.enabled && indicator.mode>0}))
        }
        return true
    }
    fun prepare(
        raw:Bitmap,
        live:Boolean,
        reuseStatic:Boolean,
        renderGpu:((Int,Int,Float,Int)->Bitmap)?=null,
        skipDock:Boolean=false,
        skipIndicator:Boolean=false,
    ):Images {
        if(!PrefsHelper.enabled)return Images()
        val indicator=PageIndicatorGlass.profile
        val input=StaticInput(
            dock=SurfaceBlur(if(!skipDock && PrefsHelper.dockGlassEnabled)PrefsHelper.dockStyle else 0,
                PrefsHelper.dockBlur,KyantGlassEngine.optics(GlassSurface.DOCK).blur.opacity),
            indicator=SurfaceBlur(if(skipIndicator) 0 else indicator.mode,indicator.blur,indicator.style.engineOptics.blur.opacity),
            height=minOf(raw.height,PerformancePolicy.sourceHeight),
            gpu=PrefsHelper.gpuEffects,
        )
        val generation=raw.generationId
        if(reuseStatic)staticBlur?.takeIf {
            it.source.get()===raw && it.generation==generation && it.input==input
        }?.let {return it.images}
        fun render(surface:SurfaceBlur):Bitmap? {
            if(surface.mode==0)return null
            return runCatching {
                val height = minOf(input.height, PerformancePolicy.wallpaperHeightLimit(live, surface.radius))
                blur(raw,surface.radius,surface.mode==2,height,surface.opacity,input.gpu,renderGpu)
            }.onFailure {
                GlassLogger.limited("NeutralBackdrop","wallpaper-processing"){"Neutral glass backdrop unavailable: $it"}
            }.getOrNull()
        }
        val preparedIndicator=render(input.indicator)
        val dock=if(input.dock==input.indicator)preparedIndicator else render(input.dock)
        val complete=(input.dock.mode==0 || dock!=null) && (input.indicator.mode==0 || preparedIndicator!=null)
        val result=Images(dock,preparedIndicator,cached=reuseStatic && complete)
        if(reuseStatic && complete)staticBlur=StaticBlur(WeakReference(raw),generation,input,result)
        return result
    }

    data class PublishChange(val dockChanged: Boolean, val indicatorChanged: Boolean)

    fun publish(next:Images, notify: Boolean = true): PublishChange {
        val previous=images
        images=next
        val dockChanged = next.dock!==previous.dock
        val indicatorChanged = next.indicator!==previous.indicator
        if(notify && dockChanged)main.post {DockMaterial.onBackdropChanged()}
        if(notify && indicatorChanged)main.post {PageIndicatorGlass.onBackdropChanged()}
        return PublishChange(dockChanged, indicatorChanged)
    }

    private fun blur(raw:Bitmap,requested:Int,liquid:Boolean,height:Int,opacity:Int,gpu:Boolean,
        renderGpu:((Int,Int,Float,Int)->Bitmap)?):Bitmap? {
        val width=(raw.width.toFloat()*height/raw.height).roundToInt().coerceAtLeast(1)
        val radius=requested*(height/800f)*(if(liquid).28f else 1f)
        if(gpu){
            val result=runCatching {
                renderGpu?.invoke(width,height,radius,opacity) ?: GpuWallpaperBlur.blurDock(raw,width,height,radius,opacity)
            }.getOrNull()
            if(result!=null)return result
        }
        val scaled=Bitmap.createScaledBitmap(raw,width,height,true)
        val readable=if(scaled.config==Bitmap.Config.HARDWARE)scaled.copy(Bitmap.Config.ARGB_8888,false)else scaled
        if(readable==null){
            if(scaled!==raw)scaled.recycle()
            return null
        }
        var result:Bitmap?=null
        try {
            result=GlassBlur.bitmap(readable,radius,opacity)
            return result
        } finally {
            if(readable!==raw && readable!==result)readable.recycle()
            if(scaled!==raw && scaled!==readable && scaled!==result)scaled.recycle()
        }
    }
}
