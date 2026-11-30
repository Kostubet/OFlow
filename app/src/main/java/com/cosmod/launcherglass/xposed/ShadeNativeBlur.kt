package com.cosmod.launcherglass.xposed

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.view.animation.AnimationUtils
import androidx.core.graphics.ColorUtils
import com.cosmod.launcherglass.ui.ShadeGlassSettings.Parameter as P
import com.cosmod.launcherglass.ui.ShadeGlassSettings.Profile
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import kotlin.math.roundToInt

/** Adjusts the existing blur transaction and scrim. No independent panel-sized layer. */
internal class ShadeNativeBlur(context:Context,loader:ClassLoader,
    private val profile:()->Profile?) {
    private val keyguard=context.getSystemService(KeyguardManager::class.java)
    private var control=WeakReference<View>(null)
    private val visibleBounds=Rect()
    private var visibilityFrame=Long.MIN_VALUE
    private var visibleThisFrame=false

    fun observe(view:View, visibilityChanged:Boolean=false) {
        if(control.get()!==view)control=WeakReference(view)
        else if(!visibilityChanged)return
        visibilityFrame=Long.MIN_VALUE
    }

    private fun active(window:View):Profile? {
        val profile=profile() ?: return null
        val view=control.get() ?: return null
        // In split mode, the platform shade can own the blur surface.
        if(window!==view.rootView && window.javaClass.name!="com.android.systemui.shade.NotificationShadeWindowView")return null
        if(window.display?.displayId!=view.display?.displayId)return null
        val frame=AnimationUtils.currentAnimationTimeMillis()
        if(visibilityFrame!=frame){
            visibilityFrame=frame
            visibleThisFrame=view.isAttachedToWindow && view.isShown && view.alpha>.001f && view.getGlobalVisibleRect(visibleBounds) &&
                keyguard?.isKeyguardLocked==false
        }
        return profile.takeIf {visibleThisFrame}
    }

    init {
        runCatching {installAndroidBlur(loader)}.onFailure {
            GlassLogger.e("ShadeGlass","Stock shade blur contract unavailable",it)
        }
        runCatching {installOplusBlur(loader)}.onFailure {
            GlassLogger.limited("ShadeGlass","oplus-window-blur") { "ColorOS window blur unavailable: ${it.javaClass.simpleName}" }
        }
        runCatching {installScrim(loader)}.onFailure {
            GlassLogger.e("ShadeGlass","Stock shade scrim contract unavailable",it)
        }
    }

    private fun installAndroidBlur(loader:ClassLoader) {
        val owner=loader.loadClass("com.android.systemui.statusbar.BlurUtils")
        val root=Class.forName("android.view.ViewRootImpl")
        val getView=root.getMethod("getView")
        val maxRadius=owner.getMethod("getMaxBlurRadius")
        val method=owner.getMethod("applyBlur",root,Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,Float::class.javaPrimitiveType)
        hookRadius(method,getView) { (maxRadius.invoke(it) as Number).toFloat() }
    }

    private fun installOplusBlur(loader:ClassLoader) {
        val owner=loader.loadClass("com.oplusos.systemui.common.blurability.motion.BlurUtils")
        val root=Class.forName("android.view.ViewRootImpl")
        val method=owner.getMethod("applyBlur",root,Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,Int::class.javaPrimitiveType,Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,Float::class.javaPrimitiveType)
        val radius=owner.getDeclaredField("maxBlurRadius").apply { isAccessible=true }
        hookRadius(method,root.getMethod("getView")) { radius.getInt(it).toFloat() }
    }

    private fun hookRadius(method:Method,getView:Method,stockMaxRadius:(Any)->Float) {
        XposedBridge.hookMethod(method,object:XC_MethodHook() {
            override fun beforeHookedMethod(p:MethodHookParam) {
                val radius=p.args[1] as Int
                if(profile()==null || radius<=0)return
                val rootImpl=p.args[0] ?: return
                runCatching {
                    val window=getView.invoke(rootImpl) as? View ?: return
                    val current=active(window) ?: return
                    val stockMax=stockMaxRadius(p.thisObject).coerceAtLeast(1f)
                    val amount=(radius/stockMax).coerceIn(0f,1f)
                    p.args[1]=(amount*current[P.RADIUS]*current.fraction(P.BLUR_OPACITY)*window.resources.displayMetrics.density).roundToInt()
                }
            }
        })
    }

    private fun installScrim(loader:ClassLoader) {
        val owner=loader.loadClass("com.android.systemui.statusbar.phone.ScrimController")
        val state=owner.getDeclaredField("mState").apply {isAccessible=true}
        val behind=owner.getDeclaredField("mScrimBehind").apply {isAccessible=true}
        val method=owner.getDeclaredMethod("updateScrimColor",View::class.java,
            Int::class.javaPrimitiveType,Float::class.javaPrimitiveType)
        XposedBridge.hookMethod(method,object:XC_MethodHook() {
            override fun beforeHookedMethod(p:MethodHookParam) {
                val opacity=p.args[2] as Float
                if(profile()==null || opacity<=0f || control.get()==null)return
                runCatching {
                    val controller=p.thisObject
                    if((state.get(controller) as? Enum<*>)?.name!="UNLOCKED" || behind.get(controller)!==p.args[0])return
                    val scrim=p.args[0] as View
                    val current=active(scrim.rootView) ?: return
                    val brightness=current.fraction(P.BRIGHTNESS)-1f
                    val stockTint=p.args[1] as Int
                    p.args[1]=ColorUtils.blendARGB(stockTint,if(brightness<0)Color.BLACK else Color.WHITE,
                        kotlin.math.abs(brightness)*.84f)
                    p.args[2]=(opacity*(.65f+1.6f*current.fraction(P.OPACITY))).coerceIn(0f,1f)
                }
            }
        })
    }
}
