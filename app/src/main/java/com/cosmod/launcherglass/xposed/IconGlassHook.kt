package com.cosmod.launcherglass.xposed

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.view.Choreographer
import android.view.View
import android.view.ViewTreeObserver
import com.cosmod.launcherglass.util.*
import de.robv.android.xposed.*
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Material-only integration. Native launcher owns visibility, timing and transforms. */
object IconGlassHook {
    @Volatile var appContext:Context?=null
    private val recording=ThreadLocal<Boolean>()
    internal fun isRecordingNative()=recording.get()==true
    private val drawingView=ThreadLocal<View?>()
    private val loadingView=ThreadLocal<View?>()
    private val previewTransform=ThreadLocal<Matrix?>()
    private val folderPreview=ThreadLocal<Boolean>()
    private val previewSizeLogs=HashSet<String>()
    private fun bindPreviewItem(params:Any,owner:View?,depth:Int=0){
        if(depth>3)return
        val item=NativeIconAccess.field(params,"item")
        val drawable=NativeIconAccess.field(params,"drawable") as? Drawable
        val container=drawable!=null && SpecialIconSupport.isContainer(drawable)
        if(container){
            bindPreviewContainer(drawable!!,owner,depth+1)
        }
        if(!container && item!=null && drawable!=null && SpecialIconSupport.bind(drawable,item,{recording.get()==true}) {icon,canvas -> drawMaterial(icon,canvas,icon.bounds)}){
            if(owner!=null)rememberHost(drawable,owner)
        }
        val nested=NativeIconAccess.call(params,"getCurrentStackedParams") as? Iterable<*>
        nested?.forEach {if(it!=null)bindPreviewItem(it,owner,depth+1)}
    }
    private fun bindPreviewContainer(drawable:Drawable,owner:View?,depth:Int=0) {
        if(depth>4)return
        (NativeIconAccess.field(drawable,"mItemParamsList") as? Iterable<*>)?.forEach {if(it!=null)bindPreviewItem(it,owner,depth+1)}
        for(name in listOf("mPreviewItemsPram","mLastPreviewItemsPram")) {
            NativeIconAccess.field(drawable,name)?.let {bindPreviewItem(it,owner,depth+1)}
        }
    }
    private data class FloatingMaterial(val source:Drawable,val native:Drawable,val palette:IconPalette,
        val revision:Long,val material:Drawable,val complete: Boolean,var foreground: FloatingForeground? = null)
    private val floatingMaterials=WeakHashMap<View,FloatingMaterial>()
    private val hosts=WeakHashMap<Drawable,WeakReference<View>>()
    private val liveViews=WeakHashMap<View,WeakReference<ViewTreeObserver>?>()
    private val pendingIconBackdrops=WeakHashMap<View,Boolean>()
    private var liveSnapshot=emptyList<WeakReference<View>>()
    private var liveSnapshotDirty=true
    internal fun registeredViews():List<WeakReference<View>> {
        if(liveSnapshotDirty){liveSnapshot=liveViews.keys.map(::WeakReference);liveSnapshotDirty=false}
        return liveSnapshot
    }
    private class LiveRoot(
        val observer:WeakReference<ViewTreeObserver>,
        val listener:ViewTreeObserver.OnPreDrawListener
    ) {
        fun unregister(){observer.get()?.takeIf {it.isAlive}?.removeOnPreDrawListener(listener)}
    }
    private val liveRoots=WeakHashMap<View,LiveRoot>()
    // Passive counters only: never create a timer or a frame for diagnostics.
    private var idleSince=0L
    private var idlePreDraws=0
    private var idleInvalidations=0
    private var idleRestorations=0
    private var idleFrameRequests=0
    private var idleDeferredSamples=0
    internal fun noteDeferredSampleFrame(){if(!LiveBlurEngine.isMoving)idleDeferredSamples++}
    private fun reportIdleFrame(recovered:Int) {
        if(LiveBlurEngine.isMoving || !LiveBlurEngine.isResumed){
            idleSince=0L;idlePreDraws=0;idleInvalidations=0;idleRestorations=0
            idleFrameRequests=0;idleDeferredSamples=0
            return
        }
        val now=android.os.SystemClock.uptimeMillis()
        if(idleSince==0L)idleSince=now
        idlePreDraws++
        idleRestorations+=recovered
        if(now-idleSince>=10_000L){
            GlassLogger.i("IdleFrames","${now-idleSince}ms preDraw=$idlePreDraws moduleInvalidations=$idleInvalidations restored=$idleRestorations wallpaperRequests=$idleFrameRequests deferredSamples=$idleDeferredSamples")
            idleSince=now;idlePreDraws=0;idleInvalidations=0;idleRestorations=0;idleFrameRequests=0;idleDeferredSamples=0
        }
    }
    private fun registerLiveView(view:View){
        if(Looper.myLooper()!=Looper.getMainLooper()){view.post {registerLiveView(view)};return}
        val previous=liveViews[view]
        if(!view.isAttachedToWindow){
            if(!liveViews.containsKey(view)){liveViews[view]=null;liveSnapshotDirty=true}
            return
        }
        val observer=view.viewTreeObserver
        if(previous?.get()===observer)return
        if(!liveViews.containsKey(view))liveSnapshotDirty=true
        val root=view.rootView
        val rootRegistration=liveRoots[root]
        if(rootRegistration!=null && rootRegistration.observer.get()===observer){
            liveViews[view]=rootRegistration.observer
            return
        }
        rootRegistration?.unregister()
        val weak=WeakReference(root)
        val listener=ViewTreeObserver.OnPreDrawListener {
            val current=weak.get()
            var recovered=0
            if(current!=null && PrefsHelper.enabled && PrefsHelper.wallpaperEffectsEnabled) {
                val deferSampling=LiveBlurEngine.deferWorkspaceSampling
                val wallpaperSampleDue = LiveBlurEngine.consumePendingWallpaperSample()
                val userOrTransitionMotion = LiveBlurEngine.hasUserOrTransitionMotion || LiveBlurEngine.isWorkspaceScrolling
                val liveSampling=!deferSampling && !LiveBlurEngine.drawerOccludesWorkspace &&
                    (!PrefsHelper.ltpoIdle || userOrTransitionMotion || wallpaperSampleDue) &&
                    (LiveBlurEngine.isWorkspaceScrolling || PrefsHelper.blurMode==com.cosmod.launcherglass.ui.SettingsProvider.BLUR_MODE_LIVE) &&
                    (LiveBlurEngine.isResumed || NativeSurfaceLive.active)
                IconMaterialRenderer.beginFrame()
                // The live pass already checks nested display lists.
                if(!liveSampling && !deferSampling && !LiveBlurEngine.drawerOccludesWorkspace)
                    recovered=recoverDiscardedIcons(current)
                // Lifted backdrops follow this frame's final DragView transform.
                LiftedBackdrop.prepare()
                IconMaterialRenderer.updateLifted(current)
                if(liveSampling){
                    android.os.Trace.beginSection("CherryPick.sampleBeforeDraw")
                    try {invalidateActiveIcons(onlyChangedDrawerSamples=true,beforeDraw=current)}finally{android.os.Trace.endSection()}
                }
                reportIdleFrame(recovered)
            }
            true
        }
        observer.addOnPreDrawListener(listener)
        val reference=WeakReference(observer)
        liveRoots[root]=LiveRoot(reference,listener)
        liveViews[view]=reference
    }
    internal fun registerMaterialView(view:View){registerLiveView(view)}
    internal fun onModuleDisabled(){
        for((root,registration) in liveRoots.strongSnapshot()){
            registration.unregister()
            root.invalidate()
        }
        liveRoots.clear()
        for(reference in registeredViews())reference.get()?.invalidate()
        liveViews.clear();liveSnapshot=emptyList();liveSnapshotDirty=true
        pendingIconBackdrops.clear()
        pendingAppearanceItems.clear()
        drawerSharedLayers.evictAll()
        drawerLayers.clear()
        appearanceRefresh++
        ForeignDraw.reset()
        IconMaterialRenderer.clear();DynamicIconForeground.clear()
    }
    internal fun recoverDiscardedIcons(root:View):Int {
        var recovered=0
        val wallpaper=if(pendingIconBackdrops.isNotEmpty() && PrefsHelper.iconsNeedWallpaper)
            WallpaperHelper.getBlurredWallpaper(appContext)else null
        val visible=Rect()
        val observer=root.viewTreeObserver
        for(reference in registeredViews()){
            val view=reference.get() ?: continue
            if(!view.isAttachedToWindow || view.viewTreeObserver!==observer || !view.isShown ||
                isAppearanceRedrawPending(view))continue
            if(LiveBlurEngine.drawerOccludesWorkspace && (!isDrawerIcon(view) || !view.getGlobalVisibleRect(visible)))continue
            val restored=IconMaterialRenderer.restoreDiscardedSamples(view)
            if(recoverIconBackdrop(view,wallpaper,visible) || restored){view.invalidate();recovered++}
        }
        return recovered
    }

