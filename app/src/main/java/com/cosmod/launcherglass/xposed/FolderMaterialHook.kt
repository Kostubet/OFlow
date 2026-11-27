package com.cosmod.launcherglass.xposed

import android.animation.Animator
import com.cosmod.launcherglass.util.WallpaperHelper
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import com.cosmod.launcherglass.util.GlassLogger
import com.cosmod.launcherglass.util.FolderPreviewKind
import com.cosmod.launcherglass.ui.NativePreviewScenes.Scene
import com.cosmod.launcherglass.ui.OpenFolderSettings
import de.robv.android.xposed.*
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap
import java.util.function.BiConsumer

/** Replace the folder material producer, not just the pixels above OEM blur. */
internal object FolderMaterialHook {
    private val previewBackground = ThreadLocal<View>()
    fun snapshotPreview(kind: FolderPreviewKind): Scene? {
        check(Looper.myLooper()==Looper.getMainLooper())
        val views = backgrounds.values.weakSnapshot().mapNotNull { it.view.get() }.distinct()
        val visible = Rect()
        for (view in views.sortedByDescending { it.getGlobalVisibleRect(visible) }) {
            if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) continue
            val info = NativeIconAccess.call(view, "getFolderInfo") ?: view.tag
            val spanX = (info?.let { NativeIconAccess.call(it, "getSpanX") } as? Number)?.toInt() ?: 1
            val spanY = (info?.let { NativeIconAccess.call(it, "getSpanY") } as? Number)?.toInt() ?: 1
            if (FolderPreviewKind.classify(view.javaClass.name, spanX, spanY) != kind) continue
            val background = NativeIconAccess.call(view, "getItemIconPreview") as? View ?: continue
            val local = Rect(0, 0, background.width, background.height)
            if (local.isEmpty) continue
            val transform = Matrix()
            background.transformMatrixToGlobal(transform)
            view.transformMatrixToLocal(transform)
            val bounds = RectF(local).apply { transform.mapRect(this) }
            val radius = (NativeIconAccess.call(view, "getItemRadius") as? Number)?.toFloat()?.takeIf {it>0f}
                ?: kind.corner*minOf(local.width(),local.height())/minOf(kind.previewWidth,kind.previewHeight)
            val path = nativePath(view, local, radius, info, spanX, spanY)?.path ?: Path().apply {
                val bounds=RectF(local)
                @Suppress("UNCHECKED_CAST")
                val clip=field(view,"mSmoothClipPathFunction") as? BiConsumer<Path,RectF>
                runCatching {clip?.accept(this,bounds)}
                if(isEmpty)com.cosmod.launcherglass.ui.onextbox.addOplusSmoothRoundRect(this,bounds,radius,3f)
                if(isEmpty)addRoundRect(bounds,radius,radius,Path.Direction.CW)
            }
            path.transform(transform)
            val scene = runCatching {
                previewBackground.set(background)
                background.invalidate()
                try {
                    NativeMaterialPreview.capture(bounds, path, foreground = view::draw)
                } finally {
                    previewBackground.remove()
                    background.invalidate()
                    view.invalidate()
                }
            }.onFailure { error ->
                GlassLogger.limited("FolderPreview", kind.name) { "Folder capture unavailable: $error" }
            }.getOrNull()
            if (scene != null) return scene
        }
        return null
    }
    private data class State(val context:WeakReference<Context>,val view:WeakReference<View>,val activity:WeakReference<Any>)
    private val backgrounds=WeakHashMap<Any,State>()
    private val panels=Collections.newSetFromMap(WeakHashMap<ImageView,Boolean>())
    private val openPanels=WeakHashMap<View,List<WeakReference<ImageView>>>()
    private var nativePlateMotionAvailable=false
    private class OpenPlate(root: View, val presentation: FolderPresentation) {
        val root = WeakReference(root)
        val material = Material(this.root, null, root.background, openPanel = true, presentation = presentation)
        val transform = Matrix()
        val source = RectF()
        var preview: WeakReference<View>? = null
        var motion: ValueAnimator? = null
        var nativeAnimation: Animator? = null
        var layoutListener: View.OnLayoutChangeListener? = null
    }
    private val openPlates=WeakHashMap<View,OpenPlate>()
    private val clippedPagers=WeakHashMap<View,OpenPlate>()
    private val animatingPreviews=WeakHashMap<View,Animator>()
    private val plateHosts=WeakHashMap<ImageView,WeakReference<View>>()
    private class PanelFrame(val node:RenderNode, var time:Long=Long.MIN_VALUE)
    private val panelFrames=WeakHashMap<View,PanelFrame>()
    private val panelTransform=Matrix()

    private fun openFolder(icon:View):View? {
        var ancestor=icon.parent as? View
        while(ancestor!=null){
            if(openPanels.containsKey(ancestor))return ancestor
            ancestor=ancestor.parent as? View
        }
        return null
    }

    fun ownsBackdrop(icon:View)=openFolder(icon)!=null
    fun isAnimatingPreview(icon:View)=animatingPreviews.containsKey(icon)

    @androidx.annotation.RequiresApi(33)
    fun backdrop(icon:View,crop:RectF):RenderNode? {
        val folder=openFolder(icon) ?: return null
        val dedicated=openPlates[folder]?.root?.get()?.takeIf {it.background is Material &&
            it.isShown && it.isHardwareAccelerated && it.width>0 && it.height>0}
        var panel:View?=dedicated
        if(dedicated==null)for(reference in openPanels[folder].orEmpty()){
            val candidate=reference.get() ?: continue
            if(!candidate.isShown || !candidate.isHardwareAccelerated || candidate.width<=0 ||
                candidate.height<=0 || candidate.alpha<=.01f || (candidate.background==null && candidate.drawable==null))continue
            if(candidate.alpha>(panel?.alpha ?: 0f))panel=candidate
        }
        val source=panel ?: return null
        panelTransform.reset()
        icon.transformMatrixToGlobal(panelTransform)
        source.transformMatrixToLocal(panelTransform)
        panelTransform.mapRect(crop)
        val frame=panelFrames.getOrPut(source){PanelFrame(RenderNode("CherryPick.openFolderBackdrop"))}
        val node=frame.node
        val time=android.view.animation.AnimationUtils.currentAnimationTimeMillis()
        if(frame.time!=time || !node.hasDisplayList() || node.width!=source.width || node.height!=source.height){
            node.setPosition(0,0,source.width,source.height)
            val target=node.beginRecording()
            try {
                if(source===dedicated)openPlates[folder]?.material?.drawPlate(target) else source.draw(target)
            }finally{node.endRecording()}
            frame.time=time
        }
        return node
    }
    private val main=Handler(Looper.getMainLooper())
    private val converted=WeakHashMap<Any,Boolean>()
    private val nativeShapes=android.util.LruCache<String,Path>(24)
    private val geometryLogs=HashSet<String>()
    private var geometryRevision=0L
    fun invalidateGeometry(){geometryRevision++;nativeShapes.evictAll()}
    private fun enabled()=PrefsHelper.enabled && PrefsHelper.blurEnabled && PrefsHelper.folderBlurEnabled
    private fun shortcut(view:View?)=view?.javaClass?.name=="com.android.launcher3.viewcontainer.ShortcutContainer"
    private fun enabled(view:View?)=if(shortcut(view))PrefsHelper.shortcutGlassEnabled else enabled()
    private fun openGlassEnabled() = PrefsHelper.enabled && when (FolderSettings.openMaterial) {
        OpenFolderSettings.CUSTOM -> FolderSettings.openStyle != null
        OpenFolderSettings.INHERIT -> enabled()
        else -> false
    }
    private fun style(view:View,large:Boolean=false)=if(shortcut(view))GlassStyle.icons().copy(extendedLens=true)
        else FolderSettings.style(view.context,large)
    private fun field(owner:Any,name:String):Any?=try {XposedHelpers.getObjectField(owner,name)}catch(_:Throwable){null}
    private class NativeShape(val path:Path,val descriptor:Long)
    private fun nativePath(view:View,bounds:Rect,radius:Float,info:Any?,sx:Int,sy:Int):NativeShape?=try {
        val loader=view.context.classLoader
        val type=when {sx==1 && sy==2 -> 15;sx==2 && sy==1 -> 16;sx==2 && sy==2 -> 1;else -> 2}
        val resolver=XposedHelpers.findClass("com.android.launcher3.uioverrides.states.blurdrawable.BlurTransitionDrawable",loader)
        val pair=XposedHelpers.callStaticMethod(resolver,"resolveCornerTypeAndWeight",type,info)!!
        val corner=XposedHelpers.callMethod(pair,"a")!!
        val weight=(XposedHelpers.callMethod(pair,"b") as Number).toFloat()
        val key="$type:${bounds.width()}:${bounds.height()}:$radius:$corner:$weight"
        val cached=nativeShapes[key] ?: run {
            // Only the OEM geometry helper is constructed: no capture producer,
            // render effect, animation subscription or native blur allocation.
            val wrapper=XposedHelpers.newInstance(XposedHelpers.findClass("com.android.launcher3.uioverrides.states.blurdrawable.GradientDrawableWrapper",loader)) as Drawable
            XposedHelpers.setIntField(wrapper,"mHostType",type)
            val utils=XposedHelpers.findClass("com.android.launcher3.uioverrides.states.blurdrawable.BlurUtils",loader)
            XposedHelpers.callMethod(wrapper,"setCornerType",XposedHelpers.callStaticMethod(utils,"toGradientStrokeCornerType",corner))
            XposedHelpers.callMethod(wrapper,"setConerWeight",weight)
            XposedHelpers.callMethod(wrapper,"setCornerRadius",radius)
            wrapper.setBounds(0,0,bounds.width(),bounds.height())
            if(geometryLogs.add("type:$type"))GlassLogger.i("FolderMaterial","OEM geometry: type=$type, inputRadius=$radius, outlineRadius=${XposedHelpers.getFloatField(wrapper,"mStrokeRadius")}, weight=$weight")
            Path(XposedHelpers.getObjectField(wrapper,"mStrokePath") as Path).also {if(!it.isEmpty)nativeShapes.put(key,it)}
        }
        Path(cached).apply {offset(bounds.left.toFloat(),bounds.top.toFloat())}.takeUnless {it.isEmpty}
            ?.let {NativeShape(it,SurfaceMaterial.descriptor("oem",type,corner.toString(),weight))}
    }catch(t:Throwable){
        if(geometryLogs.add(t.javaClass.name+":"+t.message))GlassLogger.e("FolderMaterial","OEM geometry unavailable; using native fallback clip",t)
        null
    }
    private class Material(val source:WeakReference<View>,val owner:WeakReference<Any>?,val fallback:Drawable?,
        val openPanel:Boolean=false,private val presentation:FolderPresentation?=null):Drawable(){
        private var opacity=255
        private var logged=false
        private val cachedBounds=Rect()
        private val cachedPath=Path()
        private var cachedRadius=Float.NaN
        private var cachedInfo:Any?=null
        private var cachedSpanX=0
        private var cachedSpanY=0
        private var cachedRevision=-1L
        private var pathFingerprint:Long?=null
        val origin = RectF()
        private val footprint = RectF()
        var progress = 1f

        fun drawPlate(canvas: Canvas) {
            val root = source.get() ?: return
            if (!openGlassEnabled() || progress <= 0f || root.width <= 0 || root.height <= 0) return
            val layout = presentation ?: return
            val square = layout.bounds
            if (square.isEmpty) return
            val side = square.width()
            footprint.set(square)
            val hasOrigin = !origin.isEmpty
            if (hasOrigin && progress < 1f) {
                footprint.set(
                    origin.left + (square.left - origin.left) * progress,
                    origin.top + (square.top - origin.top) * progress,
                    origin.right + (square.right - origin.right) * progress,
                    origin.bottom + (square.bottom - origin.bottom) * progress,
                )
            }
            val materialStyle = if (FolderSettings.openMaterial == OpenFolderSettings.CUSTOM)
                FolderSettings.openStyle ?: return else style(root)
            val radius = layout.radius
            val opacity = if (hasOrigin) 255 else (progress * 255).toInt()
            val save = canvas.save()
            try {
                canvas.translate(footprint.left, footprint.top)
                canvas.scale(footprint.width() / side, footprint.height() / side)
                canvas.translate(-square.left.toFloat(), -square.top.toFloat())
                val drawn = SurfaceMaterial.draw(canvas, square, root, this, radius,
                    alpha=opacity, style=materialStyle, local=footprint, allowLift=false)
                if (!drawn && materialStyle.openFolderBackdrop) {
                    SurfaceMaterial.draw(canvas, square, root, this, radius,
                        alpha=opacity, style=style(root), local=footprint, allowLift=false)
                }
            } finally { canvas.restoreToCount(save) }
        }
        // Called only from the owner's current onDraw. Scheduling another
        // invalidation here would request a new frame for a value already
        // applied to this one.
        fun setDrawOpacity(alpha:Int){opacity=alpha.coerceIn(0,255)}
        // The drawing view, when known. A folder drag sets this drawable as the
        // DragView background, which moves Drawable.callback to that ImageView;
        // after the drop a stale callback would map the folder plate onto the
        // detached DragView and route its invalidations there.
        var drawingHost:View?=null
        override fun draw(canvas:Canvas){
            if (presentation != null) return
            val host=callback as? View
            val view=drawingHost ?: host?.takeIf {it.background===this || (it as? ImageView)?.drawable===this} ?: source.get() ?: host ?: return
            val active = if (openPanel) openGlassEnabled() else enabled(source.get())
            if(!active) {fallback?.bounds=bounds;fallback?.draw(canvas);return}
            if(openPanel && view is ImageView &&
                plateHosts[view]?.get()?.let(openPlates::get)?.presentation?.bounds?.isEmpty == false &&
                WallpaperHelper.getFolderWallpaper(view.context)!=null)return
            if(opacity==0)return
            val native=owner?.get()
            val old=fallback?.bounds?.let(::Rect)
            val outline=Outline()
            try {fallback?.bounds=bounds;fallback?.getOutline(outline)}finally{if(old!=null)fallback?.bounds=old}
            val radius=try {native?.let {XposedHelpers.getFloatField(it,"mRadius")}}catch(_:Throwable){null}
                ?: outline.radius.coerceAtLeast(0f)
            val span=if(native!=null)field(native,"mCreateSpanXY") as? IntArray else null
            val info=source.get()?.tag
            val sx=(try {info?.let {XposedHelpers.callMethod(it,"getSpanX")} as? Int}catch(_:Throwable){null}) ?: span?.getOrNull(0) ?: 1
            val sy=(try {info?.let {XposedHelpers.callMethod(it,"getSpanY")} as? Int}catch(_:Throwable){null}) ?: span?.getOrNull(1) ?: 1
            val path=cachedPath
            if(cachedBounds!=bounds || cachedRadius!=radius || cachedInfo!==info || cachedSpanX!=sx || cachedSpanY!=sy || cachedRevision!=geometryRevision){
            path.reset()
            pathFingerprint=null
            if(native!=null){
                nativePath(view,bounds,radius,info,sx,sy)?.let {path.set(it.path);pathFingerprint=it.descriptor}
            }
            @Suppress("UNCHECKED_CAST")
            val clip=field(view,"mSmoothClipPathFunction") as? BiConsumer<Path,RectF>
            if(path.isEmpty && clip!=null)try {
                clip.accept(path,RectF(bounds))
                if(!path.isEmpty)pathFingerprint=SurfaceMaterial.descriptor("smooth",System.identityHashCode(clip))
            }catch(_:Throwable){}
            if(path.isEmpty && native!=null)try {
                val manager=XposedHelpers.findClass("com.android.launcher3.util.SmoothRoundedManager",view.context.classLoader)
                XposedHelpers.callStaticMethod(manager,"createIconFolderClipPath",path,RectF(bounds),radius,radius,sx,sy)
                if(!path.isEmpty)pathFingerprint=SurfaceMaterial.descriptor("icon",sx,sy)
            }catch(_:Throwable){}
            cachedBounds.set(bounds);cachedRadius=radius;cachedInfo=info;cachedSpanX=sx;cachedSpanY=sy;cachedRevision=geometryRevision
            }
            if(!logged){logged=true;GlassLogger.i("FolderMaterial","Native shape: radius=$radius, path=${!path.isEmpty}, bounds=$bounds, callback=${callback?.javaClass?.simpleName}")}
            val materialStyle = if (openPanel && FolderSettings.openMaterial == OpenFolderSettings.CUSTOM)
                FolderSettings.openStyle ?: return else style(source.get() ?: view,native!=null && sx>1 && sy>1)
            val panelRadius = if (openPanel && (!radius.isFinite() || radius<=0f)) {
                minOf(minOf(bounds.width(), bounds.height()) * .15f, 34f * view.resources.displayMetrics.density)
            } else radius
            val save=canvas.save()
            try {
                if(!SurfaceMaterial.draw(canvas,bounds,view,this,panelRadius,path.takeUnless {it.isEmpty},alpha=opacity,style=materialStyle,nativeShape=if(path.isEmpty)fallback else null,pathFingerprint=pathFingerprint,fallback=fallback)){
                    fallback?.bounds=bounds;fallback?.draw(canvas)
                }
            } finally { canvas.restoreToCount(save) }
        }
        override fun setAlpha(alpha:Int){if(opacity!=alpha){opacity=alpha;invalidateSelf()}}
        override fun getAlpha()=opacity
        override fun setColorFilter(filter:ColorFilter?){}
        @Deprecated("Deprecated in Java")override fun getOpacity()=PixelFormat.TRANSLUCENT
    }
    private fun updatePanel(view: ImageView) {
        val current = view.background
        if (openGlassEnabled()) {
            if (current !is Material) {
                view.background = Material(WeakReference(view), null, current, openPanel = true)
            }
        } else if (current is Material && current.openPanel) view.background = current.fallback
    }
    private fun updateOpenPlate(folder: View) {
        val root=field(folder,"mFolderContentRoot") as? View ?: return
        val old=openPlates[folder]
        val usePlate=nativePlateMotionAvailable && openGlassEnabled()
        if(usePlate && old==null){
            val presentation = FolderPresentation.create(folder, root) ?: return
            val plate = OpenPlate(root, presentation)
            plate.material.progress = if (folder.isAttachedToWindow) 1f else 0f
            openPlates[folder] = plate
            (field(folder, "mContent") as? View)?.let { clippedPagers[it] = plate }
            root.background = plate.material
            if (folder.isAttachedToWindow) {
                applyOpenPlate(folder, plate)
                WallpaperHelper.openFolderVisible = true
            }
            val listener = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                if (openPlates[view] === plate) applyOpenPlate(view, plate)
            }
            plate.layoutListener = listener
            folder.addOnLayoutChangeListener(listener)
        } else if(!usePlate && old!=null){
            old.motion?.cancel()
            old.layoutListener?.let(folder::removeOnLayoutChangeListener)
            old.presentation.restore()
            (field(folder, "mContent") as? View)?.let(clippedPagers::remove)
            if(root.background===old.material)root.background=old.material.fallback
            openPlates.remove(folder)
            WallpaperHelper.openFolderVisible=false
        }
    }
    private fun applyOpenPlate(folder: View, plate: OpenPlate) {
        val root = plate.root.get() ?: return
        if (field(folder, "mDragInProgress") == true) return
        runCatching {
            if (plate.presentation.prepare(root)) {
                plate.presentation.setProgress(plate.material.progress)
                root.invalidate()
            }
        }.onFailure {
            GlassLogger.limited("FolderMaterial", "open-layout") { "Open folder layout unavailable: ${it.message}" }
        }
    }

    private fun animateOpenPlate(folder: View, plate: OpenPlate, animator: Animator, opening: Boolean) {
        plate.motion?.cancel()
        val icon = (NativeIconAccess.call(folder, "getFolderIcon") ?: field(folder, "mFolderIcon")) as? View
        if (icon != null) {
            animatingPreviews[icon] = animator
            icon.invalidate()
        }
        plate.preview = icon?.let { NativeIconAccess.call(it, "getItemIconPreview") as? View ?: it }?.let(::WeakReference)
        val start = plate.material.progress
        val movingContent = field(folder, "mDragInProgress") != true
        if (start == 0f || start == 1f) plate.material.origin.setEmpty()
        applyOpenPlate(folder, plate)
        val target = if (opening) 1f else 0f
        val nativeDuration = animator.totalDuration.takeIf { it > 0L } ?: if (opening) 320L else 290L
        val curve = android.view.animation.PathInterpolator(.38f, 0f, .28f, 1f)
        plate.motion=ValueAnimator.ofFloat(0f,1f).apply {
            duration=nativeDuration
            interpolator=android.view.animation.LinearInterpolator()
            addUpdateListener { driver ->
                val root=plate.root.get()
                if(root?.isAttachedToWindow==true && root.background===plate.material) {
                    val fraction=(animator as? AnimatorSet)?.currentPlayTime
                        ?.let { (it.toFloat()/nativeDuration).coerceIn(0f,1f) }
                        ?: driver.animatedFraction
                    plate.material.progress=start+(target-start)*curve.getInterpolation(fraction)
                    if (movingContent) {
                        plate.presentation.setProgress(plate.material.progress)
                    }
                    folder.invalidate()
                    (folder.parent as? View)?.invalidate()
                    IconGlassHook.requestLiveFrame()
                } else cancel()
            }
            start()
        }
    }
    private fun installOpenPlateDrawing() {
        val drawChild=ViewGroup::class.java.getDeclaredMethod(
            "drawChild",Canvas::class.java,View::class.java,Long::class.javaPrimitiveType)
        ModuleHooks.hookMethod(drawChild,object:XC_MethodHook(){
            override fun beforeHookedMethod(param:MethodHookParam) {
                val folder=param.args[1] as View
                val clipped = clippedPagers[folder]
                if (clipped != null && clipped.root.get() === param.thisObject &&
                    clipped.material.progress >= .985f && !clipped.presentation.clipPath.isEmpty
                ) {
                    val canvas = param.args[0] as Canvas
                    param.setObjectExtra("cpiFolderPagerSave", canvas.save())
                    canvas.clipPath(clipped.presentation.clipPath)
                    return
                }
                val plate=openPlates[folder] ?: return
                val root=plate.root.get() ?: return
                val parent=param.thisObject as ViewGroup
                if(folder.parent!==parent || folder.visibility!=View.VISIBLE || root.background!==plate.material) return
                val canvas=param.args[0] as Canvas
                runCatching {
                    val preview=plate.preview?.get()
                    if (plate.material.origin.isEmpty && plate.nativeAnimation!=null && preview?.isAttachedToWindow==true &&
                        preview.width>0 && preview.height>0) {
                        plate.transform.reset()
                        preview.transformMatrixToGlobal(plate.transform)
                        root.transformMatrixToLocal(plate.transform)
                        plate.source.set(0f,0f,preview.width.toFloat(),preview.height.toFloat())
                        plate.transform.mapRect(plate.source)
                        plate.material.origin.set(plate.source)
                    }
                    plate.transform.reset()
                    root.transformMatrixToGlobal(plate.transform)
                    parent.transformMatrixToLocal(plate.transform)
                    val save=canvas.save()
                    try {
                        canvas.concat(plate.transform)
                        plate.material.drawPlate(canvas)
                    } finally { canvas.restoreToCount(save) }
                }.onFailure { error ->
                    GlassLogger.limited("FolderMaterial","open-plate") { "Open folder plate unavailable: ${error.message}" }
                }
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                val save = param.getObjectExtra("cpiFolderPagerSave") as? Int ?: return
                (param.args[0] as Canvas).restoreToCount(save)
            }
        })
    }
    private fun replace(owner:Any,view:View):Boolean {
        if(field(owner,"mBgDrawable") is Material)return true
        val controller=field(owner,"mBlurProp")
        // Retire the producer and animation subscription before dropping its
        // drawable. A hidden native blur would still spend GPU/capture work.
        if(controller!=null){
            XposedHelpers.callMethod(controller,"unRegisterBlurTransitionAnim")
            XposedHelpers.callMethod(controller,"recycle")
            XposedHelpers.setObjectField(owner,"mBlurProp",null)
        }
        val fallback=try {XposedHelpers.callMethod(owner,"getNormalDrawable",view.context) as? Drawable}catch(_:Throwable){null}
        XposedHelpers.setObjectField(owner,"mBgDrawable",Material(WeakReference(view),WeakReference(owner),fallback))
        GlassLogger.i("FolderMaterial","Custom plate installed; native controller retired=${controller!=null}")
        return true
    }
    fun attachShortcut(view:View){
        if(!enabled(view))return
        val background=NativeIconAccess.field(view,"previewBackground") ?: NativeIconAccess.call(view,"getPreviewBackground") ?: return
        if(field(background,"mBgDrawable") is Material)return
        val activity=NativeIconAccess.call(view,"getLauncher") ?: return
        backgrounds[background]=State(WeakReference(view.context),WeakReference(view),WeakReference(activity))
        // On Launcher 17.3.9 setBackground takes IGroupView, while
        // ShortcutContainer does not implement it. Replacement installs the
        // material in mBgDrawable; the separate GridRecyclerView owns the
        // normal shortcut plate. Never call the incompatible folder overload.
        replace(background,view)
    }
    fun onSettingsChanged(){
        if(Looper.myLooper()!=Looper.getMainLooper()){main.post {onSettingsChanged()};return}
        for((background,state) in backgrounds.strongSnapshot()){
            val view=state.view.get() ?: continue
            val custom=field(background,"mBgDrawable") is Material
            if(custom==enabled(view))continue
            try {
                val context=state.context.get() ?: continue
                val activity=state.activity.get() ?: continue
                XposedHelpers.callMethod(background,"initBgDrawable",context,view,activity)
                if (!IconGlassHook.isAppearanceRedrawPending(view)) view.invalidate()
                GlassLogger.i("FolderMaterial",if(enabled())"Native folder blur disabled" else "Native folder blur restored")
            }catch(t:Throwable){GlassLogger.e("FolderMaterial","Folder producer switch failed",t)}
        }
        for(view in panels.toList()){
            updatePanel(view)
            if (!IconGlassHook.isAppearanceRedrawPending(view)) view.invalidate()
        }
        for(folder in openPanels.keys.toList())updateOpenPlate(folder)
    }
    fun install(loader:ClassLoader){
        val type=XposedHelpers.findClassIfExists("com.android.launcher3.folder.OplusPreviewBackground",loader) ?: return
        XposedHelpers.findClassIfExists("com.android.launcher3.folder.FolderRoundImageView",loader)?.let {image ->
            ModuleHooks.hookAllMethods(image,"onDraw",object:XC_MethodHook(){
                override fun beforeHookedMethod(param:MethodHookParam){
                    val view=param.thisObject as? ImageView ?: return
                    if (previewBackground.get() === view) {
                        param.result = null
                        return
                    }
                    val material=view.drawable as? Material ?: return
                    val canvas=param.args.firstOrNull() as? Canvas ?: return
                    if(!enabled(material.source.get()))return
                    // The non-blur ImageView branch would clip our exact native
                    // contour a second time using the older fallback shape.
                    material.setBounds(0,0,view.width,view.height)
                    val cover = if(field(view,"mDrawCoverDrawable")==true) field(view,"mCoverDrawable") as? Drawable else null
                    if(cover!=null){
                        cover.bounds=material.bounds;cover.draw(canvas)
                    }
                    // Cover alpha is transient. Do not retain the final faded-out
                    // value after the OEM stops drawing its transition cover.
                    material.setDrawOpacity(255-(cover?.alpha ?: 0))
                    // Reclaim invalidations from a finished folder DragView.
                    if(material.callback!==view && (material.callback as? View)?.isAttachedToWindow!=true)material.callback=view
                    material.drawingHost=view
                    try {material.draw(canvas)}finally{material.drawingHost=null}
                    param.result=null
                }
            })
        }
        ModuleHooks.hookAllMethods(type,"drawBackground",object:XC_MethodHook(){
            override fun beforeHookedMethod(param:MethodHookParam){
                if(param.args.size<2)return
                val preview = previewBackground.get()
                if (preview != null && field(param.thisObject, "mBgView") === preview) {
                    param.result = null
                    return
                }
                val material=field(param.thisObject,"mBgDrawable") as? Material ?: return
                if(!enabled(material.source.get()))return
                val canvas=param.args.firstOrNull() as? Canvas ?: return
                val params=param.args.getOrNull(1) ?: return
                val view=field(param.thisObject,"mInvalidateDelegate") as? View ?: return
                try {
                    // Native hover/resize hides mBgView and enters this overload.
                    // Its stock new-blur branch accepts only BlurTransitionDrawable.
                    val bounds=XposedHelpers.callStaticMethod(type,"toConvertBgBounds",params,view) as? Rect ?: return
                    val radius=(XposedHelpers.callMethod(params,"getRadius") as? Number)?.toFloat() ?: return
                    val info=param.args.getOrNull(2) ?: view.tag
                    val sx=(info?.let {XposedHelpers.callMethod(it,"getSpanX")} as? Int) ?: 1
                    val sy=(info?.let {XposedHelpers.callMethod(it,"getSpanY")} as? Int) ?: 1
                    val shape=nativePath(view,bounds,radius,info,sx,sy)
                    val path=shape?.path ?: Path()
                    val manager=XposedHelpers.findClass("com.android.launcher3.util.SmoothRoundedManager",loader)
                    if(path.isEmpty)XposedHelpers.callStaticMethod(manager,"createIconFolderClipPath",path,RectF(bounds),radius,radius,sx,sy)
                    val fingerprint=shape?.descriptor ?: SurfaceMaterial.descriptor("icon",sx,sy)
                    if(SurfaceMaterial.draw(canvas,bounds,view,material,radius,path,alpha=material.alpha,style=style(view,sx>1 && sy>1),pathFingerprint=fingerprint)){
                        if(converted.put(param.thisObject,true)==null)GlassLogger.i("FolderMaterial","Native hover/resize material: bounds=$bounds, radius=$radius")
                        param.result=null
                    }
                }catch(t:Throwable){GlassLogger.e("FolderMaterial","Converted native material failed",t)}
            }
        })
        ModuleHooks.hookAllMethods(type,"initBgDrawable",object:XC_MethodHook(){
            override fun beforeHookedMethod(param:MethodHookParam){
                val context=param.args.getOrNull(0) as? Context ?: return
                val view=param.args.getOrNull(1) as? View ?: return
                val activity=param.args.getOrNull(2) ?: return
                backgrounds[param.thisObject]=State(WeakReference(context),WeakReference(view),WeakReference(activity))
            }
            override fun afterHookedMethod(param:MethodHookParam){
                if(param.hasThrowable())return
                val view=param.args.getOrNull(1) as? View ?: return
                if(!enabled(view))return
                try {
                    if(field(param.thisObject,"mBgDrawable") !is Material){
                        replace(param.thisObject,view)
                        XposedHelpers.callMethod(param.thisObject,"setBackground",view)
                    }
                }catch(t:Throwable){GlassLogger.e("FolderMaterial","Folder attachment failed",t)}
            }
        })
        ModuleHooks.hookAllMethods(type,"initBlurDrawable",object:XC_MethodHook(){
            override fun beforeHookedMethod(param:MethodHookParam){
                val view=param.args.getOrNull(1) as? View ?: return
                if(!enabled(view))return
                try {if(replace(param.thisObject,view))param.result=null}
                catch(t:Throwable){GlassLogger.e("FolderMaterial","Native producer retirement failed",t)}
            }
        })
        val folder=XposedHelpers.findClassIfExists("com.android.launcher3.folder.OplusFolder",loader)
        if(folder!=null)ModuleHooks.hookAllMethods(folder,"onFinishInflate",object:XC_MethodHook(){
            override fun afterHookedMethod(param:MethodHookParam){
                val container=param.thisObject as? View ?: return
                val installed=ArrayList<WeakReference<ImageView>>(2)
                for(name in listOf("mContentBackground","mContentAnimationBackground")){
                    val view=field(param.thisObject,name) as? ImageView ?: continue
                    panels.add(view)
                    plateHosts[view]=WeakReference(container)
                    installed.add(WeakReference(view))
                    updatePanel(view)
                }
                if(installed.isNotEmpty())openPanels[container]=installed
                updateOpenPlate(container)
            }
        })
        if(folder!=null) {
            installOpenPlateDrawing()
            ModuleHooks.hookAllMethods(folder,"centerAboutIcon",object:XC_MethodHook(){
                override fun afterHookedMethod(param:MethodHookParam) {
                    if (param.hasThrowable()) return
                    val container = param.thisObject as? View ?: return
                    for (panel in openPanels[container].orEmpty()) panel.get()?.let(::updatePanel)
                    updateOpenPlate(container)
                }
            })

        }
        XposedHelpers.findClassIfExists("com.android.launcher3.folder.FolderExtImplV2",loader)?.let {type ->
            nativePlateMotionAvailable=type.declaredMethods.any {
                it.name=="getFolderAnimator" &&
                    it.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType)) &&
                    Animator::class.java.isAssignableFrom(it.returnType)
            }
            ModuleHooks.hookAllMethods(type,"getFolderAnimator",object:XC_MethodHook(){
                override fun afterHookedMethod(param:MethodHookParam){
                    if(param.hasThrowable())return
                    val folder=NativeIconAccess.call(param.thisObject,"getHostView") as? View ?: return
                    val plate=openPlates[folder] ?: return
                    val opening=param.args.firstOrNull() as? Boolean ?: return
                    val animator=param.result as? Animator ?: return
                    if (FolderSettings.centered && field(folder, "mDragInProgress") != true) {
                        runCatching { FolderPresentation.tune(animator, opening) }.onFailure {
                            GlassLogger.limited("FolderMaterial", "spring") { "Using stock folder springs: ${it.message}" }
                        }
                    }
                    animator.addListener(object:AnimatorListenerAdapter(){
                        override fun onAnimationStart(animation:Animator) {
                            plate.nativeAnimation=animation
                            if(opening)WallpaperHelper.openFolderVisible=true
                            animateOpenPlate(folder,plate,animation,opening)
                        }
                        private var cancelled = false
                        override fun onAnimationCancel(animation: Animator) {
                            cancelled = true
                            finish(animation)
                        }

                        override fun onAnimationEnd(animation: Animator) = finish(animation)

                        private fun finish(animation: Animator) {
                            val icon = (NativeIconAccess.call(folder, "getFolderIcon") ?: field(folder, "mFolderIcon")) as? View
                            if (icon != null && animatingPreviews[icon] === animation) {
                                animatingPreviews.remove(icon)
                                icon.invalidate()
                            }
                            if(plate.nativeAnimation!==animation)return
                            plate.nativeAnimation=null
                            plate.motion?.cancel()
                            if (!cancelled || !folder.isAttachedToWindow) {
                                plate.material.progress = if (opening && !cancelled) 1f else 0f
                                plate.presentation.setProgress(plate.material.progress)
                            }
                            if (!opening || cancelled) WallpaperHelper.openFolderVisible = false
                            plate.root.get()?.invalidate()
                            folder.invalidate()
                            (folder.parent as? View)?.invalidate()
                        }
                    })
                }
            })
        }
        // Full-workspace blur belongs to the launcher transition controller.
        // Only folder plate producers above are replaced by our material.
    }
}
