package com.cosmod.launcherglass.xposed

import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import androidx.annotation.RequiresApi
import com.cosmod.launcherglass.ui.SettingsProvider
import com.cosmod.launcherglass.ui.SoftGlassSettings
import com.cosmod.launcherglass.ui.SoftGlassSettings.Parameter as P
import com.cosmod.launcherglass.ui.SoftGlassSettings.Profile
import com.cosmod.launcherglass.ui.SoftGlassSettings.Surface
import com.cosmod.launcherglass.util.GlassLogger
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap

/** Adapts the vendor's existing backdrop programs within the requested surfaces. */
internal object SoftGlassNative {
    private var systemUi: Session? = null
    private var attemptedSystemUi = false
    private val liveActivityLoaders = WeakHashMap<ClassLoader, Boolean>()
    private val main = Handler(Looper.getMainLooper())

    fun liveActivityLoader(loader: ClassLoader?) {
        if (Build.VERSION.SDK_INT < 37 || loader == null) return
        if (Looper.myLooper() != main.looper) {
            main.post { liveActivityLoader(loader) }
            return
        }
        if (liveActivityLoaders.put(loader, true) != null) return
        systemUi?.let { session ->
            runCatching { session.installMaterial(loader) }.onFailure { error ->
                GlassLogger.limited("SoftGlass", "activities") { "Native activity adapter unavailable: ${error.javaClass.simpleName}" }
            }
        }
    }

    fun prepareSystemUi(context: Context, loader: ClassLoader) {
        if (Build.VERSION.SDK_INT < SoftGlassSettings.CONTROL_MIN_SDK || attemptedSystemUi) return
        attemptedSystemUi = true
        systemUi = create(context, loader, false)
        systemUi?.let { session ->
            liveActivityLoaders.keys.toList().forEach { activityLoader ->
                runCatching { session.installMaterial(activityLoader) }
            }
        }
    }

    fun updateSystemUi(prefs: Bundle) {
        if (Build.VERSION.SDK_INT < SoftGlassSettings.CONTROL_MIN_SDK) return
        val session = systemUi ?: return
        if (Build.VERSION.SDK_INT < 37) {
            val control = SoftGlassSettings.read(prefs, Surface.CONTROL)
            session.update(if (control == null) emptyMap() else mapOf(Surface.CONTROL to control), followVolume = false)
            return
        }
        session.update(readProfiles(prefs, false), bundleAllowsVolume(prefs))
    }

    private fun bundleAllowsVolume(prefs: Bundle) =
        prefs.getBoolean(com.cosmod.launcherglass.ui.FeatureSections.key("VOLUME"), true) &&
            !prefs.getBoolean("volume_glass_enabled")

    fun replacesVolume(): Boolean = Build.VERSION.SDK_INT >= 33 && systemUi?.let {
        Surface.CONTROL in it.profiles && it.panelTargets.supportsVolume && it.followControlForVolume
    } == true

    fun diagnostics(): String {
        if (Build.VERSION.SDK_INT >= 33) systemUi?.let { return it.diagnostics() }
        return "Soft Glass: inactive"
    }

    fun replaces(surface: Surface): Boolean = Build.VERSION.SDK_INT >= 33 && systemUi?.profiles?.containsKey(surface) == true
    fun lockedActivityProfile(): Profile? = if (Build.VERSION.SDK_INT >= 33) systemUi?.let { session ->
        session.profiles[Surface.LOCK]?.takeIf { session.locked() }
    } else null

    @RequiresApi(33)
    fun activityUniforms(plate: SoftGlassShader.Plate, view: View): Boolean =
        systemUi?.activityUniforms(plate, view) == true