    private fun recoverIconBackdrop(view:View,wallpaper:Bitmap?,visible:Rect):Boolean {
        if(wallpaper==null || !pendingIconBackdrops.containsKey(view) ||
            NativeSurfaceLive.ownsSource(view) || !view.getGlobalVisibleRect(visible))return false
        pendingIconBackdrops.remove(view)
        GlassLogger.limited("IconMaterial","lateBackdrop"){"Re-recorded icon once its wallpaper became available"}
        return true
    }
    fun requestLiveFrame(immediate:Boolean=false){
        if(!LiveBlurEngine.isMoving)idleFrameRequests++
        for(root in liveRoots.keys.weakSnapshot()){
            if(!root.isAttachedToWindow || !root.isShown)continue
            if(immediate)root.invalidate()else root.postInvalidateOnAnimation()
        }
    }
    private val anchors=WeakHashMap<Bitmap,Anchor>()
    private val viewAnchors=WeakHashMap<View,Anchor>()
    private val nativeDrawables=WeakHashMap<Drawable,Boolean>()
    private val rawFrames=WeakHashMap<Drawable,RawFrame>()
    private data class PreviewStamp(val revision:Long,val wallpaper:Bitmap?,val x:Int,val y:Int)
    private val previews=WeakHashMap<Drawable,PreviewStamp>()
    private val previewNext=WeakHashMap<Drawable,Long>()
    private var revision=0L
    private var transitionDrawLogs=0
    private var scrollDrawLogs=0
    private val preparationFailures=HashSet<String>()
    private data class Anchor(val x:Float,val y:Float,val screenW:Int,val screenH:Int,val folder:Boolean,val drawer:Boolean,val iconW:Float,val iconH:Float,val openFolder:Boolean=false)
    private data class Location(val parent:WeakReference<android.view.ViewParent>,val folder:Boolean,val drawer:Boolean,val openFolder:Boolean)
    private val viewLocations=WeakHashMap<View,Location>()
    private fun surfaceLocation(view:View):Location {
        val parent=view.parent
        if(view.isAttachedToWindow)viewLocations[view]?.takeIf {it.parent.get()===parent}?.let {return it}
        var folder=false;var drawer=false;var openFolder=false;var node:View?=view
        while(node!=null){
            val name=node.javaClass.name
            if(name.contains("folder.") || name.contains("FolderIcon"))folder=true
            if(name in openFolderContainers)openFolder=true
            if(name.contains("allapps.") || name.contains("AllApps"))drawer=true
            node=node.parent as? View
        }
        return Location(WeakReference(parent),folder,drawer,openFolder).also {if(view.isAttachedToWindow)viewLocations[view]=it}
    }
    private val openFolderContainers=setOf("com.android.launcher3.folder.Folder",
        "com.android.launcher3.folder.OplusFolder","com.android.launcher3.folder.FolderPagedView")
    internal fun isDrawerIcon(view:View)=surfaceLocation(view).drawer
    private data class RawFrame(val bitmap:Bitmap,val tick:Long,val generation:Int,val width:Int,val height:Int)
    private fun hook(action:(XC_MethodHook.MethodHookParam)->Unit)=object:XC_MethodHook(){
        override fun beforeHookedMethod(param:MethodHookParam){
            if(PrefsHelper.enabled && recording.get()!=true)try {action(param)}
            catch(t:Throwable){if(preparationFailures.add(t.javaClass.name+":"+t.message))GlassLogger.e("MaterialEngine","Material preparation failed",t)}
        }
    }
    private fun rememberHost(drawable:Drawable,view:View):View {
        if(hosts[drawable]?.get()!==view)hosts[drawable]=WeakReference(view)
        registerLiveView(view)
        return view
    }
    private fun host(drawable:Drawable):View? {
        (drawingView.get() ?: loadingView.get())?.let {return rememberHost(drawable,it)}
        var callback=drawable.callback
        for(depth in 0 until 8){
            if(callback is View){
                return rememberHost(drawable,callback)
            }
            callback=(callback as? Drawable)?.callback ?: break
        }
        return hosts[drawable]?.get()?.takeIf {it.isAttachedToWindow}
    }
    private fun anchor(view:View,bounds:Rect):Anchor {
        val previous=viewAnchors[view]
        if (previous != null && LiveBlurEngine.isUnlockMotion && !previous.drawer && !previous.openFolder) return previous
        var transformNode:View?=view
        var scaled=false
        repeat(16){
            val current=transformNode ?: return@repeat
            if(kotlin.math.abs(current.scaleX-1f)>.002f || kotlin.math.abs(current.scaleY-1f)>.002f)scaled=true
            transformNode=current.parent as? View
        }
        val transition=LiveBlurEngine.isAppLaunchInProgress || !LiveBlurEngine.isResumed
        // Freeze only the native surface's own footprint. Ordinary workspace
        // draws must sample their CURRENT position during page transforms.
        if(previous!=null && (NativeSurfaceLive.materialSource===view || NativeSurfaceLive.originalDrawingSource===view ||
                scaled && LiveBlurEngine.holdHomeGlassGeometry && !previous.drawer))return previous
        val original=try {XposedHelpers.callMethod(view,"getIcon") as? Drawable}catch(_:Throwable){null}
        val originalBitmap=try {original?.let {XposedHelpers.getObjectField(it,"mBitmap") as? Bitmap}}catch(_:Throwable){null}
        val expected=originalBitmap?.width ?: original?.intrinsicWidth?.takeIf {it>0} ?: bounds.width()
        val iconWidth=expected.coerceAtMost((view.width-view.paddingLeft-view.paddingRight).coerceAtLeast(1))
        val iconHeight=(originalBitmap?.height ?: expected).coerceAtMost(iconWidth)
        val location=IntArray(2);view.getLocationOnScreen(location)
        val surface=surfaceLocation(view)
        val metrics=view.resources.displayMetrics
        return Anchor((location[0]+((view.width-iconWidth)/2).coerceAtLeast(0)).toFloat(),
            (location[1]+view.paddingTop).toFloat(),metrics.widthPixels,metrics.heightPixels,surface.folder,surface.drawer,
            iconWidth.toFloat(),iconHeight.toFloat(),surface.openFolder)
            .also {if(!transition && !scaled && !LiveBlurEngine.isUnlockMotion)viewAnchors[view]=it}
    }
    fun invalidateFolderPreviews(){revision++}
    fun invalidateShaders(){IconMaterialRenderer.clear();GlyphMaterialRenderer.clear();revision++}

    private val appearanceHandler by lazy { Handler(Looper.getMainLooper()) }
    private var appearanceRefresh = 0
    private val pendingAppearanceItems = LinkedHashMap<View, Boolean>()

    internal fun isAppearanceRedrawPending(view: View) = pendingAppearanceItems.containsKey(view)

