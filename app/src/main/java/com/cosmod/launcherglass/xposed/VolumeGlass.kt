package com.cosmod.launcherglass.xposed

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.View
import com.cosmod.launcherglass.util.GlassLogger
import com.cosmod.launcherglass.util.PerformancePolicy
import com.cosmod.launcherglass.util.VolumeRim
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap

/** Reuse the volume window compositor blur and add an optical finish to the inactive track. */
internal object VolumeGlass {
    private const val TYPE="com.oplus.systemui.volume.OplusVolumeSeekBar"
    private const val LEGACY_TRACK="com.coui.appcompat.seekbar.COUIVerticalSeekBar"
    private val targets=WeakHashMap<View,Plate>()
    fun snapshotPreview(): com.cosmod.launcherglass.ui.NativePreviewScenes.Scene? {
        val candidates = targets.strongSnapshot().filter { (view, plate) ->
            view.width > 0 && view.height > 0 && !plate.track.isEmpty
        }
        val entry = candidates.entries.firstOrNull { it.key.isShown } ?: candidates.entries.firstOrNull() ?: return null
        val view = entry.key
        val track = RectF(entry.value.track)
        val transform = Matrix().apply {
            setRotate(view.rotation, track.centerX(), track.centerY())
        }
        val bounds = RectF(track).apply { transform.mapRect(this) }
        val radius = entry.value.corner.coerceIn(0f, minOf(track.width(), track.height()) / 2f)
        val shape = Path().apply {
            addRoundRect(track, radius, radius, Path.Direction.CW)
            transform(transform)
        }
        val kind = com.cosmod.launcherglass.util.SurfacePreviewKind.VOLUME
        return NativeMaterialPreview.captureWithoutMaterial(kind) {
            NativeMaterialPreview.capture(bounds, shape) { canvas ->
                canvas.concat(transform)
                // The active track is drawn by COUI. Window blur and the glass
                // finish belong to the separate background.
                XposedHelpers.callMethod(view, "onDraw", canvas)
            }
        }
    }
    private class Plate {
        val track=Rect()
        val progress=Rect()
        val wallpaperArea=Rect()
        val bounds=RectF()
        val tint=Paint(Paint.ANTI_ALIAS_FLAG)
        val rim=VolumeRim()
        val edge = android.graphics.Path()
        var corner=0f
        var nativeBlur:Int?=null
        var appliedBlur:Int?=null
        var blurDrawable:WeakReference<Any>?=null
        var platformBackground: WeakReference<Drawable>? = null
        var platformProxy: WeakReference<Any>? = null
    }

    private class LegacyTrack(type:Class<*>) {
        private val owner=generateSequence(type.superclass as Class<*>?) {it.superclass}
            .first {it.name==LEGACY_TRACK}
        val onDraw:Method=owner.getDeclaredMethod("onDraw",Canvas::class.java)
        private val background=owner.getDeclaredField("mBackgroundRect").apply {isAccessible=true}
        private val progress=owner.getDeclaredField("mProgressRect").apply {isAccessible=true}
        private val corner=owner.getDeclaredField("mCurBackgroundRadius").apply {isAccessible=true}

        fun read(view:View,plate:Plate) {
            plate.track.set(background.get(view) as Rect)
            plate.progress.set(progress.get(view) as Rect)
            plate.corner=corner.getFloat(view)
        }
    }

    private class LegacyBlur(type:Class<*>) {
        private val drawable=generateSequence<Class<*>>(type) { it.superclass }.firstNotNullOf { owner ->
            runCatching { owner.getDeclaredMethod("getBackgroundBlurDrawable").apply { isAccessible=true } }.getOrNull()
        }
        private val radius=drawable.returnType.getDeclaredField("mBlurRadius").apply {isAccessible=true}
        private val setter=drawable.returnType.getMethod("setBlurRadius",Int::class.javaPrimitiveType)

        fun update(view:View,plate:Plate) {
            val target=drawable.invoke(view) ?: return
            if(plate.blurDrawable?.get()!==target){
                restore(plate)
                plate.blurDrawable=WeakReference(target)
                plate.nativeBlur=null
                plate.appliedBlur=null
            }
            val current=radius.getInt(target)
            if(plate.nativeBlur==null || current!=plate.appliedBlur)plate.nativeBlur=current
            val desired=scaledRadius(view,plate.nativeBlur ?: return)
            if(current!=desired)setter.invoke(target,desired)
            plate.appliedBlur=desired
        }

