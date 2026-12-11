package com.cosmod.launcherglass.ui.onextbox

import android.graphics.Outline as AndroidOutline
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.View
import java.lang.reflect.Constructor
import java.lang.reflect.Method

/** Cached reflection bindings for ColorOS vendor blur, material strokes, outlines, and shadows. */
internal object OplusMaterialCompat {
    private val setBackgroundRenderEffectMethod: Method? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return@lazy null
        runCatching {
            Class.forName("com.oplus.view.OplusViewBackgroundRenderEffect").getMethod(
                "setBackgroundRenderEffect",
                RenderEffect::class.java,
                View::class.java,
            )
        }.getOrNull()
    }

    private class MaterialUtilBindings(
        val cornerCtor: Constructor<*>,
        val edgeCtor: Constructor<*>,
        val shadowCtor: Constructor<*>,
        val setCornerParams: Method,
        val setEdgeParams: Method,
        val setShadowParams: Method,
        val setCausticColor: Method?,
        val setCausticLayout: Method?,
        val setCausticParams: Method?,
    )

    private val materialUtil: MaterialUtilBindings? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        runCatching {
            val util = Class.forName("com.oplus.view.material.OplusMaterialUtil")
            val edgeClass = Class.forName("com.oplus.view.material.OplusMaterialEdgeParams")
            val shadowClass = Class.forName("com.oplus.view.material.OplusMaterialShadowParams")
            val cornerClass = Class.forName("com.oplus.view.material.OplusMaterialCornerParams")
            val intT = Int::class.javaPrimitiveType!!
            val floatT = Float::class.javaPrimitiveType!!
            MaterialUtilBindings(
                cornerCtor = cornerClass.getConstructor(floatT, floatT),
                edgeCtor = edgeClass.getConstructor(intT, floatT, floatT, floatT),
                shadowCtor = shadowClass.getConstructor(intT, floatT, floatT, floatT),
                setCornerParams = util.getMethod("setCornerParams", View::class.java, cornerClass),
                setEdgeParams = util.getMethod("setEdgeParams", View::class.java, edgeClass),
                setShadowParams = util.getMethod("setShadowParams", View::class.java, shadowClass),
                setCausticColor = runCatching {
                    util.getMethod("setOutlineCausticShadowColor", View::class.java, intT)
                }.getOrNull(),
                setCausticLayout = runCatching {
                    util.getMethod("setOutlineCausticShadowLayout", View::class.java, intT, intT, intT, intT)
                }.getOrNull(),
                setCausticParams = runCatching {
                    util.getMethod(
                        "setOutlineCausticShadowParams",
                        View::class.java,
                        floatT,
                        floatT,
                        floatT,
                        floatT,
                        floatT,
                        floatT,
                    )
                }.getOrNull(),
            )
        }.getOrNull()
    }

    private class OplusViewBindings(
        val ctor: Constructor<*>,
        val setOverrideLight: Method?,
        val setClipExpandSize: Method?,
        val setShadowClippingEnabled: Method?,
    )

    private val oplusView: OplusViewBindings? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        runCatching {
            val clazz = Class.forName("com.oplus.view.OplusView")
            val floatT = Float::class.javaPrimitiveType!!
            val intT = Int::class.javaPrimitiveType!!
            OplusViewBindings(
                ctor = clazz.getConstructor(View::class.java),
                setOverrideLight = runCatching {
                    clazz.getMethod("setOverrideLightSourceGeometry", floatT, floatT, floatT, floatT, floatT)
                }.getOrNull(),
                setClipExpandSize = runCatching {
                    clazz.getMethod("setClipExpandSize", View::class.java, intT, intT, intT, intT)
                }.getOrNull(),
                setShadowClippingEnabled = runCatching {
                    clazz.getMethod("setShadowClippingEnabled", View::class.java, Boolean::class.javaPrimitiveType!!)
                }.getOrNull(),
            )
        }.getOrNull()
    }

    private class OutlineAdapterBindings(
        val ctor: Constructor<*>,
        val setSmoothRoundRect: Method,
    )

    private val outlineAdapter: OutlineAdapterBindings? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        runCatching {
            val adapter = Class.forName("com.oplus.graphics.OplusOutlineAdapter")
            val floatT = Float::class.javaPrimitiveType!!
            OutlineAdapterBindings(
                ctor = adapter.getConstructor(AndroidOutline::class.java, Int::class.javaPrimitiveType!!),
                setSmoothRoundRect = adapter.getMethod("setSmoothRoundRect", Rect::class.java, floatT, floatT),
            )
        }.getOrNull()
    }

    private class ViewRootBlurBindings(
        val managerCtor: Constructor<*>,
        val paramCtor: Constructor<*>,
        val getBackgroundBlurDrawable: Method,
        val setBlurType: Method,
        val setMaterialParams: Method,
        val setSmoothCornerWeight: Method?,
        val setSmoothCornerType: Method?,
        val setBlurParams: Method,
        val setBlurRadius: Method,
        val setCornerRadius: Method,
        val setColor: Method,
    )

    private val viewRootBlur: ViewRootBlurBindings? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        runCatching {
            val managerClass = Class.forName("com.oplus.view.ViewRootManager")
            val paramsClass = Class.forName("com.oplus.graphics.OplusBlurParam")
            val intT = Int::class.javaPrimitiveType!!
            val floatT = Float::class.javaPrimitiveType!!
            ViewRootBlurBindings(
                managerCtor = managerClass.getConstructor(View::class.java),
                paramCtor = paramsClass.getConstructor(),
                getBackgroundBlurDrawable = managerClass.getMethod("getBackgroundBlurDrawable"),
                setBlurType = paramsClass.getMethod("setBlurType", intT),
                setMaterialParams = paramsClass.getMethod("setMaterialParams", intT, FloatArray::class.java, FloatArray::class.java),
                setSmoothCornerWeight = runCatching { paramsClass.getMethod("setSmoothCornerWeight", floatT) }.getOrNull(),
                setSmoothCornerType = runCatching { paramsClass.getMethod("setSmoothCornerType", intT) }.getOrNull(),
                setBlurParams = managerClass.getMethod("setBlurParams", paramsClass),
                setBlurRadius = managerClass.getMethod("setBlurRadius", intT),
                setCornerRadius = managerClass.getMethod("setCornerRadius", floatT, floatT, floatT, floatT),
                setColor = managerClass.getMethod("setColor", intT),
            )
        }.getOrNull()
    }

    fun setBackgroundRenderEffect(view: View, effect: RenderEffect?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val method = setBackgroundRenderEffectMethod ?: return false
        return runCatching {
            method.invoke(null, effect, view)
            true
        }.getOrDefault(false)
    }

    fun setCornerParams(view: View, radius: Float, weight: Float): Boolean {
        val m = materialUtil ?: return false
        return runCatching {
            val corner = m.cornerCtor.newInstance(radius, weight)
            m.setCornerParams.invoke(null, view, corner) != false
        }.getOrDefault(false)
    }

    fun setEdgeParams(view: View, type: Int, width: Float, alpha: Float, offset: Float = 0f): Boolean {
        val m = materialUtil ?: return false
        return runCatching {
            val edge = m.edgeCtor.newInstance(type, width, alpha, offset)
            m.setEdgeParams.invoke(null, view, edge) != false
        }.getOrDefault(false)
    }

    fun clearEdgeParams(view: View) {
        val m = materialUtil ?: return
        runCatching { m.setEdgeParams.invoke(null, view, null) }
    }

    fun setShadowParams(view: View, type: Int, fadeScale: Float, fadeIn: Float, fadeOut: Float): Boolean {
        val m = materialUtil ?: return false
        return runCatching {
            val shadow = m.shadowCtor.newInstance(type, fadeScale, fadeIn, fadeOut)
            m.setShadowParams.invoke(null, view, shadow) != false
        }.getOrDefault(false)
    }

    fun clearShadowParams(view: View) {
        val m = materialUtil ?: return
        runCatching { m.setShadowParams.invoke(null, view, null) }
    }

    fun clearAllMaterialParams(view: View) {
        val m = materialUtil ?: return
        runCatching { m.setCornerParams.invoke(null, view, null) }
        runCatching { m.setEdgeParams.invoke(null, view, null) }
        runCatching { m.setShadowParams.invoke(null, view, null) }
    }

    fun applyCausticShadow(
        view: View,
        color: Int,
        layoutBottom: Int,
        radius: Float,
        offsetX: Float,
        offsetY: Float,
        p3: Float,
        p4: Float,
        p5: Float,
    ): Boolean {
        val m = materialUtil ?: return false
        return runCatching {
            val colorOk = m.setCausticColor?.invoke(null, view, color) as? Boolean ?: false
            val layoutOk = m.setCausticLayout?.invoke(null, view, 0, 0, 0, layoutBottom) as? Boolean ?: false
            val paramsOk = m.setCausticParams?.invoke(null, view, radius, offsetX, offsetY, p3, p4, p5) as? Boolean ?: false
            colorOk && layoutOk && paramsOk
        }.getOrDefault(false)
    }

    fun setOverrideLightSourceGeometry(view: View, x: Float, y: Float, z: Float, radius: Float, intensity: Float): Boolean {
        val o = oplusView ?: return false
        val method = o.setOverrideLight ?: return false
        return runCatching {
            val instance = o.ctor.newInstance(view)
            method.invoke(instance, x, y, z, radius, intensity)
            true
        }.getOrDefault(false)
    }

    fun setShadowClippingEnabled(view: View, enabled: Boolean) {
        val method = oplusView?.setShadowClippingEnabled ?: return
        runCatching { method.invoke(null, view, enabled) }
    }

    fun setClipExpandSize(view: View, left: Int, top: Int, right: Int, bottom: Int) {
        val method = oplusView?.setClipExpandSize ?: return
        runCatching { method.invoke(null, view, left, top, right, bottom) }
    }

    fun setSmoothOutlineRoundRect(outline: AndroidOutline, bounds: Rect, radius: Float, weight: Float): Boolean {
        val a = outlineAdapter ?: return false
        return runCatching {
            val adapter = a.ctor.newInstance(outline, 1)
            a.setSmoothRoundRect.invoke(adapter, bounds, radius, weight)
            true
        }.getOrDefault(false)
    }

    fun createOrUpdatePanelBlur(
        view: View,
        existingManager: Any?,
        blurType: Int,
        mode: Int,
        blendFloats: FloatArray,
        mixFloats: FloatArray,
        smoothWeight: Float,
        blurRadius: Int,
        cornerRadius: Float,
        tintColor: Int,
        onManager: (Any) -> Unit,
    ): Drawable? {
        val b = viewRootBlur ?: return null
        return runCatching {
            val manager = existingManager ?: b.managerCtor.newInstance(view).also(onManager)
            val params = b.paramCtor.newInstance()
            val drawable = b.getBackgroundBlurDrawable.invoke(manager) as? Drawable ?: return null
            b.setBlurType.invoke(params, blurType)
            b.setMaterialParams.invoke(params, mode, blendFloats, mixFloats)
            b.setSmoothCornerWeight?.invoke(params, smoothWeight)
            b.setSmoothCornerType?.invoke(params, 1)
            b.setBlurParams.invoke(manager, params)
            b.setBlurRadius.invoke(manager, blurRadius)
            b.setCornerRadius.invoke(manager, cornerRadius, cornerRadius, cornerRadius, cornerRadius)
            b.setColor.invoke(manager, tintColor)
            drawable
        }.getOrNull()
    }

    fun clearPanelBlurRadius(manager: Any?) {
        if (manager == null) return
        val b = viewRootBlur ?: return
        runCatching { b.setBlurRadius.invoke(manager, 0) }
    }
}
