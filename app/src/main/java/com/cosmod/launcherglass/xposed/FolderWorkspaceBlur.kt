package com.cosmod.launcherglass.xposed

import android.graphics.RenderEffect
import android.graphics.Shader
import android.view.View
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import kotlin.math.roundToInt

/** Blurs only the native workspace layers while the folder is in front of them. */
internal class FolderWorkspaceBlur(dragLayer: View, views: List<View>, launcher: Any) {
    val dragLayer = WeakReference(dragLayer)
    private val layers = views.distinct().map(::Layer)
    private val stateManager = NativeIconAccess.call(launcher, "getStateManager")?.let(::WeakReference)
    private val initialState = stateManager?.get()?.let { NativeIconAccess.call(it, "getState") }
    private val density = dragLayer.resources.displayMetrics.density
    private val effects = arrayOfNulls<RenderEffect>(37)
    private var blurStep = 0
    private val wallpaper = NativeIconAccess.call(launcher, "getDepthController")?.let(WallpaperBlur::create)
    private val observer = dragLayer.viewTreeObserver
    private val restoreAfterAppReturn = ViewTreeObserver.OnPreDrawListener {
        if (blurStep > 0 && this.dragLayer.get()?.hasWindowFocus() == true) restoreLayers()
        true
    }

    init {
        observer.addOnPreDrawListener(restoreAfterAppReturn)
    }

    fun setProgress(progress: Float) {
        val step = (progress.coerceIn(0f, 1f) * effects.lastIndex).roundToInt()
        if (step == blurStep) return
        blurStep = step
        val effect = if (step == 0) null else effects[step] ?: run {
            val pixels = step * .5f * density
            RenderEffect.createBlurEffect(pixels, pixels, Shader.TileMode.DECAL)
                .also { effects[step] = it }
        }
        for (layer in layers) layer.view.get()?.setRenderEffect(effect)
        wallpaper?.apply(step.toFloat() / effects.lastIndex)
    }

    fun clear() {
        val activeObserver = if (observer.isAlive) observer else dragLayer.get()?.viewTreeObserver
        activeObserver?.removeOnPreDrawListener(restoreAfterAppReturn)
        setProgress(0f)
        wallpaper?.apply(0f)
        restoreLayers()
    }

    private fun restoreLayers() {
        if (layers.none(Layer::wasHidden)) return
        val manager = stateManager?.get() ?: return
        if (initialState != null && NativeIconAccess.call(manager, "getState") === initialState &&
            NativeIconAccess.call(manager, "isInTransition") == false
        ) {
            for (layer in layers) layer.restoreVisibility()
        }
    }

    private class Layer(view: View) {
        val view = WeakReference(view)
        private val visibility = view.visibility
        private val alpha = view.alpha
        private val transitionAlpha = view.transitionAlpha

        fun wasHidden() = view.get()?.let(::wasHidden) == true

        private fun wasHidden(target: View): Boolean = visibility == View.VISIBLE && alpha > 0f &&
            transitionAlpha > 0f && (target.visibility != View.VISIBLE || target.alpha == 0f || target.transitionAlpha == 0f)

        fun restoreVisibility() {
            val target = view.get() ?: return
            if (!wasHidden(target)) return
            target.visibility = visibility
            target.alpha = alpha
            target.transitionAlpha = transitionAlpha
        }
    }

    private class WallpaperBlur(
        controller: Any,
        private val baseline: Float,
        private val setter: Method,
    ) {
        private val controller = WeakReference(controller)
        private var available = true

        fun apply(progress: Float) {
            val target = controller.get() ?: return
            if (!available) return
            runCatching { setter.invoke(target, baseline + (1f - baseline) * progress, false) }
                .onFailure { available = false }
        }

        companion object {
            fun create(controller: Any): WallpaperBlur? {
                val baseline = (NativeIconAccess.call(controller, "getCurrentBlur") as? Number)
                    ?.toFloat()?.takeIf { it.isFinite() && it in 0f..1f } ?: return null
                val setter = runCatching {
                    controller.javaClass.getMethod(
                        "setBlurWithoutAnim", Float::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
                    )
                }.getOrNull() ?: return null
                return WallpaperBlur(controller, baseline, setter)
            }
        }
    }
}
