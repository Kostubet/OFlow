package com.cosmod.launcherglass.xposed

import android.app.Application
import android.app.WallpaperManager
import com.cosmod.launcherglass.BuildConfig
import android.content.Context
import android.graphics.*
import android.os.*
import android.view.View
import android.view.ViewGroup
import android.view.LayoutInflater
import com.cosmod.launcherglass.ui.SettingsProvider
import com.cosmod.launcherglass.ui.LockscreenSettings
import com.cosmod.launcherglass.util.*
import de.robv.android.xposed.*
import java.util.WeakHashMap

/** Hooks the plugin's background-only view, leaving alert content and touch handling native. */
internal object LiveAlertGlass {
    private var prefs=Bundle();private var context:Context?=null
    private var hostLoader:ClassLoader?=null
    private val main=Handler(Looper.getMainLooper())
    private val views=WeakHashMap<View,Boolean>()
    fun previewSource():View? {
        val background=views.keys.weakSnapshot().firstOrNull {it.width>0 && it.height>0} ?: return null
        return generateSequence(background){it.parent as? View}.firstOrNull {node->
            generateSequence(node.javaClass as Class<*>?){it.superclass}.any {it.name==LiveAlertTargets.EXPANDED_CARD}
        } ?: background.parent as? View ?: background
    }
    private var uiHooksInstalled=false
    private var discoveryEnabled = false
    private val discoveryRoots = LinkedHashSet<View>()
    private val scanPendingRoots = Runnable {
        val pending = LinkedHashSet(discoveryRoots)
        discoveryRoots.clear()
        if (discoveryEnabled) {
            for (root in pending) {
                var parent = root.parent
                while (parent is View && parent !in pending) parent = parent.parent
                if (parent !is View) discover(root)
            }
        }
    }
    private var allowed=false
    private var guardEvaluated=false
    private var guard:android.content.SharedPreferences?=null
    private val hooked=HashSet<Class<*>>()
    private val clippedCards=HashSet<Class<*>>()
    private val cardClip=Path()
    private val cardMatrix=Matrix()
    private val originalSkip=WeakHashMap<View,Boolean>()
    fun diagnostics():String=PerformancePolicy.describe()+"\nallowed=$allowed, hooks=$uiHooksInstalled, views=${views.size}\n"+NotificationBannerGlass.diagnostics()+"\n"+AlertBackdrop.diagnostics()+"\n"+SoftGlassNative.diagnostics()+"\n"+AodWallpaperBlur.diagnostics()+"\n"+views.keys.weakSnapshot().take(8).joinToString("\n"){NativeAlertMaterial.describe(it)}
    private fun islandActive()=allowed && prefs.getBoolean(SettingsProvider.KEY_ENABLED,false) &&
        prefs.getBoolean("island_glass_enabled",false)

