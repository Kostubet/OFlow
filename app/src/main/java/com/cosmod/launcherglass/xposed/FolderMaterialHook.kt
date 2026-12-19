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

/** 17.5.5 unregisters the drawable inside recycle(). Older controllers expose both methods. */
internal object FolderBlurLifecycle {
    fun retire(controller: Any): Boolean {
        val type = controller.javaClass
        val methods = type.methods
        fun lifecycle(name: String) = methods.firstOrNull {
            it.name == name && it.parameterCount == 0 && it.returnType == Void.TYPE &&
                !java.lang.reflect.Modifier.isStatic(it.modifiers)
        }
        val release = lifecycle("recycle") ?: return false
        val unregister = lifecycle("unRegisterBlurTransitionAnim")
        if (unregister == null && type.name !=
            "com.android.launcher3.uioverrides.states.blurdrawable.OplusBlurProperties") return false
        unregister?.invoke(controller)
        release.invoke(controller)
        return true
    }
}

/** Replaces the folder producer together with its drawable. */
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
    private class OpenPlate(root: View, val presentation: FolderPresentation) {
        val root = WeakReference(root)
        val material = Material(this.root, null, root.background, openPanel = true, presentation = presentation)
        val transform = Matrix()
        val source = RectF()
        var active = false
        var phase: ValueAnimator? = null
        var motion: Animator? = null
        var desktop: FolderDesktop? = null
        private var sourceIcon = WeakReference<View>(null)
        private var originalAlpha = 1f

        fun hideSource(icon: View) {
            if (sourceIcon.get() !== icon) {
                restoreSource()
                sourceIcon = WeakReference(icon)
                originalAlpha = icon.transitionAlpha
            }
            // Leave normal alpha, layout and the native preview animation to ColorOS.
            icon.transitionAlpha = 0f
        }

        fun restoreSource() {
            sourceIcon.get()?.let { if (it.transitionAlpha == 0f) it.transitionAlpha = originalAlpha }
            sourceIcon.clear()
        }
        val movingIcons = WeakHashMap<View, Boolean>()
        private var previousRate: Float? = null

        fun requestMotionRate() {
            if (android.os.Build.VERSION.SDK_INT < 35 || previousRate != null) return
            val view = root.get() ?: return
            val rate = view.requestedFrameRate
            if (rate >= 120f) return
            previousRate = rate
            view.requestedFrameRate = 120f
        }

        fun restoreRate() {
            if (android.os.Build.VERSION.SDK_INT < 35) return
            val rate = previousRate ?: return
            previousRate = null
            val view = root.get() ?: return
            if (view.requestedFrameRate == 120f) view.requestedFrameRate = rate
        }
        var layoutListener: View.OnLayoutChangeListener? = null
    }
    private val openPlates=WeakHashMap<View,OpenPlate>()
    private val plateHosts=WeakHashMap<ImageView,WeakReference<View>>()
    private class PanelFrame(val node: RenderNode, var time: Long = Long.MIN_VALUE) {
        // Keep the material sampled by icon shaders independent of the plate fade.
        private val plate by lazy { RenderNode("OFlow.folderPlate").apply {
            setClipToBounds(false)
            setHasOverlappingRendering(false)
        } }

        fun draw(canvas: Canvas, alpha: Float) {
            if (plate.setPosition(0, 0, node.width, node.height) || !plate.hasDisplayList()) {
                val recording = plate.beginRecording()
                try { recording.drawRenderNode(node) } finally { plate.endRecording() }
            }
            plate.setAlpha(alpha)
            canvas.drawRenderNode(plate)
        }

        fun release() {
            plate.discardDisplayList()
            node.discardDisplayList()
        }
    }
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

    // The icon travels with its own cached sample during the spring. Resolve its
    // final crop once ColorOS has placed the grid instead of rebuilding a lens every frame.
    fun holdMovingSample(icon: View, panel: RenderNode): Boolean {
        val folder = openFolder(icon) ?: return false
        val plate = openPlates[folder] ?: return false
        if (plate.motion == null || !plate.active || panelFrames[plate.root.get()]?.node !== panel) return false
        plate.movingIcons[icon] = true
        return true
    }

    fun ownsBackdrop(icon:View)=openFolder(icon)!=null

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
        return panelFrame(source, if (dedicated != null) openPlates[folder]?.material else null)
    }

    private fun panelFrame(source: View, material: Material?): RenderNode {
        val frame=panelFrames.getOrPut(source){PanelFrame(RenderNode("CherryPick.openFolderBackdrop"))}
        val node=frame.node
        val time=android.view.animation.AnimationUtils.currentAnimationTimeMillis()
        if((if (material == null) frame.time != time else frame.time == Long.MIN_VALUE) || !node.hasDisplayList() || node.width!=source.width || node.height!=source.height){
            node.setPosition(0,0,source.width,source.height)
            node.setClipToBounds(material == null)
            node.setUseCompositingLayer(material != null, null)
            val target=node.beginRecording()
            try {
                if (material != null) material.drawContent(target) else source.draw(target)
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
    private fun enabled() = PrefsHelper.enabled &&
        PrefsHelper.blurEnabled && PrefsHelper.folderBlurEnabled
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
        var liveDesktop = false
        var liveStyle: GlassStyle? = null
        private val innerEdge = Path()
        private var glassAlpha = 1f


        // Keep the material mask at its final size and animate the outer clip.
        fun drawContent(canvas: Canvas) {
            val root = source.get() ?: return
            val layout = presentation ?: return
            val panel = layout.bounds
            val radius = layout.radius
            val materialStyle = if (FolderSettings.openMaterial == OpenFolderSettings.CUSTOM)
                FolderSettings.openStyle ?: return else style(root)
            // The desktop behind this material is already blurred by the launcher
            // views. Keep the optical finish transparent enough to see through it.
            glassAlpha = if (liveDesktop) .18f + .82f * materialStyle.opacity.coerceIn(0, 100) / 100f else 1f
            if (SurfaceMaterial.draw(canvas, panel, root, this, radius,
                    style = materialStyle, allowLift = false)) return
            if (materialStyle.openFolderBackdrop && SurfaceMaterial.draw(canvas, panel, root, this, radius,
                    style = style(root), allowLift = false)) return
            platePaint.color = materialStyle.plateColor ?: PrefsHelper.iconPalette.background
            platePaint.alpha = 255 * materialStyle.opacity.coerceIn(0, 100) / 100
            canvas.drawRoundRect(panel.left.toFloat(), panel.top.toFloat(),
                panel.right.toFloat(), panel.bottom.toFloat(), radius, radius, platePaint)
        }

        private fun drawPlate(canvas: Canvas, layout: FolderPresentation) {
            val root = source.get() ?: return
            val panel = layout.bounds
            val footprint = layout.frame
            if (!openGlassEnabled() || panel.isEmpty || footprint.isEmpty) return
            val save = canvas.save()
            try {
                canvas.clipPath(layout.clipPath)
                // Never stretch wallpaper across the live pane. Only the narrow
                // optical rim uses the cached lens material.
                val live = liveStyle
                if (live != null) {
                    platePaint.color = live.plateColor ?: PrefsHelper.iconPalette.background
                    platePaint.alpha = 255 * live.opacity.coerceIn(0, 100) / 100
                    canvas.drawPath(layout.clipPath, platePaint)
                    val density = root.resources.displayMetrics.density
                    val rim = density * (if (live.liquid) 1f + live.width.coerceIn(0, 100) * .045f else 1f)
                    scratchRectF.set(footprint)
                    scratchRectF.inset(rim, rim)
                    val corner = (layout.frameRadius - rim).coerceAtLeast(0f)
                    innerEdge.rewind()
                    innerEdge.addRoundRect(scratchRectF, corner, corner, Path.Direction.CW)
                    canvas.clipOutPath(innerEdge)
                }
                canvas.translate(footprint.left, footprint.top)
                canvas.scale(footprint.width() / panel.width(), footprint.height() / panel.height())
                canvas.translate(-panel.left.toFloat(), -panel.top.toFloat())
                if (canvas.isHardwareAccelerated) {
                    if (progress == 1f) panelFrames[root]?.time = Long.MIN_VALUE
                    panelFrame(root, this)
                    val fade = if (live != null) 1f else (progress / .32f).coerceIn(0f, 1f)
                    panelFrames[root]?.draw(canvas, glassAlpha * fade * (2f - fade))
                } else drawContent(canvas)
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
            if (presentation != null) {
                drawPlate(canvas, presentation)
                return
            }
            val host=callback as? View
            val view=drawingHost ?: host?.takeIf {it.background===this || (it as? ImageView)?.drawable===this} ?: source.get() ?: host ?: return
            val active = if (openPanel) openGlassEnabled() else enabled(source.get())
            if(!active) {fallback?.bounds=bounds;fallback?.draw(canvas);return}
            if(openPanel && view is ImageView &&
                plateHosts[view]?.get()?.let(openPlates::get)?.active == true)return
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
        val usePlate = nativePlateMotionAvailable && FolderSettings.centered && openGlassEnabled()
        if (usePlate && old == null) {
            val presentation = FolderPresentation.create(folder, root) ?: return
            val plate = OpenPlate(root, presentation)
            openPlates[folder] = plate
            val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                val currentRoot = plate.root.get()
                if (plate.active && currentRoot != null && plate.presentation.prepare(currentRoot)) {
                    panelFrames[currentRoot]?.time = Long.MIN_VALUE
                    renderOpenPlate(plate, plate.material.progress)
                }
            }
            plate.layoutListener = listener
            folder.addOnLayoutChangeListener(listener)
        } else if (!usePlate && old != null) {
            old.layoutListener?.let(folder::removeOnLayoutChangeListener)
            releaseOpenPlate(old)
            openPlates.remove(folder)
        }
    }

    private fun releaseOpenPlate(plate: OpenPlate) {
        plate.restoreSource()
        plate.phase?.cancel()
        plate.phase = null
        plate.motion = null
        plate.restoreRate()
        plate.desktop?.release()
        plate.desktop = null
        plate.material.liveDesktop = false
        plate.material.liveStyle = null
        plate.movingIcons.clear()
        plate.active = false
        plate.material.progress = 0f
        plate.presentation.restore()
        val root = plate.root.get()
        if (root?.background === plate.material) root.background = plate.material.fallback
        root?.let { panelFrames.remove(it)?.release() }
        root?.invalidate()
        WallpaperHelper.openFolderVisible = false
    }

    private fun renderOpenPlate(plate: OpenPlate, progress: Float) {
        plate.material.progress = progress
        plate.presentation.setProgress(progress, plate.material.origin)
        plate.desktop?.setProgress(progress, plate.root.get(), plate.presentation, plate.material.liveStyle)
        plate.root.get()?.invalidate()
    }

    private fun prepareOpenPlateMotion(folder: View, plate: OpenPlate, opening: Boolean, nativeMotion: Animator) {
        val root = plate.root.get() ?: return
        if (!opening) plate.presentation.unclip()
        if (!folder.isAttachedToWindow || field(folder, "mDragInProgress") == true ||
            field(folder, "mIsOpenForRename") == true || (!opening && !plate.active)
        ) {
            releaseOpenPlate(plate)
            return
        }
        val icon = (NativeIconAccess.call(folder, "getFolderIcon") ?: field(folder, "mFolderIcon")) as? View
            ?: return
        if (!plate.active || plate.material.progress == 1f) {
            // The folder view includes the label and cell padding. Use the actual closed plate.
            val closed = LauncherContainerSize.animationBounds(icon)?.takeUnless { it.isEmpty }
            val preview = if (closed != null) icon else NativeIconAccess.call(icon, "getItemIconPreview") as? View ?: icon
            if (!preview.isAttachedToWindow || preview.width <= 0 || preview.height <= 0) return
            if (closed != null) plate.source.set(closed)
            else plate.source.set(0f, 0f, preview.width.toFloat(), preview.height.toFloat())
            val edge = minOf(plate.source.width(), plate.source.height())
            val rounding = configuredCorner(icon)
            val kind = FolderPreviewKind.classify(icon.javaClass.name,
                LauncherContainerSize.span(icon.tag, "getSpanX", "spanX"),
                LauncherContainerSize.span(icon.tag, "getSpanY", "spanY")) ?: FolderPreviewKind.STANDARD
            val radius = if (rounding >= 0) edge * rounding / 100f else kind.radius(edge.toInt(),
                (NativeIconAccess.call(icon, "getItemRadius") as? Number)?.toFloat() ?: 0f)
            plate.transform.reset()
            preview.transformMatrixToGlobal(plate.transform)
            root.transformMatrixToLocal(plate.transform)
            plate.transform.mapRect(plate.source)
            if (plate.source.isEmpty || edge <= 0f) return
            plate.presentation.originRadius = radius * minOf(plate.source.width(), plate.source.height()) / edge
            plate.material.origin.set(plate.source)
        }
        if (!plate.presentation.prepare(root)) return
        // ColorOS starts fading the desktop immediately after getFolderAnimator returns.
        if (opening && plate.desktop == null) {
            plate.desktop = runCatching { FolderDesktop.attach(folder) }.onFailure {
                GlassLogger.limited("FolderMaterial", "desktop") { "Using native workspace: " + it.message }
            }.getOrNull()
        }
        plate.material.liveDesktop = plate.desktop != null
        plate.material.liveStyle = if (plate.desktop != null) FolderSettings.openStyle ?: style(root) else null
        plate.requestMotionRate()
        val target = if (opening) 1f else 0f
        val stockDuration = nativeMotion.totalDuration - nativeMotion.startDelay
        val materialMotion = ValueAnimator.ofFloat(0f, target).apply {
            interpolator = android.animation.TimeInterpolator(FolderPresentation::ease)
            addUpdateListener {
                if (plate.active && plate.phase === it) renderOpenPlate(plate, it.animatedValue as Float)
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
                // A reversed gesture may have advanced since the launcher built this animator.
                plate.motion = animation
                plate.presentation.unclip()
                plate.phase?.cancel()
                val from = plate.material.progress
                materialMotion.setFloatValues(from, target)
                plate.requestMotionRate()
                materialMotion.duration = FolderPresentation.duration(opening, from, stockDuration)
                plate.phase = materialMotion
                plate.active = true
                plate.hideSource(icon)
                root.background = plate.material
                openPanels[folder]?.forEach { it.get()?.invalidate() }
                WallpaperHelper.openFolderVisible = true
                renderOpenPlate(plate, from)
                materialMotion.start()
            }

            override fun onAnimationCancel(animation: Animator) {
                if (plate.motion === animation) {
                    plate.motion = null
                    plate.restoreRate()
                    // Let a synchronous reversal take ownership before cleaning up.
                    root.post {
                        if (plate.active && plate.motion == null && plate.phase == null) {
                            if (opening) releaseOpenPlate(plate) else {
                                renderOpenPlate(plate, 1f)
                                plate.presentation.clipPages()
                            }
                        }
                    }
                }
                if (plate.phase === materialMotion) materialMotion.cancel()
            }

            override fun onAnimationEnd(animation: Animator) {
                if (plate.motion !== animation) return
                plate.motion = null
                plate.restoreRate()
                if (opening && plate.active) {
                    plate.presentation.clipPages()
                    plate.movingIcons.keys.forEach { it.invalidate() }
                }
                plate.movingIcons.clear()
            }
        })
    }

    private class MethodSlot(val method: java.lang.reflect.Method?)
    private val smoothClipMethods = WeakHashMap<ClassLoader, MethodSlot>()
    private val scratchBoundRectF = ThreadLocal.withInitial { RectF() }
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

    private fun replace(owner:Any,view:View):Boolean {
        if(field(owner,"mBgDrawable") is Material)return true
        val controller=field(owner,"mBlurProp")
        // Retire the producer and animation subscription before dropping its
        // drawable. A hidden native blur would still spend GPU/capture work.
        if(controller!=null){
            if (!FolderBlurLifecycle.retire(controller)) return false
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
        for (folder in openPanels.keys.toList()) {
            updateOpenPlate(folder)
            openPlates[folder]?.takeIf { it.active }?.let { plate ->
                plate.root.get()?.let { panelFrames[it]?.time = Long.MIN_VALUE }
                renderOpenPlate(plate, plate.material.progress)
            }
        }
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
                        if (replace(param.thisObject,view)) {
                            val setter = param.thisObject.javaClass.methods.firstOrNull {
                                it.name == "setBackground" && it.parameterCount == 1 && it.parameterTypes[0].isInstance(view)
                            }
                            setter?.invoke(param.thisObject, view)
                        }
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
            FolderWorkspaceBlur.install(loader)
            FolderDesktop.install(loader)
            ModuleHooks.hookAllMethods(folder, "onDetachedFromWindow", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val container = param.thisObject as? View ?: return
                    openPlates[container]?.let(::releaseOpenPlate)
                }
            })
            val baseFolder = XposedHelpers.findClassIfExists("com.android.launcher3.folder.Folder", loader)
            ModuleHooks.hookAllMethods(baseFolder ?: folder, "closeComplete", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val container = param.thisObject as? View ?: return
                    openPlates[container]?.let(::releaseOpenPlate)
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
        XposedHelpers.findClassIfExists("com.android.launcher3.folder.FolderExtImplV2", loader)?.let { type ->
            val animatorMethod = type.declaredMethods.firstOrNull {
                it.name == "getFolderAnimator" &&
                    it.parameterTypes.contentEquals(arrayOf(Boolean::class.javaPrimitiveType)) &&
                    Animator::class.java.isAssignableFrom(it.returnType)
            } ?: return@let
            ModuleHooks.hookMethod(animatorMethod, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable() || param.result !is Animator ||
                        field(param.thisObject, "mFolderAninatorManager")?.javaClass?.name !=
                        "com.android.launcher3.folder.OplusFolderAnimationManager"
                    ) return
                    val folder = NativeIconAccess.call(param.thisObject, "getHostView") as? View ?: return
                    val opening = param.args[0] as? Boolean ?: return
                    val nativeMotion = param.result as? Animator ?: return
                    val plate = openPlates[folder] ?: return
                    runCatching {
                        prepareOpenPlateMotion(folder, plate, opening, nativeMotion)
                    }.onFailure {
                        releaseOpenPlate(plate)
                        GlassLogger.limited("FolderMaterial", "transition") { "Using stock folder animation: ${it.message}" }
                    }
                }
            })
            nativePlateMotionAvailable = true
        }
    }
}