    fun installSidebar(loader: ClassLoader) {
        if (Build.VERSION.SDK_INT < 37) return
        XposedHelpers.findAndHookMethod(Application::class.java, "attach", Context::class.java, object : XC_MethodHook() {
            private var bound = false

            override fun afterHookedMethod(param: MethodHookParam) {
                val app = param.thisObject as Application
                if (bound || app.packageName != SoftGlassSettings.SIDEBAR_PACKAGE) return
                bound = true
                var session: Session? = null
                val uri = SettingsProvider.CONTENT_URI
                val observer = HostSettingsReload(Handler(Looper.getMainLooper()), read = {
                    app.contentResolver.call(uri, SettingsProvider.METHOD_GET_ALL, null, null)
                        ?.let { readProfiles(it, true) }
                }, apply = { profiles ->
                    if (session == null && profiles.isNotEmpty()) session = create(app, loader, true)
                    session?.update(profiles)
                })
                runCatching {
                    val sidebarProcess = Application.getProcessName()
                    com.cosmod.launcherglass.util.HostControl.install(app, "sidebar", details = {
                        "process=$sidebarProcess, material=${session != null}"
                    })
                    app.contentResolver.registerContentObserver(uri, false, observer)
                    observer.reloadImmediately()
                }.onFailure { GlassLogger.e("SoftGlass", "Sidebar preferences unavailable", it) }
            }
        })
    }

    private fun readProfiles(prefs: Bundle, sidebar: Boolean) = Surface.entries
        .filter { (it == Surface.SIDEBAR) == sidebar }
        .mapNotNull { surface -> SoftGlassSettings.read(prefs, surface)?.let { surface to it } }.toMap()

    @RequiresApi(33)
    private fun create(context: Context, loader: ClassLoader, sidebar: Boolean): Session? = runCatching {
        Session(context, sidebar).also { it.install(loader) }
    }.onFailure { GlassLogger.e("SoftGlass", "Native material unavailable in ${context.packageName}", it) }.getOrNull()

    @RequiresApi(33)
    private class Session(private val context: Context, private val sidebar: Boolean) {
        @Volatile var profiles: Map<Surface, Profile> = emptyMap()
            private set
        private val componentResolver = ShadeComponentResolver()
        private var controlTileProfile: Profile? = null
        var followControlForVolume = true
            private set
        private val lock = Any()
        private class ShaderState(var applied: Applied?) {
            var everApplied = applied != null
            var nodesVerifiedState: Applied? = null
        }
        private val shaders = WeakHashMap<RuntimeShader, ShaderState>()
        private val effects = WeakHashMap<RenderEffect, EffectState>()
        private val nodes = WeakHashMap<RenderNode, Binding>()
        private val drawables = WeakHashMap<Drawable, Applied>()
        private val discovered = WeakHashMap<Drawable, WeakReference<View>?>()
        private val rebound = WeakHashMap<RuntimeShader, Pair<Applied?, WeakReference<RenderEffect>>>()
        private val pendingNodes = ThreadLocal.withInitial { ArrayList<RenderNode>(4) }
        private val rebindNodes = ThreadLocal.withInitial { ArrayList<RenderNode>(4) }
        private val rebindTargets = ThreadLocal.withInitial { ArrayList<Binding>(4) }
        private val sliderMaterial = if (sidebar) null else SoftGlassSliderMaterial(context)
        private val legacyControl = !sidebar && Build.VERSION.SDK_INT < 37
        val panelTargets = SoftGlassPanelTargets(
            active = { kind ->
                val profile = profiles[panelSurface(kind)]
                profile != null && (legacyControl || !profile.releaseGlass ||
                    (kind != SoftGlassPanelTargets.Kind.CONTROL_TILE && kind != SoftGlassPanelTargets.Kind.NOTIFICATION))
            },
            notificationHost = { owner(it) == Surface.SHADE },
            selectedEnabled = { profiles[Surface.CONTROL]?.let { !it.releaseGlass && it.material.hasLens } == true },
            drawStandaloneTiles = {
                profiles[Surface.CONTROL]?.let {
                    legacyControl || !it.releaseGlass && (it.material.hasLens || it.tileBlurRadius >= 0)
                } == true
            },
            drawSelected = selected@{ canvas, drawable, target, color, selection, filter, underlay ->
                if (Looper.myLooper() != main.looper) return@selected false
                val view = target.view.get() ?: return@selected false
                val state = state(view, target) ?: return@selected false
                sliderMaterial?.draw(canvas, drawable, view, state.profile, target, state.dark, state.x, state.y,
                    color, selection, filter, underlay) == true
            },
        ) { canvas, drawable, target ->
            if (Looper.myLooper() != Looper.getMainLooper()) return@SoftGlassPanelTargets
            val view = target.view.get() ?: host(drawable) ?: return@SoftGlassPanelTargets
            val state = state(view, target) ?: return@SoftGlassPanelTargets
            if (target.kind == SoftGlassPanelTargets.Kind.NOTIFICATION && state.surface != Surface.SHADE) {
                return@SoftGlassPanelTargets
            }
            sliderMaterial?.draw(canvas, drawable, view, state.profile, target, state.dark, state.x, state.y)
        }
        private val sources = LruCache<String, String>(16)
        private val materialBuilders = hashSetOf<Method>()
        private val materialDraws = hashSetOf<Method>()
        private val keyguard = context.getSystemService(KeyguardManager::class.java)
        private val checking = ThreadLocal<Boolean>()
        private val rendered = mutableSetOf<Float>()
        private val main = Handler(Looper.getMainLooper())
        private val legacyActivities = WeakHashMap<View, Unit>()
        private val ownerRoles = WeakHashMap<Class<*>, OwnerRole>()
        private val isHeadsUpMethods = WeakHashMap<Class<*>, Method?>()
        private enum class OwnerRole { SKIP, ACTIVITY, LOCK_MEDIA, ROW, ROW_BACKGROUND, CONTROL, SHADE, PARENT }
        private var tiltX = 0f
        private var tiltY = 0f
        private val tilt = SoftGlassTilt(main, { context }, ::hasVisibleTilt) { x, y ->
            tiltX = x
            tiltY = y
            for ((drawable, state) in drawables) {
                if (tracksTilt(state) && drawable.isVisible &&
                    host(drawable)?.let { it.isShown && it.windowVisibility == View.VISIBLE } == true) drawable.invalidateSelf()
            }
            for (view in legacyActivities.keys) if (view.isShown && view.windowVisibility == View.VISIBLE) {
                view.postInvalidateOnAnimation()
            }
        }