    @Synchronized private fun hookBackground(cls:Class<*>){
        if(cls.name!=LiveAlertTargets.CARD)return
        if(hooked.contains(cls))return
        val method=LiveAlertTargets.drawMethod(cls) ?: return
        XposedBridge.hookMethod(method,object:XC_MethodHook(){
            override fun beforeHookedMethod(p:MethodHookParam){
                if(allowed && SoftGlassNative.lockedActivityProfile()!=null)return
                if(!islandActive() && !NativeMaterialPreview.active(SurfacePreviewKind.LIVE))return
                val view=p.thisObject as View
                val canvas=p.args[0] as Canvas
                try {
                    val replaced=NativeAlertMaterial.draw(canvas,view,prefs,replacing=true)
                    val path=if(replaced)null else NativeAlertMaterial.contour(canvas,view,prefs)
                    if(!replaced && path==null)return
                    val save=canvas.save()
                    p.setObjectExtra("cpiAlertNativeClip",save)
                    p.setObjectExtra("cpiAlertReplaced",replaced)
                    if(replaced)canvas.clipRect(0,0,0,0)else canvas.clipPath(path!!)
                }catch(t:Throwable){GlassLogger.limited("LiveAlertGlass","nativeUnderlay"){"Native alert retained: "+t}}
            }
            override fun afterHookedMethod(p:MethodHookParam){
                val view = p.thisObject as View
                if (Looper.myLooper() == main.looper) views[view] = true
                val canvas=p.args[0] as Canvas
                val save=p.getObjectExtra("cpiAlertNativeClip") as? Int
                if(save!=null)canvas.restoreToCount(save)
                if(p.getObjectExtra("cpiAlertReplaced")==true)return
                if(p.hasThrowable())return
                try {
                    val profile=if(allowed) SoftGlassNative.lockedActivityProfile() else null
                    if(Build.VERSION.SDK_INT>=33 && profile!=null) SoftGlassActivityMaterial.draw(canvas,view,profile)
                    else if(islandActive()) NativeAlertMaterial.draw(canvas,view,prefs)
                }
                catch(t:Throwable){GlassLogger.limited("LiveAlertGlass","nativeOverlay"){"Native alert retained: "+t}}
            }
        })
        if(cls.name==LiveAlertTargets.CARD){
            val follow=cls.declaredMethods.firstOrNull {it.name=="setBlurRadiusFollowAlpha" && it.parameterTypes.contentEquals(arrayOf(Float::class.javaPrimitiveType))}
            if(follow!=null)XposedBridge.hookMethod(follow,object:XC_MethodHook(){
                override fun afterHookedMethod(p:MethodHookParam){
                    NativeAlertMaterial.nativeAlpha(p.thisObject as View,(p.args[0] as Number).toFloat())
                    if(!allowed)return
                    // Scale the radius the OEM just computed; never change its alpha.
                    val active=prefs.getBoolean(SettingsProvider.KEY_ENABLED,false) &&
                        prefs.getBoolean("island_glass_enabled",false) && SoftGlassNative.lockedActivityProfile()==null
                    NativeAlertMaterial.adjustBlur(p.thisObject as View,if(active)compositorBlur() else 12)
                }
            })
        }
        hooked.add(cls)
        GlassLogger.i("LiveAlertGlass","Background hook installed: ${cls.name}.${method.name}")
    }
    private fun compositorBlur():Int {
        val blur=KyantGlassEngine.optics(GlassSurface.LIVE).blur
        return (blur.radius(prefs.getInt("island_glass_blur",12).toFloat())*blur.opacity*.01f).toInt()
    }

    private fun hookCard(view:View){
        val type=generateSequence(view.javaClass as Class<*>?) {it.superclass}
            .firstOrNull {it.name==LiveAlertTargets.EXPANDED_CARD} ?: return
        if(!clippedCards.add(type))return
        try {
            val background=type.getDeclaredMethod("getBgView").apply { isAccessible = true }
            if (!View::class.java.isAssignableFrom(background.returnType)) return
            val draw=type.getDeclaredMethod("dispatchDraw",Canvas::class.java)
            XposedBridge.hookMethod(draw,object:XC_MethodHook(){
                override fun beforeHookedMethod(p:MethodHookParam){
                    if(!islandActive() || SoftGlassNative.lockedActivityProfile()!=null)return
                    val canvas=p.args[0] as Canvas
                    val card=p.thisObject as View
                    try {
                        val plate=background.invoke(card) as? View ?: return
                        if(plate.isLayoutRequested || plate.width<card.width*.85f || plate.height<card.height*.85f)return
                        val path=NativeAlertMaterial.contour(canvas,plate,prefs) ?: return
                        cardMatrix.reset()
                        plate.transformMatrixToGlobal(cardMatrix)
                        card.transformMatrixToLocal(cardMatrix)
                        path.transform(cardMatrix,cardClip)
                        val saved=canvas.save()
                        p.setObjectExtra("cpiLiveCardClip",saved)
                        canvas.clipPath(cardClip)
                    }catch(t:Throwable){
                        GlassLogger.limited("LiveAlertGlass","cardClip"){"Native card clip retained: "+t.javaClass.simpleName}
                    }
                }
                override fun afterHookedMethod(p:MethodHookParam){
                    val saved=p.getObjectExtra("cpiLiveCardClip") as? Int ?: return
                    (p.args[0] as Canvas).restoreToCount(saved)
                }
            })
        }catch(t:Throwable){
            GlassLogger.limited("LiveAlertGlass","cardClipHook"){"Native card layout retained: "+t.javaClass.simpleName}
        }
    }