    internal fun invalidateAppearanceItems(redrawIcons: Boolean, redrawWidgets: Boolean, onRedrawn: (() -> Unit)?) {
        val refresh = ++appearanceRefresh
        val visible = Rect()
        // An interrupted transition may still have items that have never drawn
        // the previous selection, even if the newest change only affects widgets.
        if (redrawIcons) for (reference in registeredViews()) {
            val view = reference.get() ?: continue
            if (view.isAttachedToWindow && view.isShown && !NativeSurfaceLive.ownsSource(view) &&
                view.getGlobalVisibleRect(visible)) pendingAppearanceItems.putIfAbsent(view, false)
        }
        if (redrawWidgets) for (widget in PhotoWidgetMaterial.appearanceHosts()) {
            if (widget.isAttachedToWindow && widget.isShown && widget.getGlobalVisibleRect(visible)) {
                pendingAppearanceItems[widget] = true
            } else {
                PhotoWidgetMaterial.invalidateAppearanceHost(widget)
            }
        }

        fun redraw(view: View, widget: Boolean) {
            if (widget) PhotoWidgetMaterial.invalidateAppearanceHost(view) else view.invalidate()
        }
        if (pendingAppearanceItems.isEmpty()) {
            onRedrawn?.invoke()
            return
        }

        // The wallpaper pre-draw pass can run during this transition. Give it
        // the current set of pending views so it cannot repaint the whole queue.
        val refreshRate = pendingAppearanceItems.keys.first().display?.refreshRate ?: 60f
        val budget = if (refreshRate > 90f) 2 else 3
        val frames = Choreographer.getInstance()
        frames.postFrameCallback(object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (refresh != appearanceRefresh || !PrefsHelper.enabled) return
                android.os.Trace.beginSection("CherryPick.appearanceRedrawBatch")
                try {
                    val items = pendingAppearanceItems.iterator()
                    var remaining = budget
                    while (items.hasNext() && remaining > 0) {
                        val (view, widget) = items.next()
                        val name = view.javaClass.name
                        val cost = if (widget || name.endsWith("FolderIcon") ||
                            name.endsWith("ShortcutContainer") || name.endsWith("GridRecyclerView")) budget else 1
                        if (cost > remaining) break
                        items.remove()
                        if (view.isAttachedToWindow) {
                            redraw(view, widget)
                            remaining -= cost
                        }
                    }
                } finally {
                    android.os.Trace.endSection()
                }
                if (pendingAppearanceItems.isNotEmpty()) frames.postFrameCallback(this)
                else if (onRedrawn != null) {
                    appearanceHandler.postDelayed({ if (refresh == appearanceRefresh) onRedrawn() }, 24L)
                }
            }
        })
    }

    private class RepaintStamp(var x:Int,var y:Int,var w:Int,var h:Int,var scroll:Int,var wallpaper:Bitmap?,var revision:Long){
        fun matches(x:Int,y:Int,w:Int,h:Int,scroll:Int,wallpaper:Bitmap?,revision:Long)=
            this.x==x && this.y==y && this.w==w && this.h==h && this.scroll==scroll &&
                this.wallpaper===wallpaper && this.revision==revision
        fun set(x:Int,y:Int,w:Int,h:Int,scroll:Int,wallpaper:Bitmap?,revision:Long){
            this.x=x;this.y=y;this.w=w;this.h=h;this.scroll=scroll;this.wallpaper=wallpaper;this.revision=revision
        }
    }
    private val repaintStamps=WeakHashMap<View,RepaintStamp>()
    private val repaintLocation=IntArray(2)
    private val repaintVisible=Rect()
    private val repaintWorld=Matrix()
    private val repaintFull=RectF()
    fun onNativeIconReturned(view:View?) {
        if(view==null)return
        fun restore(){
            if(!view.isAttachedToWindow)return
            if (!PrefsHelper.iconsFeatureEnabled) return
            repaintStamps.remove(view)
            IconMaterialRenderer.restoreDiscardedSamples(view)
            view.invalidate()
        }
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper())restore()
        else view.post {restore()}
    }
    fun invalidateActiveIcons(onlyChangedDrawerSamples:Boolean=false,beforeDraw:View?=null,settledUnlock:Boolean=false){
        if(!PrefsHelper.enabled)return
        if(onlyChangedDrawerSamples && (LiveBlurEngine.isDrawerTransitioning || LiveBlurEngine.drawerOccludesWorkspace))return
        // Icon config resets may clear drawable associations while native
        // RenderNodes keep their display lists. Keep view registration separate
        // so the next live tick can force those lists to be recorded again.
        val wallpaper=if(PrefsHelper.iconsNeedWallpaper)WallpaperHelper.getBlurredWallpaper(appContext)else null
        val location=repaintLocation
        val visible=repaintVisible
        val world=repaintWorld
        val full=repaintFull
        val scroll=(LiveBlurEngine.wallpaperScrollRatio*10000).toInt()
        val paging=LiveBlurEngine.isWorkspaceScrolling
        val observer=beforeDraw?.viewTreeObserver
        val roots=if(beforeDraw==null)LinkedHashSet<View>()else null
        for(reference in registeredViews()){
            val view=reference.get() ?: continue
            if(!view.isAttachedToWindow || (observer!=null && view.viewTreeObserver!==observer) ||
                isAppearanceRedrawPending(view) || NativeSurfaceLive.ownsSource(view) || !view.isShown)continue
            if(onlyChangedDrawerSamples && isDrawerIcon(view))continue
            world.reset()
            view.transformMatrixToGlobal(world)
            full.set(0f,0f,view.width.toFloat(),view.height.toFloat());world.mapRect(full)
            val metrics=view.resources.displayMetrics
            val offscreen=full.right<=0f || full.bottom<=0f || full.left>=metrics.widthPixels || full.top>=metrics.heightPixels
            val edge=view.javaClass.name.contains("BubbleTextView") &&
                (full.left<-.5f || full.top<-.5f || full.right>metrics.widthPixels+.5f || full.bottom>metrics.heightPixels+.5f)
            // Both update paths obey the edge optimization. The old switch only
            // removed forceEdge, leaving the ordinary sampler path running.
            if(edge && !PrefsHelper.disableEdgeOptimization && onlyChangedDrawerSamples && !paging){
                if(!offscreen && beforeDraw!=null && IconMaterialRenderer.restoreDiscardedSamples(view))view.invalidate()
                continue
            }
            // Forced edge repaint is only useful while pages actually move. On
            // a stationary page the adjacent page's icons are permanently past
            // the edge: invalidating them in every pre-draw requested the next
            // frame forever and pinned LTPO displays at 60 Hz.
            val forceEdge=edge && !paging && PrefsHelper.disableEdgeOptimization && LiveBlurEngine.hasUserOrTransitionMotion
            if(offscreen && !forceEdge)continue
            if(recoverIconBackdrop(view,wallpaper,visible)){
                repaintStamps.remove(view)
                view.invalidate()
                continue
            }
            if(onlyChangedDrawerSamples && !forceEdge && IconMaterialRenderer.hasBindings(view)){
                when (IconMaterialRenderer.updateSamplers(view, wallpaper, world, settledUnlock=settledUnlock)) {
                    IconMaterialRenderer.SampleUpdate.CHANGED -> roots?.add(view.rootView)
                    IconMaterialRenderer.SampleUpdate.RECORD -> {
                        if (beforeDraw != null && !LiveBlurEngine.isMoving) idleInvalidations++
                        view.invalidate()
                    }
                    IconMaterialRenderer.SampleUpdate.UNCHANGED -> Unit
                }
                continue
            }
            if(!view.getGlobalVisibleRect(visible)){
                if(!forceEdge)continue
                visible.set(0,0,view.width,view.height)
            }
            view.getLocationOnScreen(location)
            val existingStamp=repaintStamps[view]
            val stampChanged=existingStamp?.matches(location[0],location[1],visible.width(),visible.height(),scroll,wallpaper,revision) != true
            if(forceEdge || !onlyChangedDrawerSamples || settledUnlock && !PrefsHelper.gpuEffects ||
                stampChanged || IconMaterialRenderer.needsRecording(view)){
                if(existingStamp!=null)existingStamp.set(location[0],location[1],visible.width(),visible.height(),scroll,wallpaper,revision)
                else repaintStamps[view]=RepaintStamp(location[0],location[1],visible.width(),visible.height(),scroll,wallpaper,revision)
                if(beforeDraw!=null && !LiveBlurEngine.isMoving)idleInvalidations++
                view.invalidate()
            }
        }
        roots?.forEach {it.invalidate()}
    }
    fun onIconThemeChanged(){
        FolderMaterialHook.invalidateGeometry()
        SurfaceMaterial.invalidateGeometry()
        anchors.clear();viewAnchors.clear();hosts.clear();rawFrames.clear();layerCache.clear();previews.clear();previewNext.clear();IconBitmapProcessor.clearCache();DynamicIconForeground.clear()
        invalidateShaders()
    }
    fun reloadNativeIcons(){
        val context=appContext ?: return
        try {
            val type=XposedHelpers.findClass("com.android.launcher3.LauncherAppState",context.classLoader)
            val state=XposedHelpers.callStaticMethod(type,"getInstanceNoCreate") ?: return
            val cache=XposedHelpers.callMethod(state,"getIconCache")
            val worker=XposedHelpers.getObjectField(cache,"mWorkerHandler") as? Handler
            val work=Runnable {
                try {XposedHelpers.callMethod(cache,"clearIconsCacheAndDb")}catch(_:Throwable){}
                Handler(Looper.getMainLooper()).post {
                    try {XposedHelpers.callMethod(state,"refreshAndReloadLauncher")}
                    catch(_:Throwable){XposedHelpers.callMethod(XposedHelpers.callMethod(state,"getModel"),"forceReload")}
                }
            }
            if(worker!=null)worker.post(work)else work.run()
        }catch(t:Throwable){GlassLogger.e("MaterialEngine","Native refresh unavailable",t)}
    }
    private fun raw(drawable:Drawable,forceRender:Boolean=false):Bitmap? {
        if(!forceRender && drawable is BitmapDrawable)return drawable.bitmap.takeUnless {it.isRecycled}
        val bitmap=try {XposedHelpers.getObjectField(drawable,"mBitmap") as? Bitmap}catch(_:Throwable){null}
        val specialTick=SpecialIconSupport.tick(drawable)
        val dynamic=specialTick!=null || drawable.javaClass.name.let {it.contains("Clock") || it.contains("Calendar")}
        if(!forceRender && bitmap!=null && !dynamic)return bitmap.takeUnless {it.isRecycled}
        val gpuDynamic=PrefsHelper.gpuEffects && SpecialIconSupport.dynamic(drawable) && android.os.Build.VERSION.SDK_INT>=33
        val tick=if(gpuDynamic)0L else specialTick ?: if(dynamic)System.currentTimeMillis()/1000 else 0L
        val generation=bitmap?.generationId ?: 0
        if(!forceRender)rawFrames[drawable]?.takeIf {it.tick==tick && it.generation==generation && it.width==drawable.bounds.width() && it.height==drawable.bounds.height()}?.let {return it.bitmap}
        val old=Rect(drawable.bounds)
        val nativeWidth=old.width().takeIf {it>0} ?: drawable.intrinsicWidth.takeIf {it>0} ?: 210
        val nativeHeight=old.height().takeIf {it>0} ?: drawable.intrinsicHeight.takeIf {it>0} ?: nativeWidth
        val scale=minOf(1f,768f/maxOf(nativeWidth,nativeHeight))
        val width=(nativeWidth*scale).toInt().coerceAtLeast(1)
        val height=(nativeHeight*scale).toInt().coerceAtLeast(1)
        val priorRecording=recording.get()
        val originalAlpha=drawable.alpha
        val captureOpaque=SpecialIconSupport.dynamic(drawable) && originalAlpha in 1..254
        android.os.Trace.beginSection("CherryPick.captureNativeIcon")
        return try {
            recording.set(true)
            if(captureOpaque)drawable.alpha=255
            val node=RenderNode("CherryPickSource");node.setPosition(0,0,width,height)
            try {
                // Retain native bounds and Flux path. Changing bounds to a square
                // distorts wide icons and can notify the OEM animation controller.
                val canvas=node.beginRecording(width,height)
                try {canvas.scale(scale,scale);canvas.translate(-old.left.toFloat(),-old.top.toFloat());drawable.draw(canvas)}finally{node.endRecording()}
                val hardware=try {XposedHelpers.callStaticMethod(HardwareRenderer::class.java,"createHardwareBitmap",node,width,height)}
                    catch(_:Throwable){XposedHelpers.callStaticMethod(Class.forName("android.view.ThreadedRenderer"),"createHardwareBitmap",node,width,height)} as? Bitmap
                val result=try {hardware?.copy(Bitmap.Config.ARGB_8888,false)}finally {hardware?.recycle()}
                result?.also {if(!forceRender)rawFrames[drawable]=RawFrame(it,tick,generation,old.width(),old.height())}
            }finally{node.discardDisplayList()}
        }catch(_:Throwable){if(forceRender)null else bitmap?.takeUnless {it.isRecycled}}
        finally{
            if(captureOpaque)drawable.alpha=originalAlpha
            if(priorRecording==null)recording.remove() else recording.set(priorRecording)
            android.os.Trace.endSection()
        }
    }

    internal fun snapshotPreviewIcons(packages:List<String> = emptyList()): List<PreviewIcons.Icon> {
        check(Looper.myLooper() == Looper.getMainLooper())
        val output = ArrayList<PreviewIcons.Icon>()
        val seen = HashSet<Drawable>()
        fun packageOf(view:View)=(view.tag?.let {NativeIconAccess.call(it,"getTargetComponent")} as? android.content.ComponentName)?.packageName
        val views=registeredViews().mapNotNull {it.get()}.filterIsInstance<android.widget.TextView>()
        val candidates=if(packages.isEmpty())views else packages.mapNotNull {pkg->views.firstOrNull {packageOf(it)==pkg}}
        val found=linkedSetOf<String>()
        for (view in candidates) {
            if (!view.isAttachedToWindow) continue
            val location = surfaceLocation(view)
            if (packages.isEmpty() && (location.drawer || location.folder)) continue
            val drawable = (NativeIconAccess.call(view, "getCompoundDrawable") as? Drawable)
                ?: view.compoundDrawables.getOrNull(1) ?: continue
            if (!seen.add(drawable)) continue
            val source = raw(drawable,true)?.takeUnless { it.isRecycled } ?: continue
            val mono = (NativeIconAccess.field(drawable, "mMonoIcon") as? Bitmap)?.takeUnless { it.isRecycled }
            val mask = (NativeIconAccess.field(drawable, "mBgBitmap") as? Bitmap)?.takeUnless { it.isRecycled }
            val bgPaint=NativeIconAccess.field(drawable,"mBgPaint") as? Paint
            val glyphPaint=NativeIconAccess.field(drawable,"mMonoPaint") as? Paint
            fun copy(bitmap: Bitmap): Bitmap {
                val ratio = minOf(1f, PreviewIcons.MAX_SIDE.toFloat() / maxOf(bitmap.width, bitmap.height))
                val scaled = Bitmap.createScaledBitmap(bitmap, (bitmap.width * ratio).toInt().coerceAtLeast(1),
                    (bitmap.height * ratio).toInt().coerceAtLeast(1), true)
                return try {requireNotNull(scaled.copy(Bitmap.Config.ARGB_8888, false))} finally {
                    if (scaled !== bitmap) scaled.recycle()
                }
            }
            try {
                val parts = if(mono!=null && mask!=null && bgPaint!=null && glyphPaint!=null && validMono(mono, mask)){
                    val oldBackground=Paint(bgPaint);val oldGlyph=Paint(glyphPaint)
                    try {
                        bgPaint.alpha=0;glyphPaint.alpha=255;glyphPaint.colorFilter=null
                        val foreground=raw(drawable,true) ?: continue
                        bgPaint.set(oldBackground);bgPaint.alpha=255
                        bgPaint.colorFilter=PorterDuffColorFilter(Color.WHITE,PorterDuff.Mode.SRC_IN)
                        glyphPaint.alpha=0
                        val shape=raw(drawable,true) ?: run {foreground.recycle();continue}
                        ProcessedIcon(foreground,shape,oldBackground.color)
                    }finally {bgPaint.set(oldBackground);glyphPaint.set(oldGlyph)}
                }else IconBitmapProcessor.previewLayers(source,100) ?: continue
                try {
                    output.add(PreviewIcons.Icon(copy(source),
                        parts.copy(glyphBitmap = copy(parts.glyphBitmap), plateMaskBitmap = copy(parts.plateMaskBitmap))))
                    packageOf(view)?.let(found::add)
                }finally {parts.glyphBitmap.recycle();parts.plateMaskBitmap.recycle()}
            }finally {source.recycle()}
            if (output.size == PreviewIconArchive.MAX_ICONS) break
        }
        if(packages.isNotEmpty()){
            val context=appContext
            if(context!=null)for(pkg in packages.filter {it !in found})runCatching {
                val app=context.getSystemService(android.content.pm.LauncherApps::class.java)
                    .getActivityList(pkg,android.os.Process.myUserHandle()).firstOrNull() ?: return@runCatching
                val state=de.robv.android.xposed.XposedHelpers.callStaticMethod(
                    context.classLoader.loadClass("com.android.launcher3.LauncherAppState"),"getInstance",context)
                val cache=NativeIconAccess.call(state,"getIconCache")
                val drawable=runCatching {de.robv.android.xposed.XposedHelpers.callMethod(cache,"getFullResIcon",app) as? Drawable}.getOrNull()
                    ?: app.getIcon(context.resources.displayMetrics.densityDpi)
                val image=Bitmap.createBitmap(192,192,Bitmap.Config.ARGB_8888)
                val originalBounds=Rect(drawable.bounds)
                try {drawable.setBounds(0,0,192,192);drawable.draw(Canvas(image))}
                finally {drawable.bounds=originalBounds}
                val parts=IconBitmapProcessor.previewLayers(image,100) ?: run {image.recycle();return@runCatching}
                output.add(PreviewIcons.Icon(image,parts))
                found.add(pkg)
            }
            // Match the user's selection, even when some icons were supplied by the cache.
            val ordered=packages.filter {it in found}
            val original=found.toList()
            return ordered.mapNotNull {pkg->output.getOrNull(original.indexOf(pkg))}.take(3)
        }
        return output
    }
    private fun validMono(mono: Bitmap, mask: Bitmap): Boolean {
        val logo = WallpaperHelper.forSoftwareCanvas(mono) ?: return false
        val plate = WallpaperHelper.forSoftwareCanvas(mask) ?: return false
        return IconBitmapProcessor.hasDistinctGlyph(logo, plate)
    }

    private fun layers(drawable:Drawable):ProcessedIcon? {
        SpecialIconSupport.packageOf(drawable)?.let {pkg ->
            val bitmap=raw(drawable) ?: return null
            if(pkg=="com.geteit.andwobble")return SpecialIconSupport.legacyLayers(bitmap)
            IconBitmapProcessor.markLayeredSource(bitmap)
            return if(PrefsHelper.gpuEffects && android.os.Build.VERSION.SDK_INT>=33)IconBitmapProcessor.nativeLayers(bitmap,PrefsHelper.bgOpacity)
                else IconBitmapProcessor.getOrProcess(bitmap,PrefsHelper.bgOpacity)
        }
        try {
            val mono=NativeIconAccess.field(drawable,"mMonoIcon") as? Bitmap
            val mask=NativeIconAccess.field(drawable,"mBgBitmap") as? Bitmap
            val bg=NativeIconAccess.field(drawable,"mBgPaint") as? Paint
            val foreground=NativeIconAccess.field(drawable,"mMonoPaint") as? Paint
            if(mono!=null && mask!=null && !mono.isRecycled && !mask.isRecycled &&
                validMono(mono, mask)){
                val palette = PrefsHelper.iconPalette
                val color = if (palette.custom) palette.background else bg?.color ?: Color.TRANSPARENT
                val tint = palette.filter.takeIf { palette.custom || palette.whiteGlyph }
                val density = appContext?.resources?.displayMetrics?.densityDpi
                if (tint != null && (mono.density == Bitmap.DENSITY_NONE || mono.density == density) &&
                    foreground?.shader == null && foreground?.xfermode == null &&
                    foreground?.maskFilter == null) {
                    // A source-in tint only needs the native logo alpha. Keeping
                    // the source lets the material cache reuse it across palettes.
                    val shape = WallpaperHelper.forSoftwareCanvas(mask)
                    if (shape != null) return ProcessedIcon(mono, shape, color, glyphTint = tint)
                }
                val output = Bitmap.createBitmap(mono.width, mono.height, Bitmap.Config.ARGB_8888)
                val paint = Paint(foreground ?: Paint()).apply {
                    alpha = 255
                    if (tint != null) colorFilter = tint
                }
                val target = Canvas(output)
                target.drawBitmap(WallpaperHelper.forCanvas(mono, target), 0f, 0f, paint)
                return ProcessedIcon(output, WallpaperHelper.forCanvas(mask, target), color)
            }
        }catch(_:Throwable){}
        Oxygen16IconSupport.background(drawable)?.let {return it}
        return raw(drawable)?.let {IconBitmapProcessor.getOrProcess(it,PrefsHelper.bgOpacity)}
    }
    private data class LayerCache(val revision:Long,val source:Bitmap?,val generation:Int,val palette:IconPalette,val layers:ProcessedIcon?,val width:Int,val height:Int,val compatibility:Long,val specialPackage:String?){
        fun matches(revision:Long,source:Bitmap?,generation:Int,palette:IconPalette,width:Int,height:Int,compatibility:Long,specialPackage:String?)=
            this.revision==revision && this.source==source && this.generation==generation &&
                this.width==width && this.height==height && this.compatibility==compatibility &&
                this.specialPackage==specialPackage && this.palette==palette
    }
    private val renderRectF = ThreadLocal.withInitial { RectF() }
    private val renderFillPaint = ThreadLocal.withInitial { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val renderRimPaint = ThreadLocal.withInitial { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    private val renderMaskPaint = ThreadLocal.withInitial { Paint(Paint.FILTER_BITMAP_FLAG).apply { blendMode = BlendMode.DST_IN } }
    private val glyphPaint = ThreadLocal.withInitial { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    private val layerCache=WeakHashMap<Drawable,LayerCache>()
    private data class DrawerTarget(val component: ComponentName, val user: UserHandle)
    private data class DrawerBinding(val tag: WeakReference<Any>, val target: DrawerTarget?)
    private data class DrawerLayerKey(val icon: LayerCache, val logo: Bitmap?, val logoGeneration: Int,
        val mask: Bitmap?, val maskGeneration: Int, val target: DrawerTarget?)
    private val drawerTargets = WeakHashMap<View, DrawerBinding>()
    private data class DrawerEntry(val key: DrawerLayerKey, val layers: ProcessedIcon?)
    private val drawerLayers = WeakHashMap<Drawable, DrawerEntry>()
    private val drawerSharedLayers=object:android.util.LruCache<DrawerLayerKey,ProcessedIcon>(12*1024*1024){
        override fun sizeOf(key:DrawerLayerKey,value:ProcessedIcon) =
            value.glyphBitmap.allocationByteCount + value.plateMaskBitmap.allocationByteCount +
                (key.icon.source?.allocationByteCount ?: 0)
    }
    private val drawerPending=WeakHashMap<Drawable,DrawerLayerKey>()
    private val drawerDeferred=WeakHashMap<View,Boolean>()
    private val drawerWorker=java.util.concurrent.Executors.newSingleThreadExecutor { work ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            work.run()
        }, "CpiDrawerIcons")
    }
    private var drawerInFlight=0

    private fun drawerTarget(owner: View): DrawerTarget? {
        val item = owner.tag ?: return null
        drawerTargets[owner]?.let { if (it.tag.get() === item) return it.target }
        val target = (NativeIconAccess.call(item, "getTargetComponent") as? ComponentName)?.let { component ->
            val user = NativeIconAccess.field(item, "user") as? UserHandle ?: Process.myUserHandle()
            DrawerTarget(component, user)
        }
        drawerTargets[owner] = DrawerBinding(WeakReference(item), target)
        return target
    }

    private fun loadDrawerArtwork(context: Context, key: DrawerLayerKey, opacity: Int): ProcessedIcon? {
        val target = key.target ?: return null
        val drawable = runCatching {
            context.getSystemService(LauncherApps::class.java)
                ?.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(target.component), target.user)
                ?.getIcon(context.resources.displayMetrics.densityDpi)
        }.getOrNull() ?: runCatching {
            if (target.user == Process.myUserHandle()) context.packageManager.getActivityIcon(target.component) else null
        }.getOrNull() ?: return null
        val edge = (key.icon.source?.width ?: maxOf(key.icon.width, key.icon.height)).coerceIn(48, 256)
        val artwork = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, edge, edge)
        drawable.draw(Canvas(artwork))
        return IconBitmapProcessor.drawerLayers(artwork, opacity, classic = true, layered = false)
            ?.takeIf(IconBitmapProcessor::hasDrawerArtwork)
    }

    private fun prepareDrawerLayers(drawable: Drawable, owner: View, sharedKey: DrawerLayerKey) {
        if(drawerPending.containsKey(drawable))return
        val key = sharedKey.icon
        if (key.source != null || sharedKey.logo != null || sharedKey.target != null) drawerSharedLayers.get(sharedKey)?.let {
            drawerLayers[drawable] = DrawerEntry(sharedKey, it)
            return
        }
        if(drawerInFlight>=24) {
            drawerDeferred[owner]=true
            return
        }
        val background = NativeIconAccess.field(drawable, "mColorBg") as? Int
            ?: (NativeIconAccess.field(drawable, "mBgPaint") as? Paint)?.color ?: Color.TRANSPARENT
        val settingsRevision = revision
        val foreground=(NativeIconAccess.field(drawable,"mMonoPaint") as? Paint)?.let(::Paint)
        val opacity=PrefsHelper.bgOpacity
        val classic=PrefsHelper.nativeClassicIcons
        val context = owner.context.applicationContext
        drawerPending[drawable]=sharedKey
        drawerInFlight++
        drawerWorker.execute {
            val palette=key.palette
            val tint=palette.filter.takeIf {palette.custom || palette.whiteGlyph}
            val parts=runCatching {
                val native = if (key.specialPackage == null) drawerMonoLayers(sharedKey, foreground,
                    if (palette.custom) palette.background else background, tint) else null
                native ?: run {
                    val source = key.source?.takeUnless { it.isRecycled }
                    val themed = source?.let {
                        if (key.specialPackage == "com.geteit.andwobble") SpecialIconSupport.legacyLayers(it)
                        else IconBitmapProcessor.drawerLayers(it, opacity, classic, key.specialPackage != null)
                    }
                    val validTheme = themed?.takeIf { key.specialPackage != null || IconBitmapProcessor.hasDrawerArtwork(it) }
                    val original = if (key.specialPackage == null && validTheme == null) {
                        loadDrawerArtwork(context, sharedKey, opacity)
                    } else null
                    (validTheme ?: original)?.let { icon ->
                        val color=if(palette.custom)palette.background else icon.bgColor
                        if(tint!=null && icon.artwork) {
                            val glyph=Bitmap.createBitmap(icon.glyphBitmap.width,icon.glyphBitmap.height,Bitmap.Config.ARGB_8888)
                            val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                                colorFilter = shadedIconGlyph(palette.foreground, .72f)
                            }
                            Canvas(glyph).drawBitmap(icon.glyphBitmap,0f,0f,paint)
                            icon.copy(glyphBitmap=glyph,bgColor=color)
                        } else icon.copy(bgColor=color,glyphTint=tint)
                    }
                }
            }.getOrNull()
            appearanceHandler.post {
                drawerInFlight--
                drawerPending.remove(drawable)
                if(PrefsHelper.iconsFeatureEnabled && revision == settingsRevision && PrefsHelper.iconPalette==palette) {
                    drawerLayers[drawable] = DrawerEntry(sharedKey, parts)
                    if (parts != null && (key.source != null || sharedKey.logo != null || sharedKey.target != null)) {
                        drawerSharedLayers.put(sharedKey, parts)
                    }
                }
                owner.postInvalidateOnAnimation()
                drawable.invalidateSelf()
                if(drawerInFlight<=12 && drawerDeferred.isNotEmpty()){
                    val deferred=drawerDeferred.keys.toList()
                    drawerDeferred.clear()
                    deferred.forEach {it.postInvalidateOnAnimation()}
                }
            }
        }
    }

    private fun drawerMonoLayers(key: DrawerLayerKey, foreground: Paint?, color: Int,
        tint: PorterDuffColorFilter?): ProcessedIcon? {
        val mono = key.logo?.let(WallpaperHelper::forSoftwareCanvas) ?: return null
        val shape = key.mask?.let(WallpaperHelper::forSoftwareCanvas) ?: return null
        // Some theme packages provide an empty mono layer or use the whole plate as its alpha.
        // In either case a source-in tint cannot recover any artwork.
        if (!IconBitmapProcessor.hasDistinctGlyph(mono, shape)) return null
        val paint = (foreground ?: Paint()).apply {
            alpha = 255
            if (tint != null) colorFilter = tint
        }
        val output = Bitmap.createBitmap(mono.width, mono.height, Bitmap.Config.ARGB_8888)
        Canvas(output).drawBitmap(mono, null, Rect(0, 0, output.width, output.height), paint)
        return ProcessedIcon(output, shape, color)
    }

    private fun cachedLayers(drawable:Drawable, drawerOwner:View?=null):ProcessedIcon? {
        val source=(NativeIconAccess.field(drawable,"mBitmap") as? Bitmap) ?: (drawable as? BitmapDrawable)?.bitmap
        val specialTick=SpecialIconSupport.tick(drawable)
        val dynamic=specialTick!=null || drawable.javaClass.name.contains("Clock") || drawable.javaClass.name.contains("Calendar")
        val gpuDynamic=PrefsHelper.gpuEffects && SpecialIconSupport.dynamic(drawable) && android.os.Build.VERSION.SDK_INT>=33
        val stamp=revision+(if(gpuDynamic)0 else specialTick ?: if(dynamic)System.currentTimeMillis()/1000 else 0)
        val palette=PrefsHelper.iconPalette
        val compatibility=Oxygen16IconSupport.stamp(drawable)
        val specialPackage=SpecialIconSupport.packageOf(drawable)
        val sourceGeneration=source?.generationId ?: 0
        val boundsW=drawable.bounds.width()
        val boundsH=drawable.bounds.height()
        val existing=layerCache[drawable]
        if (drawerOwner == null && existing?.matches(stamp,source,sourceGeneration,palette,boundsW,boundsH,compatibility,specialPackage) == true) {
            return existing.layers
        }
        var key:LayerCache?=null
        if (drawerOwner != null) {
            key=LayerCache(stamp,source,sourceGeneration,palette,null,boundsW,boundsH,compatibility,specialPackage)
            val mono = (NativeIconAccess.field(drawable, "mMonoIcon") as? Bitmap)?.takeUnless { it.isRecycled }
            val mask = (NativeIconAccess.field(drawable, "mBgBitmap") as? Bitmap)?.takeUnless { it.isRecycled }
            val drawerKey = DrawerLayerKey(key, mono, mono?.generationId ?: 0, mask, mask?.generationId ?: 0,
                drawerTarget(drawerOwner))
            drawerLayers[drawable]?.let { if (it.key == drawerKey) return it.layers }
            prepareDrawerLayers(drawable, drawerOwner, drawerKey)
            return drawerLayers[drawable]?.takeIf { it.key == drawerKey }?.layers
        }
        if (existing?.matches(stamp,source,sourceGeneration,palette,boundsW,boundsH,compatibility,specialPackage) == true) return existing.layers
        val result=layers(drawable)
        if(result!=null && specialPackage==null)SpecialIconSupport.rememberMask(result.plateMaskBitmap)
        if(result!=null || !gpuDynamic) {
            layerCache[drawable]=key?.copy(layers=result)
                ?: LayerCache(stamp,source,sourceGeneration,palette,result,boundsW,boundsH,compatibility,specialPackage)
        }
        return result
    }
    private fun sourceRect(bitmap:Bitmap,a:Anchor?):RectF {
        if(a==null)return RectF(0f,0f,bitmap.width.toFloat(),bitmap.height.toFloat())
        val footprint=RectF(a.x,a.y,a.x+a.iconW,a.y+a.iconH)
        return WallpaperFootprint.source(bitmap,a.screenW,a.screenH,footprint,footprint)
    }
    private fun render(canvas:Canvas,bounds:Rect,parts:ProcessedIcon,a:Anchor?,wallpaper:Bitmap?,
        binding:IconMaterialRenderer.Binding?=null,drawer:Boolean=a?.drawer==true || binding?.drawer==true) {
        // The native surface can be screen-wide. Reuse the desktop material
        // texture and let the GPU scale it, instead of rebuilding all effects
        // into a 1200px CPU bitmap for every new native drawable.
        val width=parts.plateMaskBitmap.width
        val height=parts.plateMaskBitmap.height
        if(bounds.width()>width*1.1f || bounds.height()>height*1.1f){
            val save=canvas.save()
            canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
            canvas.scale(bounds.width().toFloat()/width,bounds.height().toFloat()/height)
            try {render(canvas,Rect(0,0,width,height),parts,a,wallpaper,binding,drawer)}finally{canvas.restoreToCount(save)}
            return
        }
        val compatible=wallpaper?.takeUnless {it.isRecycled}?.let {WallpaperHelper.forCanvas(it,canvas)}
        // A flat fallback can be recorded while a newer wallpaper is loading.
        // Existing samplers may still belong to the previous display list.
        if(compatible==null && PrefsHelper.iconsNeedWallpaper && binding!=null && !binding.foreign && samplesWallpaper(a) &&
            Looper.myLooper()==Looper.getMainLooper()){
            pendingIconBackdrops[binding.view]=true
        }
        val baseMask = GlassGeometry.cornerMask(parts.plateMaskBitmap, PrefsHelper.iconRounding)
        val plateMask = if (baseMask === parts.plateMaskBitmap && compatible != null && PrefsHelper.liquidGlass)
            GlassGeometry.refinedMask(baseMask) else baseMask
        // Native surface capture enlarges a 210px icon to e.g. 1200px.
        // Material geometry scales, but the sampled wallpaper footprint must
        // stay the size of the original icon, not the offscreen surface.
        val trackPosition=binding?.foreign==false && canvas.isHardwareAccelerated && PrefsHelper.gpuEffects
        val source=if(trackPosition) null else compatible?.let {sourceRect(it,a)}
        val plateColor = when {
            PrefsHelper.desktopLightIconGlass -> Color.WHITE
            PrefsHelper.desktopClearDarkIcons -> Color.BLACK
            PrefsHelper.blurEnabled -> PrefsHelper.iconPlateColor(parts.bgColor)
            else -> parts.bgColor
        }
        val plateOpacity = PrefsHelper.bgOpacity
        val folderBackdrop=PrefsHelper.iconBackdropBlurEnabled && PrefsHelper.folderIconsBlurEnabled &&
            (binding?.view?.let(FolderMaterialHook::ownsBackdrop)==true || a?.openFolder==true)
        val style=GlassStyle.icons().copy(folderBackdrop=folderBackdrop)
        val lighterDrawer=drawer && com.cosmod.launcherglass.util.PerformancePolicy.lightDrawer
        IconMaterialRenderer.draw(canvas,bounds,plateMask,parts.glyphBitmap,plateColor,
            plateOpacity*255/100,false,compatible,source,binding,
            style=style.copy(liquid=style.liquid && !lighterDrawer,extendedLens=width!=height,
                newEngine=style.newEngine && !lighterDrawer),
            glyphTint=parts.glyphTint,drawer=drawer){target,local,blurred ->
            if(!blurred && !style.darkIconFace){
                val localF=renderRectF.get()!!.apply {set(local)}
                val save=target.saveLayer(localF,null)
                val paint=renderFillPaint.get()!!.apply {
                    shader=null
                    xfermode=null
                    colorFilter=PorterDuffColorFilter((plateOpacity*255/100 shl 24) or (plateColor and 0xffffff),PorterDuff.Mode.SRC_IN)
                }
                target.drawBitmap(WallpaperHelper.forCanvas(plateMask,target),null,local,paint)
                if (!PrefsHelper.desktopLightIconGlass && !PrefsHelper.desktopClearDarkIcons && PrefsHelper.gradientOpacity > 0) {
                    paint.colorFilter=null;paint.shader=GlassVolume.shader(local.height().toFloat(),PrefsHelper.gradientOpacity)
                    paint.xfermode=PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
                    target.drawRect(local,paint)
                }
                target.restoreToCount(save)
            }
            if(PrefsHelper.iconStroke && PrefsHelper.strokeOpacity>0){
                target.drawBitmap(GlassGeometry.rim(plateMask),null,local,renderRimPaint.get()!!)
            }
            if (baseMask === parts.plateMaskBitmap && PrefsHelper.logoSize <= 100) {
                drawIconGlyph(target, local, parts)
            } else {
                val localF=renderRectF.get()!!.apply {set(local)}
                val saved = target.saveLayer(localF, null)
                try {
                    drawIconGlyph(target, local, parts)
                    target.drawBitmap(plateMask, null, local, renderMaskPaint.get()!!)
                } finally {
                    target.restoreToCount(saved)
                }
            }
        }
    }
    private fun drawIconGlyph(canvas: Canvas, bounds: Rect, parts: ProcessedIcon) {
        val paint = glyphPaint.get()!!.apply { colorFilter = parts.glyphTint }
        val glyph = WallpaperHelper.forCanvas(parts.glyphBitmap, canvas)
        if (parts.artwork) GlyphMaterialRenderer.scaled(canvas, bounds) { canvas.drawBitmap(glyph, null, bounds, paint) }
        else GlyphMaterialRenderer.draw(canvas, bounds, glyph, paint)
    }

    private fun samplesWallpaper(a:Anchor?):Boolean = a?.drawer!=true && PrefsHelper.iconBackdropBlurEnabled &&
        (a?.folder!=true || PrefsHelper.folderIconsBlurEnabled) && a?.openFolder!=true

    private fun wallpaper(a:Anchor?):Bitmap? =
        if(samplesWallpaper(a) && PrefsHelper.iconsNeedWallpaper)
            WallpaperHelper.getBlurredWallpaper(appContext) else null
    /** Live complete material for one native animation. No global last-app state. */
    private fun snapshot(original:Drawable,backgroundOnly:Boolean=false,explicitHost:View?=null):Drawable? {
        if(!PrefsHelper.iconsFeatureEnabled)return null
        val complete=Oxygen16IconSupport.snapshotParts(original) ?: cachedLayers(original) ?: run {
            GlassLogger.i("MaterialEngine","No material layers for animation: ${original.javaClass.name}, raw=${raw(original)?.width}")
            return null
        }
        val parts = if (backgroundOnly) complete.copy(
            glyphBitmap = Bitmap.createBitmap(complete.glyphBitmap.width, complete.glyphBitmap.height, Bitmap.Config.ARGB_8888),
            glyphTint = null,
        ) else complete
        val bitmap=raw(original)
        val owner=explicitHost ?: host(original)
        val bounds=Rect(0,0,bitmap?.width ?: 210,bitmap?.height ?: 210)
        val a=owner?.let {viewAnchors[it] ?: anchor(it,bounds)} ?: bitmap?.let {anchors[it]}
        // The native renderer may request repeated draws of this material.
        // Keep the shared wallpaper live, not baked into a snapshot.
        return object:Drawable(){
            private val paint=Paint()
            override fun draw(canvas:Canvas){
                if(!PrefsHelper.enabled){
                    val old=Rect(original.bounds)
                    try {original.bounds=this.bounds;original.draw(canvas)}finally{original.bounds=old}
                    return
                }
                val layer=if(paint.alpha<255)canvas.saveLayerAlpha(RectF(this.bounds),paint.alpha)else canvas.save()
                val materialBounds=Rect(this.bounds)
                val materialAlpha=paint.alpha
                // Legacy setDrawable uses this wrapper directly instead of a
                // FastBitmapDrawable draw hook. Keep the 17 renderer unchanged.
                if(NativeSurfaceLive.usesLegacyRenderer && NativeSurfaceLive.recordingMaterial)
                    NativeSurfaceLive.capture(canvas,parts.plateMaskBitmap.width,parts.plateMaskBitmap.height) {target ->
                    val saved=if(materialAlpha<255)target.saveLayerAlpha(RectF(materialBounds),materialAlpha)else target.save()
                    val rect=NativeSurfaceLive.sampleBounds(materialBounds)
                    val sample=if(rect!=null && a!=null)a.copy(x=rect.left,y=rect.top,iconW=rect.width(),iconH=rect.height())else a
                    try {render(target,materialBounds,parts,sample,wallpaper(sample))}finally{target.restoreToCount(saved)}
                }
                try {render(canvas,this.bounds,parts,a,wallpaper(a))}finally{canvas.restoreToCount(layer)}
            }
            override fun setAlpha(value:Int){paint.alpha=value}
            override fun getAlpha()=paint.alpha
            override fun setColorFilter(filter:ColorFilter?){paint.colorFilter=filter}
            @Deprecated("Deprecated in Java")override fun getOpacity()=PixelFormat.TRANSLUCENT
            override fun getIntrinsicWidth()=bounds.width()
            override fun getIntrinsicHeight()=bounds.height()
        }.apply {setBounds(bounds)}.also {nativeDrawables[it]=true}
    }
    /** Retain the native adaptive layer's motion while applying the same logo color as the workspace. */
    private val emptyForeground = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)

    private class FloatingForeground(drawable: Drawable, val color: Int) : Drawable() {
        private val reference = WeakReference(drawable)
        val inner get() = reference.get()
        private val paint = Paint().apply { colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN) }
        override fun draw(canvas: Canvas) {
            val drawable = inner ?: return
            val layer = canvas.saveLayer(RectF(drawable.bounds), paint)
            try { drawable.draw(canvas) } finally { canvas.restoreToCount(layer) }
        }
        override fun setAlpha(alpha: Int) { inner?.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { inner?.colorFilter = colorFilter }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private class FloatingBackground(val inner:Drawable,val material:Drawable,val view:View):Drawable(){
        override fun draw(canvas:Canvas){
            val clip=try {XposedHelpers.getObjectField(view,"mClipPath") as? Path}catch(_:Throwable){null}
            val rect=RectF(inner.bounds)
            if(clip!=null && !clip.isEmpty)clip.computeBounds(rect,true)
            if(rect.isEmpty){inner.draw(canvas);return}
            val save=canvas.save()
            try {
                if(clip!=null && !clip.isEmpty)canvas.clipPath(clip)
                material.bounds=Rect(rect.left.toInt(),rect.top.toInt(),rect.right.toInt(),rect.bottom.toInt())
                material.alpha=inner.alpha
                material.draw(canvas)
            }finally{canvas.restoreToCount(save)}
        }
        override fun setAlpha(alpha:Int){inner.alpha=alpha}
        override fun getAlpha()=inner.alpha
        override fun setColorFilter(filter:ColorFilter?){inner.colorFilter=filter}
        @Deprecated("Deprecated in Java")override fun getOpacity()=PixelFormat.TRANSLUCENT
    }
    private fun drawMaterial(drawable:Drawable,canvas:Canvas,bounds:Rect):Boolean {
                if(!PrefsHelper.iconsFeatureEnabled)return false
                // Never extract an icon from a composed drag preview snapshot.
                if(nativeDrawables.containsKey(drawable) || DragPreviewMaterial.isPreview(drawable))return false
                if(bounds.isEmpty)return false
                if(drawable.alpha==0)return true
                // FolderPagedView records the adjacent page during opening.
                // Reject fully clipped icons before reading pixels, extracting
                // layers or baking glyph shadows/contours for that hidden page.
                if(canvas.quickReject(bounds.left.toFloat(),bounds.top.toFloat(),bounds.right.toFloat(),bounds.bottom.toFloat()))return true
                // OEM surface snapshots already contain desktop glass. Process
                // the clicked icon's original layers, never extract/tint that
                // composed snapshot for a second time.
                val surfaceSource=NativeSurfaceLive.materialSource ?: NativeSurfaceLive.originalDrawingSource
                val owner=surfaceSource ?: host(drawable)
                // OEM edit-mode select dots record this icon again into their
                // own node, often as a fresh constantState copy per draw. Show
                // the element's own material: no per-copy layers or sampler.
                val foreign=surfaceSource==null && owner!=null && ForeignDraw.isForeign(owner)
                val identity=if(foreign)ForeignDraw.original(owner!!,drawable)else drawable
                // The OEM can record an adjacent page before it becomes
                // visible. A screen-space visibility rejection would cache an
                // empty icon until an unrelated invalidation (e.g. unlock).
                // Only the recording canvas may reject its own local content.
                val sourceIcon=surfaceSource?.let {try {XposedHelpers.callMethod(it,"getIcon") as? Drawable}catch(_:Throwable){null}} ?: identity
                if(SpecialIconSupport.isContainer(sourceIcon))return false
                val drawerOwner = owner?.takeIf {surfaceSource==null && isDrawerIcon(it)}
                val drawer = drawerOwner!=null
                if(drawerOwner!=null && !SpecialIconSupport.dynamic(sourceIcon) &&
                    !NativeSurfaceLive.recordingMaterial && !DragPreviewMaterial.captures(canvas)){
                    val parts=cachedLayers(sourceIcon,drawerOwner) ?: return false
                    val alpha=drawable.alpha
                    if(alpha<=0)return true
                    val layer=if(alpha<255)canvas.saveLayerAlpha(RectF(bounds),alpha)else canvas.save()
                    try {render(canvas,bounds,parts,null,null,drawer=true)}finally{canvas.restoreToCount(layer)}
                    return true
                }
                val nativeParts=cachedLayers(sourceIcon) ?: return false
                // Native drag preview Picture: leave this plate's footprint
                // empty and draw the same live material inside the DragView.
                if(surfaceSource==null && DragPreviewMaterial.captures(canvas)){
                    @Suppress("DEPRECATION")
                    val local=Matrix().also {canvas.getMatrix(it)}
                    previewTransform.get()?.let {local.setConcat(it,Matrix(local))}
                    val rect=RectF(bounds);local.mapRect(rect)
                    val preview=folderPreview.get()==true || owner?.javaClass?.name?.contains("FolderIcon")==true
                    val mini=MiniIconRefresh.isMini(preview,rect.width(),rect.height(),bounds.width(),bounds.height())
                    if(DragPreviewMaterial.captureIcon(canvas,sourceIcon,bounds,owner,drawable.alpha,mini,
                        GlassGeometry.cornerMask(nativeParts.plateMaskBitmap, PrefsHelper.iconRounding)))return true
                }
                val gpuDynamic=PrefsHelper.gpuEffects && SpecialIconSupport.dynamic(sourceIcon) && sourceIcon.alpha==255 &&
                    android.os.Build.VERSION.SDK_INT>=33 && canvas.isHardwareAccelerated && surfaceSource==null
                val parts=if(gpuDynamic)DynamicIconForeground.plate(nativeParts)else nativeParts
                val bitmap=raw(sourceIcon)
                val saved=bitmap?.let {anchors[it]}
                val capture=bitmap!=null && (bounds.width()>bitmap.width*1.1f || bounds.height()>bitmap.height*1.1f)
                val inTransition=LiveBlurEngine.isAppLaunchInProgress || !LiveBlurEngine.isResumed
                val a=if(surfaceSource!=null)anchor(surfaceSource,Rect(0,0,bitmap?.width ?: 210,bitmap?.height ?: 210)) else if(capture && saved!=null)saved else owner?.let {
                    val nativeBounds=if(bitmap!=null)Rect(0,0,bitmap.width,bitmap.height)else bounds
                    anchor(it,nativeBounds)
                } ?: saved
                if((LiveBlurEngine.isAppLaunchInProgress || !LiveBlurEngine.isResumed) && transitionDrawLogs++<16)
                    GlassLogger.i("MaterialEngine","Transition draw: ${drawable.javaClass.simpleName}, host=${owner?.javaClass?.simpleName}, bounds=$bounds, source=${sourceIcon.javaClass.simpleName}/${bitmap?.width}, anchor=$a, blur=${wallpaper(a)?.width}, hardware=${canvas.isHardwareAccelerated}")
                if(a!=null && bitmap!=null && !capture && !inTransition)anchors[bitmap]=a
                if(LiveBlurEngine.isWorkspaceScrolling && scrollDrawLogs++<24)
                    GlassLogger.i("MaterialEngine","Scroll sample: host=${owner?.javaClass?.simpleName}, anchor=$a")
                if(surfaceSource==null && a!=null && !drawer)NativeSurfaceLive.prewarm(parts.plateMaskBitmap.width,a.screenW)
                val materialAlpha=drawable.alpha
                if(materialAlpha<=0)return true
                if(NativeSurfaceLive.recordingMaterial){
                    val materialBounds=Rect(bounds)
                    NativeSurfaceLive.capture(canvas,parts.plateMaskBitmap.width,parts.plateMaskBitmap.height) { target ->
                    val layer=if(materialAlpha<255)target.saveLayerAlpha(RectF(materialBounds),materialAlpha)else target.save()
                    val rect=NativeSurfaceLive.sampleBounds(materialBounds)
                    val sample=if(rect!=null && a!=null)a.copy(x=rect.left,y=rect.top,iconW=rect.width(),iconH=rect.height())else a
                    try {render(target,materialBounds,parts,sample,wallpaper(sample))}finally{target.restoreToCount(layer)}
                    }
                }
                @Suppress("DEPRECATION")
                val binding=if(surfaceSource==null && owner!=null && a!=null && canvas.isHardwareAccelerated){
                    val local=Matrix().also {canvas.getMatrix(it)}
                    previewTransform.get()?.let {local.setConcat(it,Matrix(local))}
                    val rect=RectF(bounds);local.mapRect(rect)
                    val preview=folderPreview.get()==true || owner.javaClass.name.contains("FolderIcon")
                    val mini=MiniIconRefresh.isMini(preview,rect.width(),rect.height(),bounds.width(),bounds.height())
                    if(preview && PrefsHelper.optimizeMiniIcons && previewSizeLogs.add("${owner.javaClass.name}:${owner.width}x${owner.height}:$mini:${folderPreview.get()==true}"))
                        GlassLogger.i("MaterialEngine","Folder preview pacing: host=${owner.javaClass.simpleName}/${owner.width}x${owner.height}, local=${rect.width()}x${rect.height()}, native=${bounds.width()}x${bounds.height()}, mini=$mini, limit=${MiniIconRefresh.fps(PrefsHelper.liveFps,mini,PrefsHelper.optimizeMiniIcons)} FPS")
                    IconMaterialRenderer.Binding(owner,identity,rect,a.screenW,a.screenH,mini,materialAlpha,
                        lift=!a.folder && !drawer,foreign=foreign,drawer=drawer)
                }else null
                val layer=if(materialAlpha<255)canvas.saveLayerAlpha(RectF(bounds),materialAlpha)else canvas.save()
                try {
                    render(canvas,bounds,parts,a,wallpaper(a),binding)
                    if(gpuDynamic && bitmap!=null) {
                        DynamicIconForeground.draw(sourceIcon,canvas,bounds,nativeParts.bgColor,bitmap,reuse=foreign) {target ->
                            val prior=recording.get();recording.set(true)
                            try {sourceIcon.draw(target)}finally{recording.set(prior)}
                        }
                    }
                } finally {canvas.restoreToCount(layer)}
                return true
    }
    /**
     * One icon of a native drag preview, drawn live inside the DragView. The
     * material is the source icon's own (never extracted from the snapshot)
     * and binds to [owner], the view that draws the preview, so samples and
     * lifted backdrops follow the dragged position.
     */
    internal fun drawDragIcon(icon:Drawable,canvas:Canvas,bounds:Rect,owner:View,alpha:Int,mini:Boolean):Boolean {
        if(bounds.isEmpty)return false
        if(canvas.quickReject(bounds.left.toFloat(),bounds.top.toFloat(),bounds.right.toFloat(),bounds.bottom.toFloat()))return true
        if(SpecialIconSupport.isContainer(icon))return false
        val nativeParts=cachedLayers(icon) ?: return false
        val gpuDynamic=PrefsHelper.gpuEffects && SpecialIconSupport.dynamic(icon) && android.os.Build.VERSION.SDK_INT>=33 && canvas.isHardwareAccelerated
        val parts=if(gpuDynamic)DynamicIconForeground.plate(nativeParts)else nativeParts
        val bitmap=raw(icon)
        registerLiveView(owner)
        val a=anchor(owner,if(bitmap!=null)Rect(0,0,bitmap.width,bitmap.height)else bounds)
        @Suppress("DEPRECATION")
        val binding=if(canvas.isHardwareAccelerated){
            val local=Matrix().also {canvas.getMatrix(it)}
            val rect=RectF(bounds);local.mapRect(rect)
            // Folder preview items keep their resting wallpaper sample, at the
            // full rate: the dragged preview moves every frame.
            IconMaterialRenderer.Binding(owner,icon,rect,a.screenW,a.screenH,mini,alpha,lift=!mini,dragPreview=true)
        }else null
        val layer=if(alpha<255)canvas.saveLayerAlpha(RectF(bounds),alpha)else canvas.save()
        try {render(canvas,bounds,parts,a,wallpaper(a),binding)}finally{canvas.restoreToCount(layer)}
        if(gpuDynamic && bitmap!=null){
            DynamicIconForeground.draw(icon,canvas,bounds,nativeParts.bgColor,bitmap) {target ->
                val prior=recording.get();recording.set(true)
                try {icon.draw(target)}finally{recording.set(prior)}
            }
        }
        return true
    }
    /** Stock icon pixels for a drag preview element when no material can be drawn. */
    internal fun drawNativeIcon(icon:Drawable,canvas:Canvas,bounds:Rect,alpha:Float){
        val prior=recording.get();recording.set(true)
        val layer=if(alpha<1f)canvas.saveLayerAlpha(RectF(bounds),(alpha*255).toInt().coerceIn(0,255))else canvas.save()
        try {
            val internal=try {XposedHelpers.findMethodBestMatch(icon.javaClass,"drawInternal",Canvas::class.java,Rect::class.java)}catch(_:Throwable){null}
            if(internal!=null)internal.invoke(icon,canvas,bounds)else icon.draw(canvas)
        }catch(_:Throwable){}
        finally{canvas.restoreToCount(layer);recording.set(prior)}
    }
    fun init(lpparam:LoadPackageParam) {
        val loader=lpparam.classLoader
        NativeSurfaceLive.install(loader)
        DragPreviewMaterial.install(loader)
        FolderMaterialHook.install(loader)
        LiftedBackdrop.install(loader)
        MultiIconMaterialHook.install(loader)
        TransitionCapture.install(loader)
        AppGenieTransition.install(loader)
        LauncherIconSize.install(loader)
        ForeignDraw.install(loader)
        PhotoWidgetMaterial.install(loader)
        DockMaterial.install(loader)
        PageIndicatorGlass.install(loader)
        LauncherAppMenuGlass.install(loader)
        if (android.os.Build.VERSION.SDK_INT >= 33) DrawerGlass.install(loader)
        // Carry the source view through native asynchronous icon preparation.
        // The anchor belongs to this load request, never to a global last click.
        val modernLoader=XposedHelpers.findClassIfExists("com.android.launcher3.anim.iconsurfacemanager.loader.IconDrawableLoader",loader)
        val iconLoader=modernLoader ?: XposedHelpers.findClassIfExists("com.android.launcher3.anim.iconsurfacemanager.IconSurfaceRecord",loader)
        val loadMethods=if(modernLoader!=null)listOf("getIconResultForAsync","getIconResult","loadIcon")else listOf("onIconLoaded")
        if(iconLoader!=null)for(method in loadMethods) {
            ModuleHooks.hookAllMethods(iconLoader,method,object:XC_MethodHook(){
                override fun beforeHookedMethod(param:MethodHookParam){
                    val source=param.args.filterIsInstance<View>().firstOrNull {view ->
                        view.tag!=null && !view.javaClass.name.contains("Floating")
                    } ?: return
                    param.setObjectExtra("previousSource",loadingView.get());param.setObjectExtra("materialSource",source)
                    loadingView.set(source)
                }
                override fun afterHookedMethod(param:MethodHookParam){
                    val source=param.getObjectExtra("materialSource") as? View ?: return
                    try {
                        val result=param.result
                        val values=ArrayList<Any?>()
                        values.add(result)
                        if(result!=null)for(field in result.javaClass.declaredFields) {
                            if(java.lang.reflect.Modifier.isStatic(field.modifiers))continue
                            if(Drawable::class.java.isAssignableFrom(field.type) || Bitmap::class.java.isAssignableFrom(field.type)) {
                                field.isAccessible=true;values.add(field.get(result))
                            }
                        }
                        for(value in values)when(value){
                            is Drawable -> {
                                hosts[value]=WeakReference(source)
                                raw(value)?.let {bitmap -> anchors[bitmap]=anchor(source,Rect(0,0,bitmap.width,bitmap.height))}
                            }
                            is Bitmap -> anchors[value]=anchor(source,Rect(0,0,value.width,value.height))
                        }
                    }catch(_:Throwable){}
                    finally {loadingView.set(param.getObjectExtra("previousSource") as? View)}
                }
            })
        }
        XposedHelpers.findClassIfExists("com.android.launcher3.views.FloatingIconView",loader)?.let {floating->
            val original=floating.declaredFields.firstOrNull {it.name=="mOriginalIcon"}?.apply {isAccessible=true}
            if(original!=null)for(method in listOf("onAnimationEnd","fastFinish")){
                ModuleHooks.hookAllMethods(floating,method,object:XC_MethodHook(){
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        param.setObjectExtra("cpiReturningIcon", original.get(param.thisObject) as? View)
                    }
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!param.hasThrowable()) onNativeIconReturned(param.getObjectExtra("cpiReturningIcon") as? View)
                    }
                })
            }
        }
        // Adapt PLE's floating-background principle: wrap the native ClipIconView
        // background while preserving native draw, clipping and motion.
        for(name in listOf("com.android.launcher3.views.ClipIconView","com.android.launcher3.views.OplusClipIconView")) {
            val cls=XposedHelpers.findClassIfExists(name,loader) ?: continue
            ModuleHooks.hookAllMethods(cls,"draw",object:XC_MethodHook(){
                override fun beforeHookedMethod(param:MethodHookParam){
                    if(!PrefsHelper.enabled)return
                    val view=param.thisObject as? View ?: return
                    val background=try {XposedHelpers.getObjectField(view,"mBackground") as? Drawable}catch(_:Throwable){null} ?: return
                    if(background is FloatingBackground)return
                    var parent=view.parent as? View
                    var source:View?=null
                    repeat(8){
                        val current=parent ?: return@repeat
                        val candidate=try {XposedHelpers.getObjectField(current,"mOriginalIcon") as? View}catch(_:Throwable){null}
                        if(candidate!=null)source=candidate
                        parent=current.parent as? View
                    }
                    val owner=source ?: return
                    val original=try {XposedHelpers.callMethod(owner,"getIcon") as? Drawable}catch(_:Throwable){null} ?: return
                    val previous=floatingMaterials[view]
                    val entry = if (previous != null && previous.source === original && previous.native === background &&
                        previous.palette == PrefsHelper.iconPalette && previous.revision == revision) previous
                    else {
                        // A flattened icon has no independent moving layer. Use the same
                        // cached plate and logo as the desktop throughout the projection.
                        val complete = cachedLayers(original)?.rasterized == true
                        FloatingMaterial(original, background, PrefsHelper.iconPalette, revision,
                            snapshot(original, !complete, owner) ?: return, complete)
                            .also { floatingMaterials[view] = it }
                    }
                    param.setObjectExtra("nativeBackground",background)
                    XposedHelpers.setObjectField(view,"mBackground",FloatingBackground(background,entry.material,view))
                    val palette = PrefsHelper.iconPalette
                    if (entry.complete || palette.custom || palette.whiteGlyph) {
                        val foreground = NativeIconAccess.field(view, "mForeground") as? Drawable
                        if (foreground != null && foreground !is FloatingForeground) {
                            param.setObjectExtra("nativeForeground", foreground)
                            val tinted = if (entry.complete) emptyForeground else entry.foreground?.takeIf { it.inner === foreground && it.color == palette.foreground }
                                ?: FloatingForeground(foreground, palette.foreground).also { entry.foreground = it }
                            XposedHelpers.setObjectField(view, "mForeground", tinted)
                        }
                    }
                }
                override fun afterHookedMethod(param:MethodHookParam){
                    val background=param.getObjectExtra("nativeBackground") as? Drawable ?: return
                    XposedHelpers.setObjectField(param.thisObject,"mBackground",background)
                    param.getObjectExtra("nativeForeground")?.let {
                        XposedHelpers.setObjectField(param.thisObject, "mForeground", it)
                    }
                }
            })
        }
        for(name in listOf("com.android.launcher3.BubbleTextView","com.android.launcher3.OplusBubbleTextView","com.android.launcher3.folder.big.BigFolderItemIcon","com.android.launcher3.folder.FolderIcon","com.android.launcher3.folder.FlexibleFolderIcon")) {
            val cls=XposedHelpers.findClassIfExists(name,loader) ?: continue
            for(method in listOf("draw","onDraw"))ModuleHooks.hookAllMethods(cls,method,object:XC_MethodHook(){
                override fun beforeHookedMethod(param:MethodHookParam){
                    val view=param.thisObject as? View
                    if(view!=null){
                        registerLiveView(view)
                        bindSpecialView(view)
                    }
                    param.setObjectExtra("priorMaterialHost",drawingView.get());drawingView.set(view)
                }
                override fun afterHookedMethod(param:MethodHookParam){drawingView.set(param.getObjectExtra("priorMaterialHost") as? View)}
            })
        }
        val previewManager=XposedHelpers.findClassIfExists("com.android.launcher3.folder.PreviewItemManager",loader)
        if(previewManager!=null)ModuleHooks.hookAllMethods(previewManager,"drawPreviewItem",object:XC_MethodHook(){
            override fun beforeHookedMethod(param:MethodHookParam){
                if(!PrefsHelper.enabled || recording.get()==true)return
                val params=param.args.getOrNull(1) ?: return
                val owner=try {XposedHelpers.getObjectField(param.thisObject,"mIcon") as? View}catch(_:Throwable){null}
                bindPreviewItem(params,owner)
            }
        })
        val stacked=XposedHelpers.findClassIfExists("com.android.launcher3.folder.big.stacked.StackedDrawable",loader)
        if(stacked!=null)ModuleHooks.hookAllMethods(stacked,"draw",object:XC_MethodHook(){
            override fun beforeHookedMethod(param:MethodHookParam){
                if(!PrefsHelper.enabled || recording.get()==true)return
                val drawable=param.thisObject as? Drawable ?: return
                bindPreviewContainer(drawable,host(drawable))
            }
        })
        XposedHelpers.findClassIfExists("com.android.launcher3.folder.PreviewItemManager",loader)?.let {manager->
            ModuleHooks.hookAllMethods(manager,"drawCache",object:XC_MethodHook(){
                override fun beforeHookedMethod(param:MethodHookParam){
                    if(!PrefsHelper.enabled || !PrefsHelper.iconsFeatureEnabled)return
                    val owner=NativeIconAccess.field(param.thisObject,"mIcon") as? View ?: return
                    if(NativeIconAccess.field(owner,"mIsScrolling")==true)
                        param.result=false
                }
            })
            ModuleHooks.hookAllMethods(manager,"drawParams",object:XC_MethodHook(){
                override fun beforeHookedMethod(param:MethodHookParam){
                    if(!PrefsHelper.enabled || param.args.size !in 4..5 || folderPreview.get()==true)return
                    val owner=NativeIconAccess.field(param.thisObject,"mIcon") as? View ?: return
                    param.setObjectExtra("cpiPreviewDraw",true)
                    param.setObjectExtra("cpiPriorView",drawingView.get())
                    param.setObjectExtra("cpiPriorPreview",folderPreview.get())
                    drawingView.set(owner);folderPreview.set(true)
                }
                override fun afterHookedMethod(param:MethodHookParam){
                    if(param.getObjectExtra("cpiPreviewDraw")!=true)return
                    drawingView.set(param.getObjectExtra("cpiPriorView") as? View)
                    folderPreview.set(param.getObjectExtra("cpiPriorPreview") as? Boolean)
                }
            })
        }
        val preview=XposedHelpers.findClassIfExists("com.android.launcher3.folder.FolderPreviewDrawable",loader)
        if(preview!=null)ModuleHooks.hookAllMethods(preview,"draw",object:XC_MethodHook(){
            @Suppress("DEPRECATION")
            override fun beforeHookedMethod(param:MethodHookParam){
                if(!PrefsHelper.enabled || recording.get()==true)return
                val canvas=param.args.firstOrNull() as? Canvas ?: return
                val prior=previewTransform.get()
                val matrix=Matrix().also {canvas.getMatrix(it)}
                if(prior!=null)matrix.setConcat(prior,Matrix(matrix))
                param.setObjectExtra("priorPreviewTransform",prior)
                param.setObjectExtra("previewTransformSet",true)
                param.setObjectExtra("priorFolderPreview",folderPreview.get())
                folderPreview.set(true)
                previewTransform.set(matrix)
                try {
                    val drawable=param.thisObject as? Drawable ?: return
                    val owner=host(drawable) ?: return
                    val old=previews[drawable]
                    if(old==null || old.revision!=revision || NativeIconAccess.field(drawable,"mInvalid")==true){
                        bindPreviewContainer(drawable,owner)
                        XposedHelpers.setBooleanField(drawable,"mInvalid",true)
                        previews[drawable]=PreviewStamp(revision,null,0,0)
                    }
                }catch(t:Throwable){GlassLogger.e("MaterialEngine","Preview material refresh failed",t)}
            }
            override fun afterHookedMethod(param:MethodHookParam){
                if(param.getObjectExtra("previewTransformSet")==true){
                    previewTransform.set(param.getObjectExtra("priorPreviewTransform") as? Matrix)
                    folderPreview.set(param.getObjectExtra("priorFolderPreview") as? Boolean)
                }
            }
        })
        for(name in listOf("com.oplus.icons.OplusFastBitmapDrawable","com.android.launcher3.icons.FastBitmapDrawable","com.android.launcher3.icons.ThemedIconDrawable","com.android.launcher3.icons.OplusThemedIconDrawable")) {
            val cls=XposedHelpers.findClassIfExists(name,loader) ?: continue
            // Native drag previews draw their live materials first; the native
            // snapshot (badges, labels, dots) then draws on top, also when the
            // module was switched off after the preview had been recorded.
            ModuleHooks.hookAllMethods(cls,"drawInternal",object:XC_MethodHook(){
                override fun beforeHookedMethod(param:MethodHookParam){
                    val drawable=param.thisObject as? Drawable ?: return
                    if(recording.get()==true || !DragPreviewMaterial.isPreview(drawable))return
                    val canvas=param.args.firstOrNull() as? Canvas ?: return
                    val bounds=param.args.getOrNull(1) as? Rect ?: drawable.bounds
                    try {DragPreviewMaterial.replay(drawable,canvas,bounds,if(PrefsHelper.enabled)host(drawable)else null)}
                    catch(t:Throwable){if(preparationFailures.add(t.javaClass.name+":"+t.message))GlassLogger.e("MaterialEngine","Drag preview material failed",t)}
                }
            })
            ModuleHooks.hookAllMethods(cls,"drawInternal",object:XC_MethodHook(){
                override fun beforeHookedMethod(param:MethodHookParam){
                    if (!PrefsHelper.enabled || recording.get()==true) return
                    val drawable=param.thisObject as? Drawable ?: return
                    if (DragPreviewMaterial.isPreview(drawable)) return
                    // Keep the cover's native clipping and independent sub-layer motion on 16.6.8.
                    if (name=="com.oplus.icons.OplusFastBitmapDrawable" && Oxygen16IconSupport.background(drawable)!=null) return
                    val canvas=param.args.firstOrNull() as? Canvas ?: return
                    val bounds=param.args.getOrNull(1) as? Rect ?: drawable.bounds
                    try {
                        if (drawMaterial(drawable,canvas,bounds)) {
                            param.result=null
                            return
                        }
                    } catch(t:Throwable){
                        if(preparationFailures.add(t.javaClass.name+":"+t.message))
                            GlassLogger.e("MaterialEngine","Material preparation failed",t)
                    }
                }
            })
        }
        // Keep OEM placement and morphing. Its edge extensions stretch a single
        // sampled row into a stripe, which is inappropriate for transparent glass.
        val floating=XposedHelpers.findClassIfExists("com.android.launcher3.anim.floatingdrawable.IconDrawableView",loader)
        if(floating!=null)runCatching {
            val icon=floating.getDeclaredField("originalIconDrawable").apply {isAccessible=true}
            val extensions=listOf("topLeftExtentedDrawable","topRightExtentedDrawable",
                "btmLeftExtentedDrawable","btmRightExtentedDrawable").map {
                floating.getDeclaredField(it).apply {isAccessible=true}
            }
            val top=XposedHelpers.findMethodExact(floating.superclass,"setRealTopBgDrawable",Drawable::class.java)
            val bottom=XposedHelpers.findMethodExact(floating.superclass,"setRealBtmBgDrawable",Drawable::class.java)
            ModuleHooks.hookAllMethods(floating,"setDrawable",object:XC_MethodHook(){
                override fun afterHookedMethod(param:MethodHookParam){
                    if(!PrefsHelper.enabled || param.hasThrowable())return
                    val original=param.args.firstOrNull() as? Drawable ?: return
                    if(TransitionCapture.isViewCapture(original))return
                    val owner=param.thisObject
                    if(icon.get(owner)!==original || original.bounds.isEmpty)return
                    val material=snapshot(original) ?: return
                    material.bounds=original.bounds
                    material.alpha=original.alpha
                    top.invoke(owner,null)
                    bottom.invoke(owner,null)
                    extensions.forEach {it.set(owner,null)}
                    icon.set(owner,material)
                }
            })
        }
        GlassLogger.i("MaterialEngine","Next engine installed: native transitions, leased live icon material")
    }
    internal fun bindSpecialView(view:View){
        if(PrefsHelper.enabled && recording.get()!=true)SpecialIconSupport.bind(view,{recording.get()==true}) {icon,canvas ->
            drawMaterial(icon,canvas,icon.bounds)
        }
    }
}