        fun restore(plate:Plate) {
            val target=plate.blurDrawable?.get() ?: return
            val native=plate.nativeBlur ?: return
            if(plate.appliedBlur!=native && radius.getInt(target)==plate.appliedBlur)setter.invoke(target,native)
        }
    }

    // Recent ColorOS uses post-effect blur on the track instead of BackgroundBlurDrawable.
    private class PlatformBlur(type: Class<*>, loader: ClassLoader) {
        private val getDrawable = type.getDeclaredMethod("getPlatformAutoBlurDrawable").apply { isAccessible = true }
        private val getProxy = getDrawable.returnType.getMethod("getViewBlurProxy")
        private val applyConfig = getProxy.returnType.getMethod("applyConfigToPlatformBlur")
        private val params = loader.loadClass("com.oplus.posteffect.BlurParam")
        private val setParams = loader.loadClass("com.oplus.posteffect.BlurDrawable")
            .getMethod("setBlurParamsSync", params)
        private val getRadius = params.getMethod("getBlurRadius")
        private val setRadius = params.getMethod("setBlurRadius", Int::class.javaPrimitiveType)
        private val copyParams = params.getMethod("detachedCopy\$app_sdk_release")
        private val views = WeakHashMap<Any, WeakReference<View>>()
        private class Apply(val view: View) {
            val radius = VolumeBlurRadiusPass()
        }

        private val applying = ThreadLocal<Apply>()