    private fun discover(root:View?){
        if (root == null) return
        if (Looper.myLooper() != main.looper) {
            main.post { discover(root) }
            return
        }
        if (!allowed) return
        val needsMaterial = islandActive() ||
            SoftGlassNative.replaces(com.cosmod.launcherglass.ui.SoftGlassSettings.Surface.LOCK)
        val inspectVolume = if (VolumeGlass.needsDiscovery) VolumeGlass::onViewDiscovered else null
        try {LiveAlertTargets.visitViews(root, inspectVolume){view->
            if (!needsMaterial) return@visitViews
            SoftGlassNative.liveActivityLoader(view.javaClass.classLoader)
            hookBackground(view.javaClass)
            var parent=view.parent as? View
            repeat(4){
                parent?.let(::hookCard)
                parent=parent?.parent as? View
            }
            if (!originalSkip.containsKey(view)) {
                views[view] = true
                originalSkip[view] = view.willNotDraw()
                if (needsMaterial) {
                    view.setWillNotDraw(false)
                    view.postInvalidateOnAnimation()
                }
                GlassLogger.i("LiveAlertGlass","Expanded background discovered: "+NativeAlertMaterial.describe(view))
            }
        }}
        catch(t:Throwable){disable(t)}
    }

    private fun scheduleDiscovery(view: View?) {
        if (view == null) return
        if (Looper.myLooper() != main.looper) {
            main.post { scheduleDiscovery(view) }
            return
        }
        if (!discoveryEnabled) return
        if (VolumeGlass.needsDiscovery) VolumeGlass.onViewDiscovered(view)
        if (view.javaClass.name == LiveAlertTargets.CARD) {
            discover(view)
        } else if (view is ViewGroup && discoveryRoots.add(view) && !main.hasCallbacks(scanPendingRoots)) {
            main.post(scanPendingRoots)
        }
    }

    private fun enableDiscovery(enabled: Boolean) {
        if (discoveryEnabled == enabled) return
        discoveryEnabled = enabled
        if (!enabled) {
            main.removeCallbacks(scanPendingRoots)
            discoveryRoots.clear()
            return
        }
        try {
            if (!uiHooksInstalled) installViewHooks()
            scanRoots()
        } catch (error: Throwable) {
            disable(error)
        }
    }

    private fun disable(t:Throwable){
        allowed=false
        guardEvaluated=true
        enableDiscovery(false)
        ProgressiveStatusBarBlur.configure(prefs,false)
        NotificationBannerGlass.configure(false,prefs,null)
        AlertBackdrop.configure(false)
        LockscreenGlass.configure(Bundle(),false)
        context?.let {AodWallpaperBlur.configure(it,null,0)}
        VolumeGlass.configure(false,prefs,null)
        guard?.let {AlertStartupGuard.block(it)}
        views.keys.weakSnapshot().forEach {
            originalSkip[it]?.let(it::setWillNotDraw)
            NativeAlertMaterial.adjustBlur(it, 12, false)
            it.invalidate()
        }
        GlassLogger.e("LiveAlertGlass","Alert material disabled; native rendering retained",t)
    }
    private fun installViewHooks(){
        if(uiHooksInstalled || !allowed)return
        // Layout inflation has finished before inspection: plugin classes and
        // their dependencies are fully loaded before reflection or Kotlin code runs.
        XposedHelpers.findAndHookMethod(LayoutInflater::class.java,"inflate",org.xmlpull.v1.XmlPullParser::class.java,
            ViewGroup::class.java,Boolean::class.javaPrimitiveType,object:XC_MethodHook(){
                override fun afterHookedMethod(p:MethodHookParam){scheduleDiscovery(p.result as? View)}
            })
        XposedHelpers.findAndHookMethod(ViewGroup::class.java,"addView",View::class.java,Int::class.javaPrimitiveType,
            ViewGroup.LayoutParams::class.java,object:XC_MethodHook(){
                override fun afterHookedMethod(p:MethodHookParam){scheduleDiscovery(p.args[0] as? View)}
            })
        uiHooksInstalled=true
        GlassLogger.i("LiveAlertGlass","View discovery active; no ClassLoader hooks")
    }
    private fun scanRoots(){
        try {
            val global=XposedHelpers.callStaticMethod(Class.forName("android.view.WindowManagerGlobal"),"getInstance")
            val names=XposedHelpers.callMethod(global,"getViewRootNames") as? Array<*> ?: return
            for(name in names)discover(XposedHelpers.callMethod(global,"getRootView",name) as? View)
        }catch(t:Throwable){GlassLogger.limited("LiveAlertGlass","existingRoots"){"Existing roots unavailable; awaiting view inflation: $t"}}
    }
    fun lockWallpaperChanged() {
        views.keys.weakSnapshot().filter(View::isShown).forEach(View::postInvalidateOnAnimation)
    }

