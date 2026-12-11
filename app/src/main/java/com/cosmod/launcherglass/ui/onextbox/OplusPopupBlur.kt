// Android compositor adapter from ONextBox, MiToverG422 and contributors.
// SPDX-License-Identifier: GPL-3.0-only
package com.cosmod.launcherglass.ui.onextbox

import android.graphics.drawable.Drawable
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.graphics.Color
import io.github.suqi8.coui.kmp.effect.MaterialBlurBlendMode
import io.github.suqi8.coui.kmp.effect.MaterialBlurSpec
import io.github.suqi8.coui.kmp.theme.COUIRoundCorner
import java.lang.reflect.Constructor
import java.lang.reflect.Method

private object OplusPopupBlurCache {
    @Volatile
    private var resolved = false
    private var available = false
    private var managerCtor: Constructor<*>? = null
    private var blurParamCtor: Constructor<*>? = null
    private var setBlurType: Method? = null
    private var setMaterialParams: Method? = null
    private var setSmoothCornerWeight: Method? = null
    private var setSmoothCornerType: Method? = null
    private var setBlurParams: Method? = null
    private var setBlurRadius: Method? = null
    private var setCornerRadius: Method? = null
    private var setColor: Method? = null
    private var getBackgroundBlurDrawable: Method? = null

    private fun ensureResolved() {
        if (resolved) return
        synchronized(this) {
            if (resolved) return
            runCatching {
                val managerClass = Class.forName("com.oplus.view.ViewRootManager")
                val blurParamClass = Class.forName("com.oplus.graphics.OplusBlurParam")
                val intType = Int::class.javaPrimitiveType
                val floatType = Float::class.javaPrimitiveType

                managerCtor = managerClass.getConstructor(View::class.java)
                blurParamCtor = blurParamClass.getConstructor()
                setBlurType = blurParamClass.getMethod("setBlurType", intType)
                setMaterialParams = blurParamClass.getMethod(
                    "setMaterialParams",
                    intType,
                    FloatArray::class.java,
                    FloatArray::class.java,
                )
                setSmoothCornerWeight = runCatching {
                    blurParamClass.getMethod("setSmoothCornerWeight", floatType)
                }.getOrNull()
                setSmoothCornerType = runCatching {
                    blurParamClass.getMethod("setSmoothCornerType", intType)
                }.getOrNull()
                setBlurParams = managerClass.getMethod("setBlurParams", blurParamClass)
                setBlurRadius = managerClass.getMethod("setBlurRadius", intType)
                setCornerRadius = managerClass.getMethod(
                    "setCornerRadius",
                    floatType,
                    floatType,
                    floatType,
                    floatType,
                )
                setColor = managerClass.getMethod("setColor", intType)
                getBackgroundBlurDrawable = managerClass.getMethod("getBackgroundBlurDrawable")
                available = true
            }
            resolved = true
        }
    }

    fun createBackdrop(view: View, spec: MaterialBlurSpec, radius: Float): Drawable? = runCatching {
        if (Settings.System.getInt(view.context.contentResolver, "system_material_blur_enable", 0) != 1) return null
        if (view.context.getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled != true) return null
        ensureResolved()
        if (!available) return null

        val manager = managerCtor!!.newInstance(view)
        val blurParam = blurParamCtor!!.newInstance()
        val mode = when (spec.blendMode) {
            MaterialBlurBlendMode.Overlay -> 2
            MaterialBlurBlendMode.ColorDodge -> 3
            MaterialBlurBlendMode.GlowOverlay -> 4
            MaterialBlurBlendMode.GlowColorDodge -> 5
        }
        setBlurType!!.invoke(blurParam, 2)
        setMaterialParams!!.invoke(blurParam, mode, spec.blendColor.channels(), spec.mixColor.channels())
        runCatching {
            setSmoothCornerWeight?.invoke(blurParam, COUIRoundCorner.Normal.Weight)
            setSmoothCornerType?.invoke(blurParam, 1)
        }
        setBlurParams!!.invoke(manager, blurParam)
        setBlurRadius!!.invoke(manager, spec.blurRadiusPx.toInt())
        setCornerRadius!!.invoke(manager, radius, radius, radius, radius)
        setColor!!.invoke(manager, android.graphics.Color.TRANSPARENT)
        getBackgroundBlurDrawable!!.invoke(manager) as? Drawable
    }.getOrNull()
}

internal fun applyOplusPopupBlur(view: View, spec: MaterialBlurSpec, radius: Float): Boolean {
    val backdrop = createOplusPopupBackdrop(view, spec, radius) ?: return false
    view.background = backdrop
    return true
}

internal fun createOplusPopupBackdrop(view: View, spec: MaterialBlurSpec, radius: Float): Drawable? =
    OplusPopupBlurCache.createBackdrop(view, spec, radius)

private fun Color.channels() = floatArrayOf(red, green, blue, alpha)