        fun install(hooks: MutableList<XC_MethodHook.Unhook>) {
            hooks += XposedBridge.hookMethod(applyConfig, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) return
                    param.setObjectExtra("cpiPreviousVolumeTrack", applying.get())
                    param.setObjectExtra("cpiVolumeTrackScope", true)
                    val view = views[param.thisObject]?.get()
                    if (view == null) applying.remove() else applying.set(Apply(view))
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.getObjectExtra("cpiVolumeTrackScope") == true) {
                        val previous = param.getObjectExtra("cpiPreviousVolumeTrack") as? Apply
                        if (previous == null) applying.remove() else applying.set(previous)
                    }
                }
            })
            hooks += XposedBridge.hookMethod(setParams, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val pass = applying.get() ?: return
                    val original = param.args[0] ?: return
                    runCatching {
                        val native = getRadius.invoke(original) as Int
                        val drawable = param.thisObject
                        if (native <= 0 || pass.radius.alreadyApplied(drawable, native)) return
                        val radius = scaledRadius(pass.view, native)
                        if (radius == native) return
                        val copy = copyParams.invoke(original) ?: return
                        setRadius.invoke(copy, radius)
                        param.args[0] = copy
                        pass.radius.record(drawable, radius)
                    }.onFailure {
                        GlassLogger.limited("VolumeGlass", "platform-radius") { "Stock platform radius retained: " + it.javaClass.simpleName }
                    }
                }
            })
        }

        fun bind(view: View, plate: Plate) {
            val background = view.background ?: return
            if (plate.platformBackground?.get() === background && plate.platformProxy?.get() != null) return
            val drawable = getDrawable.invoke(view) ?: return
            val proxy = getProxy.invoke(drawable) ?: return
            plate.platformProxy?.get()?.let { old -> if (old !== proxy) views.remove(old) }
            plate.platformBackground = WeakReference(background)
            plate.platformProxy = WeakReference(proxy)
            views[proxy] = WeakReference(view)
            // Apply once when the native track becomes available, and let ColorOS drive subsequent frames.
            applyConfig.invoke(proxy)
        }

        fun refresh(plate: Plate) {
            plate.platformProxy?.get()?.let { applyConfig.invoke(it) }
        }
    }

    private val hooks=ArrayList<XC_MethodHook.Unhook>(7)
    private var setBlur:Method?=null
    private var legacyBlur:LegacyBlur?=null
    private var platformBlur: PlatformBlur? = null
    private var radiusDp=14
    private var blurSettings = KyantGlassEngine.optics(GlassSurface.VOLUME).blur
    private var liquid=true
    private var opacity=18
    private var brightness=0
    private var rimStrength=100
    private var heightPercent=100
    private val heightIds=HashSet<Int>()
    private var optics=Bundle()

    fun isVisibleTrack(view:View)=liquid && hooks.isNotEmpty() && view.isShown &&
        targets[view]?.track?.isEmpty==false
    private var enabled = false
    private var attemptedType: Class<*>? = null
    val needsDiscovery get() = enabled && hooks.isEmpty()

    fun onViewDiscovered(view: View) {
        if (!needsDiscovery) return
        var type: Class<*>? = view.javaClass
        while (type != null && type != View::class.java) {
            if (type.name == TYPE) {
                install(type)
                if (hooks.isNotEmpty()) view.postInvalidateOnAnimation()
                return
            }
            type = type.superclass
        }
    }

    fun onTintChanged() {
        targets.keys.weakSnapshot().forEach(View::postInvalidateOnAnimation)
    }

    fun configure(active:Boolean,prefs:Bundle,loader:ClassLoader?){
        EdgeLight.update(prefs)
        enabled = active
        val nextRadius = prefs.getInt("volume_glass_blur",14).coerceIn(0,32)
        val nextBlur = KyantGlassEngine.optics(GlassSurface.VOLUME).blur
        val blurChanged = nextRadius != radiusDp || nextBlur != blurSettings
        radiusDp = nextRadius
        blurSettings = nextBlur
        brightness=prefs.getInt("volume_glass_brightness",0).coerceIn(-100,100)
        rimStrength=prefs.getInt("volume_glass_rim",100).coerceIn(0,200)
        heightPercent=prefs.getInt("volume_glass_height",100).coerceIn(60,160)
        liquid=prefs.getInt("volume_glass_style",1)==1 && android.os.Build.VERSION.SDK_INT>=33
        opacity=prefs.getInt("volume_glass_opacity",18).coerceIn(0,100)
        optics=Bundle().apply {
            putInt("island_glass_blur",radiusDp)
            putInt("island_glass_width",prefs.getInt("volume_glass_width",42).coerceIn(0,100))
            putInt("island_glass_distortion",prefs.getInt("volume_glass_distortion",90).coerceIn(0,300))
            putInt("island_glass_corner",50)
            putInt(com.cosmod.launcherglass.ui.GlassDispersionSettings.ALERTS,
                prefs.getInt("volume_glass_dispersion",0).coerceIn(0,100))
        }
        if(!active){
            hooks.forEach {it.unhook()}
            hooks.clear()
            targets.strongSnapshot().forEach { (view,plate)->
                AlertBackdrop.forgetVolume(view)
                runCatching {
                    legacyBlur?.restore(plate)
                    platformBlur?.refresh(plate)
                    if(view.isAttachedToWindow){
                        val radius=plate.nativeBlur
                        if(radius!=null && plate.appliedBlur!=radius)setBlur?.invoke(view,radius)
                        view.invalidate()
                    }
                }
            }
            targets.clear()
            setBlur=null
            legacyBlur=null
            platformBlur = null
            attemptedType = null
            return
        }
        if(hooks.isNotEmpty()){
            targets.strongSnapshot().forEach { (view, plate) ->
                if (!liquid) AlertBackdrop.forgetVolume(view)
                if (blurChanged) runCatching { platformBlur?.refresh(plate) }
                if (view.isAttachedToWindow) view.invalidate()
            }
            return
        }
        loader?.let { XposedHelpers.findClassIfExists(TYPE, it) }?.let(::install)
    }

    private fun install(type: Class<*>) {
        if (attemptedType === type) return
        attemptedType = type
        val loader = type.classLoader ?: return
        runCatching {
            val modernDraw=runCatching {type.getDeclaredMethod("onDraw",Canvas::class.java)}.getOrNull()
            val track=runCatching {type.getDeclaredMethod("copyBackgroundRect",Rect::class.java).apply {isAccessible=true}}.getOrNull()
            val progress=runCatching {type.getDeclaredMethod("copyProgressRect",Rect::class.java).apply {isAccessible=true}}.getOrNull()
            val legacy=if(modernDraw==null || track==null || progress==null)LegacyTrack(type) else null
            val onDraw=modernDraw ?: checkNotNull(legacy).onDraw
            val apply=runCatching {
                type.getDeclaredMethod("applyBarBlurRadiusPx",Int::class.javaPrimitiveType).apply {isAccessible=true}
            }.getOrNull()
            setBlur=apply
            legacyBlur=if(apply==null)runCatching {LegacyBlur(type)}.getOrNull() else null
            if (apply == null) {
                val platformHooks = ArrayList<XC_MethodHook.Unhook>(2)
                platformBlur = runCatching { PlatformBlur(type, loader).also { it.install(platformHooks) } }
                    .onSuccess { hooks.addAll(platformHooks) }
                    .onFailure { platformHooks.forEach { hook -> hook.unhook() } }
                    .getOrNull()
            }
            // The OEM derives the full portrait container and touch geometry from
            // this resource. Scale the layout input, never just stretch the paint.
            heightIds.clear()
            val resources=android.app.AndroidAppHelper.currentApplication()?.resources
            resources?.getIdentifier("volume_vertical_seek_bar_width","dimen","com.android.systemui")
                ?.takeIf {it!=0}?.let(heightIds::add)
            for(name in listOf("getDimension","getDimensionPixelSize","getDimensionPixelOffset")){
                val method=android.content.res.Resources::class.java.getDeclaredMethod(name,Int::class.javaPrimitiveType)
                hooks+=XposedBridge.hookMethod(method,object:XC_MethodHook(){
                    override fun afterHookedMethod(p:MethodHookParam){
                        if(p.hasThrowable() || heightPercent==100)return
                        val res=p.thisObject as android.content.res.Resources
                        if(heightIds.isEmpty()){
                            res.getIdentifier("volume_vertical_seek_bar_width","dimen","com.android.systemui")
                                .takeIf {it!=0}?.let(heightIds::add)
                        }
                        if(p.args[0] !in heightIds)return
                        if(runCatching {res.getResourcePackageName(p.args[0] as Int)}.getOrNull()!="com.android.systemui")return
                        val native=p.result as? Number ?: return
                        val scaled=native.toFloat()*heightPercent/100f
                        p.result=if(name=="getDimension")scaled else kotlin.math.round(scaled).toInt()
                    }
                })
            }
            if(apply!=null)hooks+=XposedBridge.hookMethod(apply,object:XC_MethodHook(){
                override fun beforeHookedMethod(param:MethodHookParam){
                    val view=param.thisObject as View
                    val plate=targets.getOrPut(view){Plate()}
                    val native=param.args[0] as Int
                    val desired=scaledRadius(view,native)
                    plate.nativeBlur=native
                    plate.appliedBlur=desired
                    param.args[0]=desired
                }
            })
            hooks+=XposedBridge.hookMethod(onDraw,object:XC_MethodHook(){
                override fun afterHookedMethod(param:MethodHookParam){
                    val view=param.thisObject as View
                    if(legacy!=null && !type.isInstance(view))return
                    val canvas=param.args[0] as Canvas
                    if (NativeMaterialPreview.active(com.cosmod.launcherglass.util.SurfacePreviewKind.VOLUME)) return
                    if(param.hasThrowable() || !view.isShown || !canvas.isHardwareAccelerated)return
                    runCatching {
                        val plate=targets.getOrPut(view){Plate()}
                        if(legacy!=null){
                            legacy.read(view,plate)
                        }else{
                            track?.invoke(view,plate.track)
                            progress?.invoke(view,plate.progress)
                            plate.corner=(NativeIconAccess.call(view,"getCurBackgroundRadius") as? Float)
                                ?: minOf(plate.track.width(),plate.track.height())*.5f
                        }
                        if(plate.track.isEmpty)return
                        val native=plate.nativeBlur
                        if(apply!=null && native!=null){
                            val desired=scaledRadius(view,native)
                            if(plate.appliedBlur!=desired){
                                XposedBridge.invokeOriginalMethod(apply,view,arrayOf(desired))
                                plate.appliedBlur=desired
                            }
                        }
                        legacyBlur?.let {blur -> runCatching {blur.update(view,plate)}.onFailure {
                            GlassLogger.limited("VolumeGlass","blur") {"Native blur control unavailable: "+it.javaClass.simpleName}
                        }}
                        runCatching { platformBlur?.bind(view, plate) }.onFailure {
                            GlassLogger.limited("VolumeGlass", "platform-track") { "Stock platform track retained: " + it.javaClass.simpleName }
                        }
                        drawFinish(canvas,view,plate)
                    }.onFailure {GlassLogger.limited("VolumeGlass","draw") {"Native volume retained: "+it.javaClass.simpleName}}
                }
            })
            GlassLogger.limited("VolumeGlass","binding") {
                if(legacy!=null)"Using COUI volume track (compositor blur: ${apply!=null || legacyBlur!=null})" else "Using Oplus volume track"
            }
        }.onFailure {
            hooks.forEach {it.unhook()}
            hooks.clear()
            setBlur=null
            legacyBlur=null
            platformBlur = null
            GlassLogger.limited("VolumeGlass","hook") {"Volume slider unavailable: "+it.javaClass.simpleName+" "+it.message}
        }
    }

    private fun scaledRadius(view:View,native:Int):Int {
        val blur=KyantGlassEngine.optics(GlassSurface.VOLUME).blur
        val dp=(blur.radius(radiusDp.toFloat())*blur.opacity*.01f).coerceIn(0f,32f)
        val density=view.resources.displayMetrics.density
        val scale=if(native>0)native/14f else density
        return Math.round(dp*scale).coerceIn(0,(48*density).toInt())
    }

    private fun drawFinish(canvas:Canvas,view:View,plate:Plate){
        val rect=plate.bounds
        rect.set(plate.track)
        val density=view.resources.displayMetrics.density
        val stroke=(density*.55f).coerceAtLeast(1f)
        val nativeRadius=plate.corner.coerceIn(0f,minOf(rect.width(),rect.height())*.5f)
        if(nativeRadius<=stroke || rect.width()<stroke*2)return
        val saved=canvas.save()
        try {
            if(!plate.progress.isEmpty && !canvas.clipOutRect(plate.progress))return
            if(liquid){
                val frame=AlertBackdrop.volumeFrame(view)
                if(frame!=null){
                    AlertGlassLens.render(canvas,view,optics,frame.bitmap,frame.area,rect,nativeRadius,255)
                }else if(AlertBackdrop.isOnLockscreen()){
                    val wallpaper=LockscreenBackdrop.frame?.images?.entries?.minByOrNull {it.key}?.value
                    if(wallpaper!=null){
                        val metrics=view.resources.displayMetrics
                        val scale=maxOf(metrics.widthPixels.toFloat()/wallpaper.width,metrics.heightPixels.toFloat()/wallpaper.height)
                        val width=(wallpaper.width*scale).toInt()
                        val height=(wallpaper.height*scale).toInt()
                        val left=(metrics.widthPixels-width)/2
                        val top=(metrics.heightPixels-height)/2
                        plate.wallpaperArea.set(left,top,left+width,top+height)
                        AlertGlassLens.render(canvas,view,optics,wallpaper,plate.wallpaperArea,rect,nativeRadius,255)
                    }
                }
            }
            if(opacity>0){
                val night=view.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
                val tone=if(night)20 else 246
                plate.tint.color=Color.argb(Math.round(opacity*2.55f),tone,tone,tone)
                canvas.drawRoundRect(rect,nativeRadius,nativeRadius,plate.tint)
            }
            if(brightness!=0){
                plate.tint.color=if(brightness>0)Color.WHITE else Color.BLACK
                plate.tint.alpha=kotlin.math.round(kotlin.math.abs(brightness)*2.55f).toInt().coerceIn(0,255)
                canvas.drawRoundRect(rect,nativeRadius,nativeRadius,plate.tint)
            }
            SurfaceTints.draw(canvas, rect, nativeRadius, GlassSurface.VOLUME)
            plate.rim.draw(canvas,rect,nativeRadius,stroke,rimStrength)
        } finally {
            canvas.restoreToCount(saved)
            // A full track clips out all of the unfilled glass, but still has an edge.
            plate.edge.rewind()
            plate.edge.addRoundRect(rect, nativeRadius, nativeRadius, android.graphics.Path.Direction.CW)
            EdgeLight.drawPath(canvas, plate.edge, rect, view, 1f, com.cosmod.launcherglass.ui.EdgeSettings.volume)
        }
    }
}

/** Some platform volume configs read back the blur parameters to add a capture region. */
internal class VolumeBlurRadiusPass {
    private var drawable: Any? = null
    private var radius = 0

    fun alreadyApplied(drawable: Any, radius: Int): Boolean =
        this.drawable === drawable && this.radius == radius

    fun record(drawable: Any, radius: Int) {
        this.drawable = drawable
        this.radius = radius
    }
}