        private data class EffectState(val shader: RuntimeShader, val state: Applied?)
        private data class Binding(val effect: EffectState, val setter: Method, val mode: Int?)
        private data class Applied(val surface: Surface, val profile: Profile, val dark: Boolean,
            val density: Float, val width: Int, val height: Int, val x: Float, val y: Float, val role: Float,
            val nativeTile: Boolean = false)
        private var reportedTileBlur: Int? = null
        private val appliedByRole = arrayOfNulls<Applied>(16)

        fun update(values: Map<Surface, Profile>, followVolume: Boolean = followControlForVolume) {
            val previous = profiles
            val volumeChanged = followControlForVolume != followVolume
            if (previous == values && !volumeChanged) return
            appliedByRole.fill(null)
            profiles = values
            controlTileProfile = values[Surface.CONTROL]?.forControlTile()
            followControlForVolume = followVolume
            val captureTargetsChanged = (previous[Surface.CONTROL]?.releaseGlass != values[Surface.CONTROL]?.releaseGlass) ||
                (previous[Surface.SHADE]?.releaseGlass != values[Surface.SHADE]?.releaseGlass)
            if (Surface.LOCK !in values) legacyActivities.clear()
            if ((Surface.CONTROL in previous && Surface.CONTROL !in values) ||
                (Surface.SHADE in previous && Surface.SHADE !in values) || volumeChanged || captureTargetsChanged
            ) sliderMaterial?.clear()
            val volumeTilt = followVolume && values[Surface.CONTROL]?.let { tracksTilt(it, release = false) } == true
            if (!volumeTilt && values.values.none(::tracksTilt)) tilt.stop()
            panelTargets.invalidateChanged { kind ->
                val surface = panelSurface(kind)
                previous[surface] != values[surface] || (surface == Surface.CONTROL && volumeChanged)
            }
            for ((drawable, view) in discovered) {
                val surface = drawables[drawable]?.surface
                if (surface == null || previous[surface] != values[surface] ||
                    (surface == Surface.CONTROL && volumeChanged)
                ) {
                    drawable.invalidateSelf()
                    // Some native plates are nested inside stock wrappers without a callback.
                    if (drawable.callback == null) view?.get()?.invalidate()
                }
            }
        }

        fun diagnostics(): String =
            "Soft Glass: profiles=${profiles.keys}, discovered=${discovered.size}, surfaces=${rendered.size}, slider=${sliderMaterial?.diagnostics()}"

