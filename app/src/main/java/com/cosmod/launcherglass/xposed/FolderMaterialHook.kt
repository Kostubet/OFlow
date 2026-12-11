package com.cosmod.launcherglass.xposed

import android.animation.Animator
import com.cosmod.launcherglass.util.WallpaperHelper
import android.animation.AnimatorListenerAdapter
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
import com.cosmod.launcherglass.ui.onextbox.addOplusSmoothRoundRect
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
            val radius = kind.radius(minOf(local.width(), local.height()),
                (NativeIconAccess.call(view, "getItemRadius") as? Number)?.toFloat() ?: 0f)
            val path = closedFolderPath(local, radius, kind).path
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
    private var workspaceBlurAvailable = false
    private val blurredDragLayers = WeakHashMap<View, OpenPlate>()
    private class OpenPlate(root: View, val presentation: FolderPresentation) {
        val root = WeakReference(root)
        val material = Material(this.root, null, root.background, openPanel = true, presentation = presentation)
        val transform = Matrix()
        val source = RectF()
        var active = false
        var phase: ValueAnimator? = null
        var backdrop: FolderWorkspaceBlur? = null
        var layoutListener: View.OnLayoutChangeListener? = null
    }
    private val openPlates=WeakHashMap<View,OpenPlate>()
    private val clippedPagers=WeakHashMap<View,OpenPlate>()
    private val animatingPreviews = WeakHashMap<View, WeakReference<Animator>>()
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
    fun isAnimatingPreview(icon: View) = animatingPreviews[icon]?.get() != null

    @androidx.annotation.RequiresApi(33)
    fun backdrop(icon:View,crop:RectF):RenderNode? {
        val folder=openFolder(icon) ?: return null
        val dedicated=openPlates[folder]?.root?.get()?.takeIf {openPlates[folder]?.active==true && it.background is Material &&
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
    private fun configuredCorner(view: View?) =
        if (shortcut(view)) PrefsHelper.iconRounding else PrefsHelper.folderRounding
    private fun openGlassEnabled() = PrefsHelper.enabled && when (FolderSettings.openMaterial) {
        OpenFolderSettings.CUSTOM -> FolderSettings.openStyle != null
        OpenFolderSettings.INHERIT -> enabled()
        else -> false
    }
    private fun style(view:View,large:Boolean=false)=if(shortcut(view))GlassStyle.icons().copy(extendedLens=true)
        else FolderSettings.style(view.context,large)
    private fun field(owner:Any,name:String):Any?=try {XposedHelpers.getObjectField(owner,name)}catch(_:Throwable){null}
    private class NativeShape(val path:Path,val descriptor:Long)
    private fun closedFolderPath(bounds: Rect, radius: Float, kind: FolderPreviewKind): NativeShape {
        val rect = RectF(bounds)
        val path = Path()
        addSmoothCorner(path, rect, radius)
        return NativeShape(path, SurfaceMaterial.descriptor("folder", kind.ordinal))
    }

    private fun addSmoothCorner(path: Path, rect: RectF, radius: Float) {
        if (radius <= 0f || !addOplusSmoothRoundRect(path, rect, radius) || path.isEmpty) {
            path.rewind()
            path.addRoundRect(rect, radius, radius, Path.Direction.CW)
        }
    }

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
        private val platePaint=Paint(Paint.ANTI_ALIAS_FLAG)
        private val scratchOldBounds=Rect()
        private val scratchOutline=Outline()
        private val scratchRectF=RectF()
        private var cachedRadius=Float.NaN
        private var cachedInfo:Any?=null
        private var cachedSpanX=0
        private var cachedSpanY=0
        private var cachedRevision=-1L
        private var pathFingerprint:Long?=null
        val origin = RectF()
        var progress = 0f
        var showWorkspaceThroughGlass = false

        fun drawPlate(canvas: Canvas) {
            val root = source.get() ?: return
            if (!openGlassEnabled() || progress <= 0f || root.width <= 0 || root.height <= 0) return
            val layout = presentation ?: return
            val panel = layout.bounds
            val footprint = layout.frame
            if (panel.isEmpty || footprint.isEmpty) return
            val materialStyle = if (FolderSettings.openMaterial == OpenFolderSettings.CUSTOM)
                FolderSettings.openStyle ?: return else style(root)
            val radius = layout.radius
            // The live workspace remains behind the material as the folder expands.
            val plateAlpha = if (showWorkspaceThroughGlass) 139 else 255
            val opacity = (plateAlpha * progress * (2f - progress)).toInt()
            val save = canvas.save()
            try {
                canvas.clipPath(layout.clipPath)
                canvas.translate(footprint.left, footprint.top)
                canvas.scale(footprint.width() / panel.width(), footprint.height() / panel.height())
                canvas.translate(-panel.left.toFloat(), -panel.top.toFloat())
                val drawn = SurfaceMaterial.draw(canvas, panel, root, this, radius,
                    alpha=opacity, style=materialStyle, local=footprint, allowLift=false)
                val fallbackDrawn = !drawn && materialStyle.openFolderBackdrop &&
                    SurfaceMaterial.draw(canvas, panel, root, this, radius,
                        alpha=opacity, style=style(root), local=footprint, allowLift=false)
                if (!drawn && !fallbackDrawn) {
                    val color = materialStyle.plateColor ?: PrefsHelper.iconPalette.background
                    platePaint.color = color
                    platePaint.alpha = opacity * materialStyle.opacity.coerceIn(0, 100) / 100
                    canvas.drawRoundRect(panel.left.toFloat(), panel.top.toFloat(),
                        panel.right.toFloat(), panel.bottom.toFloat(), radius, radius, platePaint)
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
                plateHosts[view]?.get()?.let(openPlates::get)?.active == true &&
                WallpaperHelper.getFolderWallpaper(view.context)!=null)return
            if(opacity==0)return
            val native=owner?.get()
            val fb=fallback
            val old=if(fb!=null) scratchOldBounds.apply {set(fb.bounds)} else null
            val outline=scratchOutline.apply {setEmpty()}
            try {fb?.bounds=bounds;fb?.getOutline(outline)}finally{if(fb!=null && old!=null)fb.bounds=old}
            val rawRadius=try {native?.let {XposedHelpers.getFloatField(it,"mRadius")}}catch(_:Throwable){null}
                ?: outline.radius.coerceAtLeast(0f)
            val span=if(native!=null)field(native,"mCreateSpanXY") as? IntArray else null
            val info=source.get()?.tag
            val sx=(try {info?.let {XposedHelpers.callMethod(it,"getSpanX")} as? Int}catch(_:Throwable){null}) ?: span?.getOrNull(0) ?: 1
            val sy=(try {info?.let {XposedHelpers.callMethod(it,"getSpanY")} as? Int}catch(_:Throwable){null}) ?: span?.getOrNull(1) ?: 1
            val kind = source.get()?.let { FolderPreviewKind.classify(it.javaClass.name, sx, sy) }
            val edge = minOf(bounds.width(), bounds.height())
            val customCorner = if (openPanel) -1 else configuredCorner(source.get())
            val radius = if (customCorner >= 0) edge * (customCorner / 100f)
                else kind?.radius(edge, rawRadius) ?: rawRadius
            val path=cachedPath
            if(cachedBounds!=bounds || cachedRadius!=radius || cachedInfo!==info || cachedSpanX!=sx || cachedSpanY!=sy || cachedRevision!=geometryRevision){
            path.reset()
            pathFingerprint=null
            if (customCorner >= 0 && kind == null) {
                addSmoothCorner(path, RectF(bounds), radius)
                pathFingerprint = SurfaceMaterial.descriptor("custom folder", customCorner)
            } else if(kind != null) {
                val shape = closedFolderPath(bounds, radius, kind)
                path.set(shape.path)
                pathFingerprint = if (customCorner >= 0) SurfaceMaterial.descriptor("custom folder", kind.ordinal, customCorner)
                    else shape.descriptor
            } else if(native!=null){
                nativePath(view,bounds,radius,info,sx,sy)?.let {path.set(it.path);pathFingerprint=it.descriptor}
            }
            @Suppress("UNCHECKED_CAST")
            val clip=field(view,"mSmoothClipPathFunction") as? BiConsumer<Path,RectF>
            if(path.isEmpty && clip!=null)try {
                clip.accept(path,RectF(bounds))
                if(!path.isEmpty)pathFingerprint=SurfaceMaterial.descriptor("smooth",System.identityHashCode(clip))
            }catch(_:Throwable){}
            if(path.isEmpty && native!=null)try {
                smoothFolderClipMethod(view.context.classLoader)?.invoke(
                    null,path,scratchRectF.apply {set(bounds)},radius,radius,sx,sy
                )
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
        if (usePlate && old == null) {
            val presentation = FolderPresentation.create(folder, root) ?: return
            val plate = OpenPlate(root, presentation)
            openPlates[folder] = plate
            (field(folder, "mContent") as? View)?.let { clippedPagers[it] = plate }
            val listener = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                val currentRoot = plate.root.get()
                if (plate.active && currentRoot != null && plate.presentation.prepare(currentRoot)) {
                    renderOpenPlate(view, plate, plate.material.progress)
                }
            }
            plate.layoutListener = listener
            folder.addOnLayoutChangeListener(listener)
        } else if (!usePlate && old != null) {
            old.layoutListener?.let(folder::removeOnLayoutChangeListener)
            releaseOpenPlate(old)
            (field(folder, "mContent") as? View)?.let(clippedPagers::remove)
            openPlates.remove(folder)
        }
    }

    private fun releaseOpenPlate(plate: OpenPlate) {
        plate.phase?.cancel()
        plate.phase = null
        plate.backdrop?.let { backdrop ->
            backdrop.dragLayer.get()?.let { parent ->
                if (blurredDragLayers[parent] === plate) blurredDragLayers.remove(parent)
            }
            backdrop.clear()
            plate.backdrop = null
        }
        if (!plate.active && plate.presentation.bounds.isEmpty) return
        plate.active = false
        plate.material.progress = 0f
        plate.material.showWorkspaceThroughGlass = false
        plate.presentation.restore()
        val root = plate.root.get()
        if (root?.background === plate.material) root.background = plate.material.fallback
        root?.invalidate()
        WallpaperHelper.openFolderVisible = false
    }

    private fun renderOpenPlate(folder: View, plate: OpenPlate, progress: Float) {
        plate.material.progress = progress
        plate.presentation.setProgress(progress, plate.material.origin)
        plate.backdrop?.setProgress(progress)
        plate.root.get()?.invalidate()
        folder.invalidate()
        (folder.parent as? View)?.invalidate()
    }

    private fun prepareOpenPlateMotion(folder: View, plate: OpenPlate, opening: Boolean, nativeMotion: Animator) {
        val root = plate.root.get() ?: return
        if (!folder.isAttachedToWindow || field(folder, "mDragInProgress") == true ||
            field(folder, "mIsOpenForRename") == true || (!opening && !plate.active)
        ) {
            releaseOpenPlate(plate)
            return
        }
        val icon = (NativeIconAccess.call(folder, "getFolderIcon") ?: field(folder, "mFolderIcon")) as? View
            ?: return
        val preview = NativeIconAccess.call(icon, "getItemIconPreview") as? View ?: icon
        if (!preview.isAttachedToWindow || preview.width <= 0 || preview.height <= 0) return
        if (!plate.active || plate.material.progress == 1f) {
            plate.transform.reset()
            preview.transformMatrixToGlobal(plate.transform)
            root.transformMatrixToLocal(plate.transform)
            plate.source.set(0f, 0f, preview.width.toFloat(), preview.height.toFloat())
            plate.transform.mapRect(plate.source)
            if (plate.source.isEmpty) return
            plate.material.origin.set(plate.source)
        }
        if (!plate.presentation.prepare(root)) return
        val target = if (opening) 1f else 0f
        val start = plate.material.progress
        val baseDuration = if (opening) 260L else 225L
        val stockDuration = nativeMotion.totalDuration - nativeMotion.startDelay
        val duration = (baseDuration * kotlin.math.abs(target - start)).toLong().coerceAtLeast(1L)
            .let { if (stockDuration in 80L..600L) minOf(it, stockDuration) else it }
        val materialMotion = ValueAnimator.ofFloat(start, target).apply {
            this.duration = duration
            interpolator = android.animation.TimeInterpolator(FolderPresentation::ease)
            addUpdateListener {
                if (plate.active) renderOpenPlate(folder, plate, it.animatedValue as Float)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (plate.phase === animation) plate.phase = null
                }
            })
        }
        // The launcher owns the live icon views, their springs and its folder lifecycle.
        nativeMotion.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationStart(animation: Animator) {
                plate.phase?.cancel()
                plate.phase = materialMotion
                plate.active = true
                root.background = plate.material
                WallpaperHelper.openFolderVisible = true
                animatingPreviews[icon] = WeakReference(animation)
                icon.invalidate()
                renderOpenPlate(folder, plate, start)
                materialMotion.start()
            }

            override fun onAnimationCancel(animation: Animator) {
                if (plate.phase === materialMotion) materialMotion.cancel()
                clearPreview(animation)
            }

            override fun onAnimationEnd(animation: Animator) {
                clearPreview(animation)
            }

            private fun clearPreview(animation: Animator) {
                if (animatingPreviews[icon]?.get() === animation) animatingPreviews.remove(icon)
            }
        })
        if (opening) prepareWorkspaceBlur(folder, plate)
    }

    private fun prepareWorkspaceBlur(folder: View, plate: OpenPlate) {
        if (!workspaceBlurAvailable || plate.backdrop != null) return
        val dragLayer = folder.parent as? View ?: return
        if (dragLayer.javaClass.name != "com.android.launcher3.OplusDragLayer") return
        val launcher = NativeIconAccess.call(folder, "getLauncher") ?: return
        val workspace = NativeIconAccess.call(launcher, "getWorkspace") as? View ?: return
        val hotseat = NativeIconAccess.call(launcher, "getHotseat") as? View ?: return
        if (!workspace.isAttachedToWindow || !hotseat.isAttachedToWindow ||
            !workspace.isHardwareAccelerated || workspace.rootView !== folder.rootView
        ) return
        val pageIndicator = NativeIconAccess.call(workspace, "getPageIndicator") as? View
        plate.backdrop = FolderWorkspaceBlur(dragLayer, listOfNotNull(workspace, hotseat, pageIndicator), launcher)
        blurredDragLayers[dragLayer] = plate
        plate.material.showWorkspaceThroughGlass = true
    }

    private fun installWorkspaceBlur(loader: ClassLoader) {
        val dragLayer = XposedHelpers.findClassIfExists("com.android.launcher3.OplusDragLayer", loader) ?: return
        val show = runCatching { dragLayer.getDeclaredMethod("showGaussianBlurViewForFolder") }.getOrNull() ?: return
        val hide = runCatching {
            dragLayer.getDeclaredMethod("hideGaussianBlurViewForFolder", Boolean::class.javaPrimitiveType)
        }.getOrNull() ?: return
        val keepWorkspaceVisible = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val parent = param.thisObject as? View ?: return
                if (blurredDragLayers[parent]?.backdrop == null) return
                param.result = null
            }
        }
        ModuleHooks.hookMethod(show, keepWorkspaceVisible)
        ModuleHooks.hookMethod(hide, keepWorkspaceVisible)
        workspaceBlurAvailable = true
    }

    private class MethodSlot(val method: java.lang.reflect.Method?)
    private val smoothClipMethods = WeakHashMap<ClassLoader, MethodSlot>()
    private val scratchBoundRectF = ThreadLocal.withInitial { RectF() }
    private val scratchBoundMatrix = ThreadLocal.withInitial { Matrix() }
    private fun smoothFolderClipMethod(loader: ClassLoader): java.lang.reflect.Method? {
        smoothClipMethods[loader]?.let { return it.method }
        val resolved = runCatching {
            XposedHelpers.findMethodBestMatch(
                XposedHelpers.findClass("com.android.launcher3.util.SmoothRoundedManager", loader),
                "createIconFolderClipPath",
                Path::class.java, RectF::class.java,
                Float::class.javaPrimitiveType, Float::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }
        }.getOrNull()
        smoothClipMethods[loader] = MethodSlot(resolved)
        return resolved
    }

    private fun installFolderIconBounds(loader: ClassLoader) {
        val utilities = XposedHelpers.findClassIfExists("com.android.launcher3.Utilities", loader) ?: return
        val baseDragLayer = XposedHelpers.findClassIfExists("com.android.launcher3.views.BaseDragLayer", loader) ?: return
        val boundsMethod = runCatching {
            utilities.getDeclaredMethod("getBoundsForViewInDragLayer", baseDragLayer,
                View::class.java, Rect::class.java, Boolean::class.javaPrimitiveType, RectF::class.java)
        }.getOrNull() ?: return
        ModuleHooks.hookMethod(boundsMethod, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                // The native return path requests untransformed bounds, but the open
                // folder moves and scales its pager to match the glass frame.
                if (param.hasThrowable() || param.args[3] != true) return
                val icon = param.args[1] as View
                val folder = openFolder(icon) ?: return
                val plate = openPlates[folder] ?: return
                if (!plate.active || plate.material.progress < .985f || !icon.isAttachedToWindow) return
                val dragLayer = param.args[0] as View
                if (folder.parent !== dragLayer) return
                val iconBounds = param.args[2] as? Rect ?: return
                val target = param.args[4] as? RectF ?: return
                val mapped = scratchBoundRectF.get()!!.apply { set(iconBounds) }
                val transform = scratchBoundMatrix.get()!!.apply { reset() }
                icon.transformMatrixToGlobal(transform)
                dragLayer.transformMatrixToLocal(transform)
                transform.mapRect(mapped)
                if (mapped.isEmpty || !mapped.left.isFinite() || !mapped.top.isFinite() ||
                    !mapped.right.isFinite() || !mapped.bottom.isFinite()) return
                GlassLogger.limited("FolderMaterial", "return-bounds") {
                    "Folder return follows pager transform: dx=${mapped.centerX() - target.centerX()}, dy=${mapped.centerY() - target.centerY()}"
                }
                target.set(mapped)
            }
        })
    }

    private fun installOpenPlateDrawing() {
        val drawChild=ViewGroup::class.java.getDeclaredMethod(
            "drawChild",Canvas::class.java,View::class.java,Long::class.javaPrimitiveType)
        ModuleHooks.hookMethod(drawChild,object:XC_MethodHook(){
            override fun beforeHookedMethod(param:MethodHookParam) {
                val folder=param.args[1] as View
                val clipped = clippedPagers[folder]
                if (clipped != null && clipped.root.get() === param.thisObject &&
                    clipped.active && clipped.material.progress == 1f && !clipped.presentation.clipPath.isEmpty
                ) {
                    val canvas = param.args[0] as Canvas
                    param.setObjectExtra("cpiFolderPagerSave", canvas.save())
                    canvas.clipPath(clipped.presentation.clipPath)
                    canvas.clipRect(clipped.presentation.pagerClip)
                    return
                }
                val plate=openPlates[folder] ?: return
                val root=plate.root.get() ?: return
                val parent=param.thisObject as ViewGroup
                if(!plate.active || folder.parent!==parent || folder.visibility!=View.VISIBLE || root.background!==plate.material) return
                val canvas=param.args[0] as Canvas
                runCatching {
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
    fun onSettingsChanged(redrawFolders: Boolean = false, redrawShortcuts: Boolean = false) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { onSettingsChanged(redrawFolders, redrawShortcuts) }
            return
        }
        for((background,state) in backgrounds.strongSnapshot()){
            val view=state.view.get() ?: continue
            val material = field(background, "mBgDrawable") as? Material
            if (material != null && (if (shortcut(view)) redrawShortcuts else redrawFolders)) {
                material.invalidateSelf()
                view.invalidate()
            }
            if ((material != null) == enabled(view)) continue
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
                    val rawRadius=(XposedHelpers.callMethod(params,"getRadius") as? Number)?.toFloat() ?: return
                    val info=param.args.getOrNull(2) ?: view.tag
                    val sx=(info?.let {XposedHelpers.callMethod(it,"getSpanX")} as? Int) ?: 1
                    val sy=(info?.let {XposedHelpers.callMethod(it,"getSpanY")} as? Int) ?: 1
                    val kind = material.source.get()?.let { FolderPreviewKind.classify(it.javaClass.name, sx, sy) }
                    val edge = minOf(bounds.width(), bounds.height())
                    val customCorner = configuredCorner(material.source.get() ?: view)
                    val radius = if (customCorner >= 0) edge * (customCorner / 100f)
                        else kind?.radius(edge, rawRadius) ?: rawRadius
                    val shape = when {
                        kind != null -> closedFolderPath(bounds, radius, kind)
                        customCorner >= 0 -> NativeShape(
                            Path().also { addSmoothCorner(it, RectF(bounds), radius) },
                            SurfaceMaterial.descriptor("custom folder", customCorner),
                        )
                        else -> nativePath(view, bounds, radius, info, sx, sy)
                    }
                    val path=shape?.path ?: Path()
                    if(path.isEmpty) {
                        smoothFolderClipMethod(loader)?.invoke(null,path,scratchBoundRectF.get()!!.apply {set(bounds)},radius,radius,sx,sy)
                    }
                    val fingerprint = if (customCorner >= 0) SurfaceMaterial.descriptor("custom folder", kind?.ordinal, customCorner)
                        else shape?.descriptor ?: SurfaceMaterial.descriptor("icon",sx,sy)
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
            FolderPagerGrid.install(loader, folder) { nativePlateMotionAvailable && openGlassEnabled() }
            installOpenPlateDrawing()
            installWorkspaceBlur(loader)
            installFolderIconBounds(loader)
            ModuleHooks.hookAllMethods(folder, "onDetachedFromWindow", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val container = param.thisObject as? View ?: return
                    openPlates[container]?.takeIf { it.active || it.backdrop != null }?.let(::releaseOpenPlate)
                }
            })
            val baseFolder = XposedHelpers.findClassIfExists("com.android.launcher3.folder.Folder", loader)
            ModuleHooks.hookAllMethods(baseFolder ?: folder, "closeComplete", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val container = param.thisObject as? View ?: return
                    openPlates[container]?.takeIf { it.active }?.let(::releaseOpenPlate)
                }
            })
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
                    val nativeMotion = param.result as? Animator ?: return
                    val manager = field(param.thisObject, "mFolderAninatorManager") ?: return
                    if (manager.javaClass.name != "com.android.launcher3.folder.OplusFolderAnimationManager") return
                    runCatching {
                        prepareOpenPlateMotion(folder, plate, opening, nativeMotion)
                    }.onFailure {
                        releaseOpenPlate(plate)
                        GlassLogger.limited("FolderMaterial", "transition") { "Using stock folder animation: ${it.message}" }
                    }
                }
            })
        }
    }
}
