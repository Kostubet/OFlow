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
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import kotlin.math.roundToInt

/** Adjusts the existing blur transaction and scrim. No independent panel-sized layer. */
internal class ShadeNativeBlur(private val context:Context,loader:ClassLoader,
    private val profile:()->Profile?) {
    private val keyguard=context.getSystemService(KeyguardManager::class.java)
    private var control=WeakReference<View>(null)
    private val visibleBounds=Rect()
    private var visibilityFrame=Long.MIN_VALUE
    private var visibleThisFrame=false
    private var qsFraction = 0f
    private var notificationFraction = 0f
    private var scrimProxy = WeakReference<Any>(null)
    private var scrimConfig = WeakReference<Any>(null)
    private var applyConfig: Method? = null
    private var appliedRadius = -1
    private var keyguardFrame = Long.MIN_VALUE
    private var unlocked = false

    fun diagnostics() = "scrim=${scrimConfig.get() != null}, qs=$qsFraction, radius=$appliedRadius"

    fun hasRoot() = control.get() != null

    fun refresh() {
        if (qsFraction <= 0f) return
        if (profile() == null) appliedRadius = -1
        runCatching { scrimProxy.get()?.let { applyConfig?.invoke(it) } }
            .onFailure { GlassLogger.limited("ShadeGlass", "refresh") { "Could not refresh backdrop: $it" } }
    }

    fun observe(view:View, visibilityChanged:Boolean=false) {
        if(control.get()!==view)control=WeakReference(view)
        else if(!visibilityChanged)return
        visibilityFrame=Long.MIN_VALUE
    }

    private fun unlocked(frame: Long): Boolean {
        if (keyguardFrame != frame) {
            keyguardFrame = frame
            unlocked = keyguard?.isKeyguardLocked == false
        }
        return unlocked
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
                unlocked(frame)
        }
        return profile.takeIf {visibleThisFrame}
    }

    init {
        runCatching { installPlatformScrim(loader) }.onFailure {
            GlassLogger.limited("ShadeGlass", "platform-scrim") { "ColorOS platform scrim unavailable: $it" }
        }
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

    private fun installPlatformScrim(loader: ClassLoader) {
        val extension = loader.loadClass("com.oplus.systemui.statusbar.phone.ScrimControllerExImp")
        val panel = loader.loadClass("com.android.systemui.shade.PanelType")
        val quickSettings = panel.getDeclaredField("QS_PANEL").get(null)
        val notifications = panel.getDeclaredField("NOTIFICATION_PANEL").get(null)
        val float = Float::class.javaPrimitiveType!!
        val position = extension.getDeclaredMethod("setQsPosition", float, Int::class.javaPrimitiveType,
            panel, loader.loadClass("kotlin.jvm.functions.Function2"))
        val proxy = loader.loadClass("com.oplusos.systemui.common.blurability.ViewBlurProxy")
        val getConfig = proxy.getDeclaredMethod("getBlurConfig")
        applyConfig = proxy.getDeclaredMethod("applyBlurConfig")
        val stockRadius = getConfig.returnType.getDeclaredMethod("getBlurRadius")
        val radius = getConfig.returnType.getDeclaredMethod("platformBlurRadiusForAmount", float)
        XposedBridge.hookMethod(position, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val fraction = param.args[0] as Float
                if (!fraction.isFinite()) return
                if (param.args[2] === notifications) {
                    notificationFraction = fraction.coerceIn(0f, 1f)
                    if (notificationFraction > qsFraction) appliedRadius = -1
                    return
                }
                if (param.args[2] !== quickSettings) return
                val previous = qsFraction
                qsFraction = fraction.coerceIn(0f, 1f)
                if (previous > 0f && qsFraction > 0f && scrimConfig.get() != null) return
                if (qsFraction <= 0f) {
                    appliedRadius = -1
                    return
                }
                runCatching {
                    val controller = XposedHelpers.callMethod(param.thisObject, "getScrimController")
                    val behind = XposedHelpers.callMethod(controller, "getScrimBehind") ?: return
                    val ext = XposedHelpers.callMethod(behind, "getExt") ?: return
                    val target = XposedHelpers.callMethod(ext, "getViewBlurProxy") ?: return
                    scrimProxy = WeakReference(target)
                    scrimConfig = WeakReference(getConfig.invoke(target))
                }.onFailure { GlassLogger.limited("ShadeGlass", "scrim-target") { "Could not resolve backdrop: $it" } }
            }
        })
        XposedBridge.hookMethod(radius, object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val current = profile() ?: return
                if (qsFraction <= 0f || notificationFraction > qsFraction ||
                    param.thisObject !== scrimConfig.get() || param.hasThrowable() ||
                    !unlocked(AnimationUtils.currentAnimationTimeMillis())
                ) return
                val view = control.get()
                val density = view?.resources?.displayMetrics?.density ?: context.resources.displayMetrics.density
                val maximum = (stockRadius.invoke(param.thisObject) as Int).coerceAtLeast(1)
                val stockAmount = (param.result as Int).toFloat() / maximum
                appliedRadius = (stockAmount.coerceIn(0f, 1f) * current[P.RADIUS] *
                    current.fraction(P.BLUR_OPACITY) * density).roundToInt()
                param.result = appliedRadius
            }
        })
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