    private fun wallpaperTintChanged(colors: android.app.WallpaperColors?, which: Int) {
        if ((which and WallpaperManager.FLAG_SYSTEM) == 0) return
        val tintFollowsWallpaper = SurfaceTints.followsWallpaper(prefs)
        val bannerFollowsWallpaper = NotificationBannerGlass.followsWallpaper(prefs)
        if (!tintFollowsWallpaper && !bannerFollowsWallpaper) return
        val tone = IconPalette.wallpaperTone(colors)
        val changed = tintFollowsWallpaper && SurfaceTints.update(prefs, tone)
        if (changed) {
            lockWallpaperChanged()
            LockscreenGlass.onTintChanged()
            VolumeGlass.onTintChanged()
        }
        if (changed || bannerFollowsWallpaper) NotificationBannerGlass.wallpaperTintChanged(prefs, tone)
    }

    private fun load(next: Bundle){
        val c=context ?: return
        prefs=next
        PerformancePolicy.update(c,prefs)
        EdgeLight.update(prefs)
        KyantGlassEngine.update(prefs)
        val wallpaperTone = IconPalette.wallpaperTone(c)
        SurfaceTints.update(prefs, wallpaperTone)
        WallpaperGlow.update(prefs)
        val master=prefs.getBoolean(SettingsProvider.KEY_ENABLED,false)
        runCatching { ProgressiveStatusBarBlur.configure(prefs,master,hostLoader) }.onFailure {
            GlassLogger.e("ProgressiveStatusBarBlur","Could not apply status bar preferences",it)
        }
        SoftGlassNative.updateSystemUi(prefs)
        runCatching { ShadeGlass.configure(c,hostLoader,prefs,master) }.onFailure {
            GlassLogger.e("ShadeGlass","Could not apply shade preferences",it)
        }
        runCatching { hostLoader?.let { FlexibleGrid.configure(c, it, prefs, master) } }.onFailure {
            GlassLogger.e(FlexibleGrid.TAG, "Could not apply grid preferences", it)
        }
        val wantIsland=master && prefs.getBoolean("island_glass_enabled",false)
        val wantBanners=master && prefs.getBoolean("banner_glass_enabled",false)
        val wantSoftLock=master && SoftGlassNative.replaces(com.cosmod.launcherglass.ui.SoftGlassSettings.Surface.LOCK)
        val wantLock=master && (LockscreenSettings.requested(prefs) || wantSoftLock)
        val wantVolume=master && prefs.getBoolean("volume_glass_enabled") && !SoftGlassNative.replacesVolume()
        if((wantIsland || wantBanners || wantLock || wantVolume) && !guardEvaluated){
            guardEvaluated=true
            guard?.let {store->
                val started=SystemClock.elapsedRealtime()
                allowed=AlertStartupGuard.begin(store,started,BuildConfig.VERSION_CODE)
                if(allowed)main.postDelayed({AlertStartupGuard.stable(store,started)},30000L)
                else GlassLogger.i("LiveAlertGlass","Native fallback: previous alert startup was interrupted")
            }
        }
        val active=allowed && wantIsland
        val banners=NotificationBannerGlass.configure(
            allowed && wantBanners,
            prefs, hostLoader, wallpaperTone
        )
        AlertBackdrop.configure(active || banners || allowed && wantVolume && prefs.getInt("volume_glass_style",1)==1,c)
        LockscreenGlass.configure(prefs,allowed && wantLock)
        AodWallpaperBlur.configure(c,hostLoader,if(allowed && wantLock && prefs.getBoolean(LockscreenSettings.AOD_BLUR_ENABLED))
            prefs.getInt(LockscreenSettings.AOD_BLUR_RADIUS,16) else 0)
        VolumeGlass.configure(allowed && wantVolume,prefs,hostLoader)
        val nativeBlur=compositorBlur()
        val needsMaterial = active || allowed && wantSoftLock
        views.keys.weakSnapshot().forEach { view ->
            if (needsMaterial) view.setWillNotDraw(false)
            else originalSkip[view]?.let(view::setWillNotDraw)
            NativeAlertMaterial.adjustBlur(view, if (active) nativeBlur else 12, false)
            view.postInvalidateOnAnimation()
        }
        enableDiscovery(needsMaterial || VolumeGlass.needsDiscovery)
    }
    fun install(loader:ClassLoader){
        hostLoader=loader
        XposedHelpers.findAndHookMethod(Application::class.java,"attach",Context::class.java,object:XC_MethodHook(){
            override fun afterHookedMethod(p:MethodHookParam){
                if(context!=null)return
                try {
                    val c=LiveAlertTargets.bootstrapContext(p.thisObject as Application)
                    context=c
                    // The native controls can construct their shader before the provider returns settings.
                    SoftGlassNative.prepareSystemUi(c,loader)
                    ShadeGlass.prepareTileBlur(loader)
                    RuntimeReport.loaded(c,"systemui")
                    runCatching {LockscreenGlass.bind(c,loader)}.onFailure {
                        GlassLogger.e("LockscreenGlass","Lockscreen setup unavailable",it)
                    }
                    val store=c.createDeviceProtectedStorageContext().getSharedPreferences("cherrypick_alert_guard_v2",Context.MODE_PRIVATE)
                    guard=store
                    var settingsReceived=false
                    var recoveryContext:Context?=null
                    var recoveryReceiver:android.content.BroadcastReceiver?=null
                    var recoveryTask:Runnable?=null
                    var recoveryAttempts=0

                    fun stopRecovery(){
                        recoveryTask?.let(main::removeCallbacks)
                        recoveryTask=null
                        val receiver=recoveryReceiver
                        val owner=recoveryContext
                        recoveryReceiver=null
                        recoveryContext=null
                        if(receiver!=null && owner!=null){
                            try {owner.unregisterReceiver(receiver)}
                            catch(error:Exception){
                                GlassLogger.e("LiveAlertGlass","Could not remove settings recovery receiver",error)
                            }
                        }
                    }

                    val reload = HostSettingsReload(main, read = {
                        var snapshot:Bundle?=null
                        try {
                            snapshot=c.contentResolver.call(SettingsProvider.CONTENT_URI,SettingsProvider.METHOD_GET_ALL,null,null)
                            snapshot
                        }finally {
                            if(snapshot==null)main.post {
                                if(!settingsReceived){
                                    if(recoveryAttempts>=5){
                                        GlassLogger.i("LiveAlertGlass","SystemUI settings recovery exhausted; awaiting settings changes")
                                        stopRecovery()
                                    }else recoveryTask?.let {if(!main.hasCallbacks(it))main.postDelayed(it,2000L)}
                                }
                            }
                        }
                    }, apply = { snapshot ->
                        if(!settingsReceived){
                            settingsReceived=true
                            GlassLogger.i("LiveAlertGlass","SystemUI settings received: enabled="+
                                snapshot.getBoolean(SettingsProvider.KEY_ENABLED,false)+", recoveryAttempts="+recoveryAttempts)
                            stopRecovery()
                        }
                        try { load(snapshot) } catch (t: Throwable) { disable(t) }
                    })
                    HostControl.install(c,"systemui",{diagnostics()+"\n"+LockscreenGlass.diagnostics()+"\n"+ShadeGlass.diagnostics()+"\n"+ProgressiveStatusBarBlur.diagnostics()+"\n"+FlexibleGrid.diagnostics()},retry@{
                        AlertBackdrop.configure(false)
                        if(!AlertStartupGuard.clear(store))return@retry
                        guardEvaluated=false
                        allowed=false
                        enableDiscovery(false)
                        reload.reloadImmediately()
                    })
                    val restart=object:android.content.BroadcastReceiver(){
                        override fun onReceive(context:Context?,intent:android.content.Intent?){
                            if(intent?.action!=SystemUiControl.ACTION)return
                            if(!AlertStartupGuard.clear(store))return
                            FlexibleGrid.clearStartupForRestart(c)
                            resultCode=SystemUiControl.ACCEPTED
                            // A normal process exit, after the ordered reply reaches the app.
                            main.postDelayed({android.os.Process.killProcess(android.os.Process.myPid())},400L)
                        }
                    }
                    val filter=android.content.IntentFilter(SystemUiControl.ACTION)
                    androidx.core.content.ContextCompat.registerReceiver(c,restart,filter,SystemUiControl.PERMISSION,main,
                        androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
                    c.contentResolver.registerContentObserver(SettingsProvider.CONTENT_URI, true, reload)
                    runCatching {
                        WallpaperManager.getInstance(c).addOnColorsChangedListener({ colors, which ->
                            wallpaperTintChanged(colors, which)
                        }, main)
                    }.onFailure { error ->
                        GlassLogger.limited("LiveAlertGlass", "wallpaperTintListener") { error.toString() }
                    }
                    reload.reloadImmediately()
                    if(!settingsReceived){
                        GlassLogger.i("LiveAlertGlass","Initial SystemUI settings unavailable; waiting for recovery")
                        // Register after Application.attach, using the same owner for removal.
                        main.post {
                            if(!settingsReceived){
                                try {
                                    val owner=c.applicationContext ?: c
                                    val userManager=owner.getSystemService(UserManager::class.java)
                                    val task=Runnable {
                                        if(!settingsReceived && recoveryAttempts<5 && userManager?.isUserUnlocked==true){
                                            recoveryAttempts++
                                            GlassLogger.i("LiveAlertGlass","Retrying SystemUI settings: attempt "+recoveryAttempts)
                                            reload.onChange(false)
                                        }
                                    }
                                    recoveryTask=task
                                    if(userManager?.isUserUnlocked==true){
                                        main.post(task)
                                    }else{
                                        val receiver=object:android.content.BroadcastReceiver(){
                                            override fun onReceive(context:Context?,intent:android.content.Intent?){
                                                if(intent?.action==android.content.Intent.ACTION_USER_UNLOCKED &&
                                                    !settingsReceived && !main.hasCallbacks(task))main.post(task)
                                            }
                                        }
                                        try {
                                            androidx.core.content.ContextCompat.registerReceiver(owner,receiver,
                                                android.content.IntentFilter(android.content.Intent.ACTION_USER_UNLOCKED),null,main,
                                                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
                                            recoveryContext=owner
                                            recoveryReceiver=receiver
                                        }catch(error:Exception){
                                            GlassLogger.e("LiveAlertGlass","Settings recovery receiver unavailable",error)
                                        }
                                        // Close the race between the unlock check and registration.
                                        if(userManager?.isUserUnlocked==true && !main.hasCallbacks(task))main.post(task)
                                    }
                                }catch(error:Exception){
                                    GlassLogger.e("LiveAlertGlass","Settings recovery setup failed",error)
                                    stopRecovery()
                                }
                            }
                        }
                    }
                }catch(t:Throwable){disable(t)}
            }
        })
    }
}
