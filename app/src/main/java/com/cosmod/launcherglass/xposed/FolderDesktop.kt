package com.cosmod.launcherglass.xposed

import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.util.FloatProperty
import android.view.View
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Blur the existing views in place. Never draw the workspace into the folder. */
internal class FolderDesktop private constructor(
    host: View,
    targets: List<View>,
    depth: Any,
    private val wallpaper: FloatProperty<Any>,
    private val baseline: Float,
) {
    private val parent = WeakReference(host)
    private val views = targets.map { WeakReference(it) }
    private val controller = WeakReference(depth)
    private val density = host.resources.displayMetrics.density
    private var step = 0
    private var lastBlur = baseline

    private val transform = Matrix()
    private val screen = RectF()
    private val appliedScreen = RectF()
    private val panelBlur = FolderPanelBlur()
    private var appliedRadius = -1f
    private var appliedOpacity = 0

    fun setProgress(progress: Float, root: View?, layout: FolderPresentation, style: GlassStyle?) {
        val host = parent.get() ?: return
        if (active[host] !== this) return
        val strength = FolderWorkspaceBlur.target(FolderSettings.workspaceBlur)
        val fraction = progress.coerceIn(0f, 1f)
        val blur = baseline + (strength - baseline) * fraction
        if (blur != lastBlur) {
            controller.get()?.let { wallpaper.setValue(it, blur) }
            lastBlur = blur
        }
        val next = FolderPresentation.blurStep(strength, fraction)
        val local = fraction > 0f && style != null && root != null
        val radius = if (local) FolderPresentation.panelRadius(style.radius, fraction) else -1f
        val opacity = if (local) style.engineOptics.blur.opacity else 0
        if (local) {
            transform.reset()
            root.transformMatrixToGlobal(transform)
            screen.set(layout.frame)
            transform.mapRect(screen)
        } else screen.setEmpty()
        if (next == step && radius == appliedRadius && opacity == appliedOpacity && screen == appliedScreen) return
        val outside = effect(next, density)
        if (local) panelBlur.prepare(radius * density, opacity)
        for (i in views.indices) {
            val view = views[i].get() ?: continue
            val filter = if (local) runCatching {
                panelBlur.apply(view, screen, outside)
            }.getOrElse { outside } else outside
            view.setRenderEffect(filter)
        }
        step = next
        appliedRadius = radius
        appliedOpacity = opacity
        appliedScreen.set(screen)
    }

    fun release() {
        val host = parent.get() ?: return
        if (active[host] !== this) return
        active.remove(host)
        if (step != 0 || appliedRadius >= 0) views.forEach { it.get()?.setRenderEffect(null) }
        if (lastBlur != baseline) controller.get()?.let { wallpaper.setValue(it, baseline) }
    }

    companion object {
        private val active = WeakHashMap<View, FolderDesktop>()
        private val effects = arrayOfNulls<RenderEffect>(FolderPresentation.BLUR_STEPS + 1)
        private var effectDensity = 0f
        private var blurProperty: FloatProperty<Any>? = null

        private fun effect(step: Int, density: Float): RenderEffect? {
            if (step == 0) return null
            if (effectDensity != density) {
                effects.fill(null)
                effectDensity = density
            }
            return effects[step] ?: run {
                val px = 18f * density * step / FolderPresentation.BLUR_STEPS
                RenderEffect.createBlurEffect(px, px, Shader.TileMode.DECAL).also { effects[step] = it }
            }
        }

        // On ColorOS 17.5.5 both methods drive the workspace alpha to zero
        // or back. Only replace that pair while we own the folder transition.
        fun install(loader: ClassLoader) {
            runCatching {
                val layer = loader.loadClass("com.android.launcher3.OplusDragLayer")
                val show = layer.getDeclaredMethod("showGaussianBlurViewForFolder")
                val hide = layer.getDeclaredMethod("hideGaussianBlurViewForFolder", Boolean::class.javaPrimitiveType)
                check(show.returnType == Void.TYPE && hide.returnType == Void.TYPE)
                val depth = loader.loadClass("com.android.launcher3.uioverrides.states.OplusDepthController")
                check(depth.getMethod("getCurrentBlur").returnType == Float::class.javaPrimitiveType)
                // This is the exact property used by setBlurWithoutAnim(amount, false).
                @Suppress("UNCHECKED_CAST")
                val property = depth.getDeclaredField("BLUR").apply { isAccessible = true }
                    .get(null) as FloatProperty<Any>
                val keepVisible = object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (active.containsKey(param.thisObject as? View ?: return)) param.result = null
                    }
                }
                ModuleHooks.hookMethod(show, keepVisible)
                ModuleHooks.hookMethod(hide, keepVisible)
                blurProperty = property
            }.onFailure {
                GlassLogger.limited("FolderMaterial", "workspace") { "Using ColorOS workspace: ${it.message}" }
            }
        }

        fun attach(folder: View): FolderDesktop? {
            val property = blurProperty ?: return null
            val host = folder.parent as? View ?: return null
            if (host.javaClass.name != "com.android.launcher3.OplusDragLayer" || !host.isHardwareAccelerated) return null
            val launcher = NativeIconAccess.call(folder, "getLauncher") ?: return null
            val workspace = NativeIconAccess.call(launcher, "getWorkspace") as? View ?: return null
            val depth = NativeIconAccess.call(launcher, "getDepthController") ?: return null
            if (!workspace.isShown || workspace.rootView !== host.rootView || workspace === host) return null
            val dock = NativeIconAccess.call(launcher, "getHotseat") as? View
            val dots = NativeIconAccess.call(workspace, "getPageIndicator") as? View
            val targets = listOfNotNull(workspace, dock, dots).distinct().filter {
                it.isShown && it !== host && it.rootView === host.rootView &&
                    (it === workspace || !isInside(it, workspace))
            }
            active[host]?.release()
            val baseline = (NativeIconAccess.call(depth, "getCurrentBlur") as? Float)
                ?.takeIf { it in 0f..1f } ?: return null
            return FolderDesktop(host, targets, depth, property, baseline).also { active[host] = it }
        }

        private fun isInside(view: View, ancestor: View): Boolean {
            var parent = view.parent
            while (parent is View) {
                if (parent === ancestor) return true
                parent = parent.parent
            }
            return false
        }
    }
}