        private fun panelSurface(kind: SoftGlassPanelTargets.Kind): Surface =
            if (kind == SoftGlassPanelTargets.Kind.NOTIFICATION) Surface.SHADE else Surface.CONTROL

        private fun tracksTilt(profile: Profile, release: Boolean = profile.releaseGlass): Boolean {
            if (!profile.tilt || profile[P.RESPONSE] <= 0f) return false
            if (release) return profile[P.SHINE] > 0f && profile[P.WIDTH] > 0f
            return profile.material.hasLens && (profile.optics?.edgeLight?.let { it > 0 } ?:
                (profile[P.SHINE] > 0f &&
                    (profile.material != SoftGlassSettings.Material.SOFT_LIGHT || profile[P.WIDTH] > 0f)))
        }

        private fun tracksTilt(state: Applied) = profiles[state.surface]?.let {
            tracksTilt(it, it.usesReleaseGlass(state.role))
        } == true

        fun activityUniforms(plate: SoftGlassShader.Plate, view: View): Boolean {
            val profile = profiles[Surface.LOCK] ?: return false
            val dark = view.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            val moves = tracksTilt(profile)
            plate.apply(profile, Surface.LOCK.shaderRole, dark, view.resources.displayMetrics,
                if (moves) tiltX else 0f, if (moves) tiltY else 0f)
            if (moves) {
                legacyActivities[view] = Unit
                tilt.request()
            } else legacyActivities.remove(view)
            return true
        }

        private fun hasVisibleTilt() = (profiles[Surface.LOCK]?.let(::tracksTilt) == true &&
            legacyActivities.isNotEmpty() && locked() &&
            legacyActivities.keys.any { it.isShown && it.windowVisibility == View.VISIBLE }) || drawables.any { (drawable, state) ->
            tracksTilt(state) && drawable.isVisible &&
                host(drawable)?.let { it.isShown && it.windowVisibility == View.VISIBLE } == true
        } || sliderMaterial?.hasVisibleTilt { kind ->
            profiles[panelSurface(kind)]?.let { tracksTilt(it, it.usesReleaseGlass(kind.role)) } == true
        } == true

        private fun host(drawable: Drawable): View? {
            var callback = drawable.callback
            repeat(10) {
                if (callback is View) return callback as View
                callback = (callback as? Drawable)?.callback ?: return null
            }
            return null
        }

        private fun state(view: View?, target: SoftGlassPanelTargets.Owner?, tile: Boolean = target?.tile == true): Applied? {
            val current = profiles
            if (current.isEmpty()) return null
            val role = target?.kind
            val surface = when {
                role == SoftGlassPanelTargets.Kind.FILL -> null
                role == SoftGlassPanelTargets.Kind.NOTIFICATION -> view?.let(::owner)
                (role == SoftGlassPanelTargets.Kind.VOLUME_PANEL ||
                    role == SoftGlassPanelTargets.Kind.VOLUME_MORE) && !followControlForVolume -> null
                role != null -> Surface.CONTROL
                sidebar -> Surface.SIDEBAR
                view != null -> owner(view)
                else -> null
            }
            surface ?: return null
            val base = (if (surface == Surface.CONTROL && tile) controlTileProfile else current[surface]) ?: return null
            val profile = if (base.components.isEmpty()) base else {
                val component = componentResolver.resolve(view ?: target?.view?.get(), surface == Surface.SHADE, tile)
                base.forComponent(component) ?: return null
            }
            val resources = view?.resources ?: context.resources
            val metrics = resources.displayMetrics
            val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            val shaderRole = if (role == SoftGlassPanelTargets.Kind.NOTIFICATION) surface.shaderRole
                else role?.role ?: surface.shaderRole
            val moves = tracksTilt(profile, profile.usesReleaseGlass(shaderRole))
            if (moves) tilt.request()
            val x = if (moves) tiltX else 0f
            val y = if (moves) tiltY else 0f
            val nativeTile = surface == Surface.CONTROL && tile
            val slot = shaderRole.toInt().coerceIn(appliedByRole.indices)
            val last = appliedByRole[slot]
            if (last != null && last.profile === profile && last.surface == surface && last.role == shaderRole &&
                last.nativeTile == nativeTile && last.dark == dark && last.x == x && last.y == y &&
                last.density == metrics.density && last.width == metrics.widthPixels && last.height == metrics.heightPixels
            ) return last
            return Applied(surface, profile, dark, metrics.density, metrics.widthPixels, metrics.heightPixels,
                x, y, shaderRole, nativeTile).also { appliedByRole[slot] = it }
        }

        private fun owner(view: View): Surface? {
            if (sidebar) return Surface.SIDEBAR
            val onLockscreen = locked()
            var current: View? = view
            repeat(12) {
                val child = current ?: return null
                when (val role = ownerRoles.getOrPut(child.javaClass) { classifyOwner(child.javaClass) }) {
                    OwnerRole.SKIP -> return null
                    OwnerRole.ACTIVITY -> return Surface.LOCK.takeIf { onLockscreen }
                    OwnerRole.LOCK_MEDIA -> if (onLockscreen) return Surface.LOCK
                    OwnerRole.ROW, OwnerRole.ROW_BACKGROUND -> {
                        val row = if (role == OwnerRole.ROW) child else child.parent
                        if (row != null) {
                            val method = isHeadsUpMethods[row.javaClass] ?: runCatching {
                                row.javaClass.getMethod("isHeadsUp").apply { isAccessible = true }
                            }.getOrNull().also { if (!isHeadsUpMethods.containsKey(row.javaClass)) isHeadsUpMethods[row.javaClass] = it }
                            if (method != null && runCatching { method.invoke(row) == true }.getOrDefault(false)) return null
                        }
                        return if (onLockscreen) Surface.LOCK else Surface.SHADE
                    }
                    OwnerRole.CONTROL -> return Surface.CONTROL
                    OwnerRole.SHADE -> if (!onLockscreen) return Surface.SHADE
                    OwnerRole.PARENT -> Unit
                }
                current = child.parent as? View
            }
            return null
        }

        private fun classifyOwner(type: Class<*>): OwnerRole {
            val name = type.name.lowercase(java.util.Locale.ROOT)
            return when {
                "headsuppinned" in name || ".volume." in name ||
                    ("seedling" in name && ".capsule." in name) -> OwnerRole.SKIP
                "seedling" in name && ".card." in name -> OwnerRole.ACTIVITY
                "keyguardmedia" in name || "lockscreenmedia" in name -> OwnerRole.LOCK_MEDIA
                name.endsWith("expandablenotificationrow") -> OwnerRole.ROW
                name.endsWith("notificationbackgroundview") -> OwnerRole.ROW_BACKGROUND
                ".qs." in name || "controlcenter" in name || "quicksettings" in name -> OwnerRole.CONTROL
                "dismissview" in name || "notificationstackscrolllayout" in name -> OwnerRole.SHADE
                else -> OwnerRole.PARENT
            }
        }

        private var sampledLock = false
        private var lockSampleAt = -500L
        fun locked(): Boolean {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lockSampleAt >= 200L) {
                sampledLock = keyguard?.isKeyguardLocked == true
                lockSampleAt = now
            }
            return sampledLock
        }

        fun install(loader: ClassLoader) {
            if (legacyControl) {
                panelTargets.install(loader, legacyControl = true)
                return
            }
            installMaterial(loader)
            XposedBridge.hookMethod(RuntimeShader::class.java.getDeclaredConstructor(String::class.java), object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!param.hasThrowable() && checking.get() != true)
                        track(param.thisObject, param.args[0])
                }
            })
            runCatching { loader.loadClass("com.oplus.graphics.OplusRuntimeShader") }.getOrNull()?.declaredMethods
                ?.filter { it.name == "createRuntimeShader" && it.parameterTypes.firstOrNull() == String::class.java &&
                    it.returnType == RuntimeShader::class.java }
                ?.forEach { method -> XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) { track(param.result, param.args[0]) }
                }) }
            installBindings()
            if (!sidebar) runCatching { panelTargets.install(loader) }.onFailure { error ->
                GlassLogger.e("SoftGlass", "Some slider contracts are unavailable", error)
            }
        }

        fun installMaterial(loader: ClassLoader) {
            val builder = listOf("com.oplus.posteffect.agsl.BlurDrawableShaderBaseStringKt", "com.oplus.posteffect.agsl.a")
                .firstNotNullOfOrNull { name ->
                    runCatching { loader.loadClass(name) }.getOrNull()?.declaredMethods?.singleOrNull {
                        val types = it.parameterTypes
                        Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE && types.size == 6 &&
                            types[0] == StringBuilder::class.java && types[1] == Integer.TYPE && types[2] == Integer.TYPE &&
                            types[4] == java.lang.Boolean.TYPE && types[5] == List::class.java &&
                            (name.endsWith("Kt") || types[3].name == "com.oplus.posteffect.params.CornerType")
                    }
                } ?: error("ColorOS post-effect shader builder missing")
            val drawable = loader.loadClass("com.oplus.posteffect.drawable.BaseDrawable")
            val shaderOwner = drawable.declaredFields.single { it.type.name == "com.oplus.posteffect.agsl.DrawableShader" }
                .apply { isAccessible = true }
            val program = shaderOwner.type.declaredFields.single { it.type == RuntimeShader::class.java }.apply { isAccessible = true }
            val nodeFields = drawable.declaredFields.filter { it.type == RenderNode::class.java }.onEach { it.isAccessible = true }
            val draw = drawable.getDeclaredMethod("draw", Canvas::class.java)
            val nativeWindowView = drawable.declaredMethods.singleOrNull {
                it.name == "getWindowOwnerView" && it.parameterCount == 0 && View::class.java.isAssignableFrom(it.returnType)
            }?.apply { isAccessible = true }

            if (materialBuilders.add(builder)) XposedBridge.hookMethod(builder, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (param.hasThrowable() || (sidebar && profiles.isEmpty())) return
                    val buffer = param.args[0] as StringBuilder
                    val source = buffer.toString()
                    val modified = synchronized(sources) {
                        sources.get(source) ?: validate(source).also { sources.put(source, it) }
                    }
                    if (modified.isNotEmpty()) {
                        buffer.setLength(0)
                        buffer.append(modified)
                    }
                }
            })
            if (materialDraws.add(draw)) XposedBridge.hookMethod(draw, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (Looper.myLooper() != main.looper || !(param.args[0] as Canvas).isHardwareAccelerated) return
                    val plate = param.thisObject as Drawable
                    runCatching {
                        val target = if (sidebar || profiles.isEmpty()) null else panelTargets.owner(plate)
                        val view = target?.view?.get() ?: host(plate) ?: nativeWindowView?.invoke(plate) as? View
                        if (view != null && discovered[plate]?.get() !== view) discovered[plate] = WeakReference(view)
                        if (profiles.isEmpty() && plate !in drawables) return
                        val native = shaderOwner.get(plate) ?: return
                        val shader = program.get(native) as? RuntimeShader ?: return
                        val tracked = synchronized(lock) { shaders[shader] } ?: return
                        val tile = Surface.CONTROL in profiles &&
                            (target?.tile == true || (target == null || target.kind == SoftGlassPanelTargets.Kind.CONTROL_TILE) &&
                                panelTargets.isTile(plate, view))
                        val state = if (profiles.isEmpty()) null else state(view, target, tile)
                        if (state == null && !tracked.everApplied) return
                        val stateChanged = tracked.applied != state
                        if (stateChanged) {
                            apply(shader, state)
                            tracked.nodesVerifiedState = null
                        }
                        if (stateChanged || tracked.nodesVerifiedState != state || !tracked.everApplied) {
                            val scratchNodes = pendingNodes.get()!!
                            scratchNodes.clear()
                            for (field in nodeFields) {
                                val node = field.get(plate) as? RenderNode ?: continue
                                scratchNodes.add(node)
                            }
                            val outNodes = rebindNodes.get()!!
                            val outBindings = rebindTargets.get()!!
                            outNodes.clear()
                            outBindings.clear()
                            synchronized(lock) {
                                if (stateChanged) {
                                    tracked.applied = state
                                    tracked.everApplied = true
                                }
                                for (i in 0 until scratchNodes.size) {
                                    val node = scratchNodes[i]
                                    val binding = nodes[node]
                                    if (binding?.effect?.shader === shader && binding.effect.state != state) {
                                        outNodes.add(node)
                                        outBindings.add(binding)
                                    }
                                }
                                tracked.nodesVerifiedState = state
                            }
                            for (i in 0 until outNodes.size) {
                                rebind(outNodes[i], outBindings[i], state)
                            }
                            scratchNodes.clear()
                            outNodes.clear()
                            outBindings.clear()
                        }
                        if (state == null) drawables.remove(plate)
                        else {
                            drawables[plate] = state
                            target?.let(panelTargets::nativeDrawn)
                            if (rendered.add(state.role))
                                GlassLogger.i("SoftGlass", "Native material applied: ${state.surface} role=${state.role}")
                            if (state.nativeTile && state.profile.optics?.radius != reportedTileBlur) {
                                reportedTileBlur = state.profile.optics?.radius
                                GlassLogger.i("SoftGlass", "Control tile optical blur: ${reportedTileBlur}dp")
                            }
                        }
                    }.onFailure { error ->
                        GlassLogger.limited("SoftGlass", "draw") { "Native material retained: ${error.javaClass.simpleName}" }
                    }
                }
            })
        }

        private fun validate(source: String): String {
            val modified = SoftGlassShader.extend(source) ?: return ""
            checking.set(true)
            return try {
                RuntimeShader(modified)
                modified
            } catch (error: RuntimeException) {
                GlassLogger.limited("SoftGlass", "shader") { "Unsupported post-effect shader: ${error.message}" }
                ""
            } finally {
                checking.remove()
            }
        }

        private fun track(value: Any?, source: Any?) {
            if (value !is RuntimeShader || source !is String || !SoftGlassShader.owns(source)) return
            synchronized(lock) {
                if (shaders.containsKey(value)) return
                val target = panelTargets.current()
                val applied = if (Looper.myLooper() == main.looper && (sidebar || target != null)) {
                    state(target?.view?.get(), target)?.also { apply(value, it) }
                } else null
                shaders[value] = ShaderState(applied)
            }
        }

        private fun installBindings() {
            val factory = RenderEffect::class.java.getMethod("createRuntimeShaderEffect", RuntimeShader::class.java, String::class.java)
            XposedBridge.hookMethod(factory, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val effect = param.result as? RenderEffect ?: return
                    if (param.args[1] != SoftGlassShader.INPUT) return
                    val shader = param.args[0] as RuntimeShader
                    synchronized(lock) {
                        shaders[shader]?.let { effects[effect] = EffectState(shader, it.applied) }
                    }
                }
            })
            RenderNode::class.java.declaredMethods.filter {
                it.name == "setBackdropRenderEffect" && it.parameterTypes.firstOrNull() == RenderEffect::class.java &&
                    (it.parameterCount == 1 || it.parameterTypes.contentEquals(arrayOf(RenderEffect::class.java, Integer.TYPE)))
            }.forEach { setter ->
                setter.isAccessible = true
                XposedBridge.hookMethod(setter, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (param.hasThrowable()) return
                        val node = param.thisObject as RenderNode
                        synchronized(lock) {
                            val effect = (param.args[0] as? RenderEffect)?.let(effects::get)
                            if (effect == null) nodes.remove(node)
                            else {
                                nodes[node] = Binding(effect, setter, param.args.getOrNull(1) as? Int)
                                shaders[effect.shader]?.nodesVerifiedState = null
                            }
                        }
                    }
                })
            }
        }

        private fun rebind(node: RenderNode, binding: Binding, state: Applied?) {
            val shader = binding.effect.shader
            val cached = rebound[shader]
            val effect = cached?.takeIf { it.first == state }?.second?.get()
                ?: RenderEffect.createRuntimeShaderEffect(shader, SoftGlassShader.INPUT).also {
                    rebound[shader] = state to WeakReference(it)
                }
            if (binding.mode == null) binding.setter.invoke(node, effect) else binding.setter.invoke(node, effect, binding.mode)
        }

        private fun apply(shader: RuntimeShader, state: Applied?) {
            if (state == null) {
                shader.setFloatUniform(SoftGlassShader.UNIFORM, 0f, 0f, 0f)
                return
            }
            SoftGlassShader.applyProfile(shader, state.profile, state.role, state.dark, state.density,
                state.width.toFloat(), state.height.toFloat(), state.x, state.y, nativeTile = state.nativeTile)
        }
    }
}
