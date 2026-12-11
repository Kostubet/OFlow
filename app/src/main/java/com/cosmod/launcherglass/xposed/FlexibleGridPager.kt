package com.cosmod.launcherglass.xposed

import android.graphics.PointF
import android.graphics.Rect
import android.view.View
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.WeakHashMap
import kotlin.math.abs

/** Connects the native page indicator to the personal pager and its landscape companion. */
internal object FlexibleGridPager {
    fun install(host: FlexibleGrid.Host) {
        val int = Int::class.javaPrimitiveType!!
        val float = Float::class.javaPrimitiveType!!
        val personal = host.edit("component.OplusQSPersonalComponent")
        val personalManager = personal.gridMethod("getCustomLayoutManager")
        val manager = personalManager.returnType
        val callback = manager.gridMethod("getPagerCallbackWrapper")
        val count = manager.gridMethod("getPageCount")
        val selected = manager.gridMethod("getCurrentPageIndex")
        val showPage = manager.gridMethod("smoothScrollToPage", int)
        val lower = host.edit("component.OplusQSTilesComponent")
        val lowerManager = lower.gridMethod("getCustomLayoutManager")
        val lowerAdapter = lower.gridMethod("getTileAdapter")
        val indicatorField = lower.getDeclaredField("indicatorView").apply { isAccessible = true }
        val indicatorType = indicatorField.type
        val dots = indicatorType.getMethod("setDotsCount", int)
        val position = indicatorType.getMethod("setCurrentPosition", int)
        val offset = indicatorType.getMethod("setCurrentPosition", float, int)
        val dotListener = host.type("com.coui.appcompat.indicator.COUIPageIndicator\$OnIndicatorDotClickListener")
        val setListener = indicatorType.getMethod("setOnDotClickListener", dotListener)
        val originalListener = host.type("com.coui.appcompat.indicator.COUIPageIndicator")
            .getDeclaredField("mOnDotClickListener").apply { isAccessible = true }
        val click = dotListener.gridMethod("onClick", int)
        var active = WeakReference<Any>(null)
        var wrapper = WeakReference<Any>(null)
        var indicator = WeakReference<View>(null)
        var right = WeakReference<Any>(null)
        val connected = WeakHashMap<View, Unit>()
        val requested = WeakHashMap<Any, Int>()

        fun otherPager(): Any? {
            val component = right.get() ?: return null
            return if (host.projectedRight(lowerAdapter.invoke(component)) != null) lowerManager.invoke(component) else null
        }

        fun pagers() = listOfNotNull(active.get(), otherPager())

        fun show(pager: Any, index: Int) {
            val pages = count.invoke(pager) as Int
            if (pages <= 0) return
            val target = index.coerceIn(0, pages - 1)
            if (selected.invoke(pager) != target) {
                requested[pager] = target
                showPage.invoke(pager, target)
            }
        }

        fun update() {
            val pagers = pagers()
            val pager = pagers.maxByOrNull { count.invoke(it) as Int } ?: return
            val view = indicator.get() ?: return
            val pages = count.invoke(pager) as Int
            dots.invoke(view, pages)
            if (pages > 0) position.invoke(view, selected.invoke(pager))
            (view.parent as? View)?.visibility = if (pages > 1) View.VISIBLE else View.GONE
        }
        host.hook(personalManager) { hook ->
            val pager = hook.result ?: return@hook
            if (active.get() === pager) return@hook
            active = WeakReference(pager)
            wrapper = WeakReference(callback.invoke(pager))
            update()
        }
        host.hook(lower.gridMethod("onViewAttached")) { hook ->
            right = WeakReference(hook.thisObject)
            val view = indicatorField.get(hook.thisObject) as View
            indicator = WeakReference(view)
            if (view !in connected) {
                val previous = originalListener.get(view)
                val listener = Proxy.newProxyInstance(dotListener.classLoader, arrayOf(dotListener)) { proxy, method, args ->
                    when (method.name) {
                        "onClick" -> {
                            val participants = pagers()
                            if (participants.isNotEmpty()) {
                                val index = args!![0] as Int
                                position.invoke(view, index)
                                participants.forEach { show(it, index) }
                            }
                            else if (previous != null) click.invoke(previous, args!![0])
                            null
                        }
                        "toString" -> "CPI personal pager indicator"
                        "hashCode" -> System.identityHashCode(proxy)
                        "equals" -> proxy === args?.get(0)
                        else -> null
                    }
                }
                setListener.invoke(view, listener)
                connected[view] = Unit
            }
            update()
        }
        val callbacks = callback.returnType
        host.hook(callbacks.gridMethod("isEmpty")) { hook ->
            // This pager has no OEM listeners; our hooks still need its native scroll calculation.
            if (hook.thisObject === wrapper.get()) hook.result = false
        }
        host.hook(callbacks.gridMethod("onPageSizeChanged", int)) { hook ->
            val companion = otherPager()
            if (hook.thisObject === wrapper.get() || companion != null && hook.thisObject === callback.invoke(companion)) update()
        }
        host.hook(callbacks.gridMethod("onPageSelected", int)) { hook ->
            val companion = otherPager()
            val personalPager = active.get()
            val fromPersonal = hook.thisObject === wrapper.get()
            val source = if (fromPersonal) personalPager else companion?.takeIf { hook.thisObject === callback.invoke(it) }
            if (source == null) return@hook
            val page = hook.args[0] as Int
            if (requested.remove(source) == page) return@hook
            indicator.get()?.let { position.invoke(it, page) }
            (if (fromPersonal) companion else personalPager)?.let { show(it, page) }
        }
        host.hook(callbacks.gridMethod("onPageScrolled", int, float, int)) { hook ->
            val companion = otherPager()
            val source = if (hook.thisObject === wrapper.get()) active.get()
                else companion?.takeIf { hook.thisObject === callback.invoke(it) }
            if (source != null && source !in requested) {
                indicator.get()?.let { offset.invoke(it, hook.args[1], hook.args[0]) }
            }
        }
        val oldCallbacks = host.edit("component.OplusQSTilesComponent\$addPagerCallback\$1")
        val owner = oldCallbacks.getDeclaredField("this\$0").apply { isAccessible = true }
        for (name in listOf("onPageSizeChanged", "onPageSelected")) {
            host.hook(oldCallbacks.gridMethod(name, int), before = true) { hook ->
                if (active.get() == null || indicatorField.get(owner.get(hook.thisObject)) !== indicator.get()) return@hook
                hook.result = null
            }
        }
        host.hook(oldCallbacks.gridMethod("onPageScrolled", int, float, int), before = true) { hook ->
            if (active.get() != null && indicatorField.get(owner.get(hook.thisObject)) === indicator.get()) hook.result = null
        }
        installGestureRouting(host, manager, { active.get() }, ::otherPager)
    }

    private fun installGestureRouting(host: FlexibleGrid.Host, manager: Class<*>, activePager: () -> Any?,
        otherPager: () -> Any?) {
        val recycler = manager.gridMethod("getRecyclerView")
        val count = manager.gridMethod("getPageCount")
        val horizontal = manager.gridMethod("canScrollHorizontally")
        val layoutState = manager.getDeclaredField("layoutState").apply { isAccessible = true }
        val scrollX = layoutState.type.gridMethod("getScrollX")
        val root = host.qs("OplusQSRootViewComponent")
        val personal = root.getDeclaredField("personalContainerView").apply { isAccessible = true }
        val rootView = root.superclass!!.getFieldInHierarchy("mView")
        val controller = host.type("com.oplus.systemui.separate.OplusPanelViewPagerController")
        val panelView = controller.superclass!!.getFieldInHierarchy("mView")
        val downExpanded = controller.getDeclaredField("downExpanded").apply { isAccessible = true }
        val qsExpanded = requireNotNull(downExpanded.type.enumConstants).single { (it as Enum<*>).name == "QS" }
        val detector = host.type("com.oplus.systemui.separate.event.OplusAxisSwipeDetector")
        val listener = detector.getDeclaredField("scrollListener").apply { isAccessible = true }
        val downPoint = detector.superclass!!.gridMethod("getDownFirstPos")
        val location = IntArray(2)
        val origin = IntArray(2)
        val visible = Rect()

        fun pageView(pager: Any): View? {
            if (horizontal.invoke(pager) != true || (count.invoke(pager) as Int) < 2) return null
            return (recycler.invoke(pager) as? View)?.takeIf { it.isShown && it.isAttachedToWindow }
        }

        fun contains(view: View, relativeTo: View, x: Float, y: Float): Boolean {
            if (!view.getLocalVisibleRect(visible)) return false
            view.getLocationInWindow(location)
            relativeTo.getLocationInWindow(origin)
            val localX = x + origin[0] - location[0]
            val localY = y + origin[1] - location[1]
            return localX >= visible.left && localX < visible.right && localY >= visible.top && localY < visible.bottom
        }

        fun hasPage(pager: Any, view: View, dx: Float) = canPage(
            scrollX.invoke(layoutState.get(pager)) as Int, ((count.invoke(pager) as Int) - 1) * view.measuredWidth, dx,
            view.layoutDirection == View.LAYOUT_DIRECTION_RTL,
        )

        host.hook(root.gridMethod("getQSPageViewArea")) { hook ->
            val pager = activePager() ?: return@hook
            val view = pageView(pager) ?: return@hook
            if (personal.get(hook.thisObject) !== view || !view.getLocalVisibleRect(visible)) return@hook
            val container = rootView.get(hook.thisObject) as View
            container.getLocationInWindow(origin)
            view.getLocationInWindow(location)
            val area = Rect(visible).apply { offset(location[0] - origin[0], location[1] - origin[1]) }
            otherPager()?.let(::pageView)?.let { rightView ->
                val rightRect = Rect()
                if (rightView.getLocalVisibleRect(rightRect)) {
                    rightView.getLocationInWindow(location)
                    rightRect.offset(location[0] - origin[0], location[1] - origin[1])
                    area.union(rightRect)
                }
            }
            hook.result = area
        }
        host.hook(detector.gridMethod("shouldScrollStartInX", PointF::class.java)) { hook ->
            if (hook.result != true) return@hook
            val panel = listener.get(hook.thisObject) ?: return@hook
            if (!controller.isInstance(panel) || downExpanded.get(panel) !== qsExpanded) return@hook
            val delta = hook.args[0] as PointF
            val start = downPoint.invoke(hook.thisObject) as PointF
            // The outer pager checks first. Leave horizontal swipes toward a tile page to the recycler.
            if (abs(delta.x) > abs(delta.y)) {
                for (pager in listOfNotNull(activePager(), otherPager())) {
                    val view = pageView(pager) ?: continue
                    if (hasPage(pager, view, delta.x) && contains(view, panelView.get(panel) as View, start.x, start.y)) {
                        hook.result = false
                        break
                    }
                }
            }
        }
    }

    internal fun canPage(scrollX: Int, lastPageOffset: Int, dx: Float, rtl: Boolean): Boolean {
        if (lastPageOffset <= 0 || dx == 0f) return false
        val offset = if (rtl) -scrollX else scrollX
        val forward = if (rtl) dx > 0f else dx < 0f
        return if (forward) offset < lastPageOffset else offset > 0
    }

    private fun Class<*>.getFieldInHierarchy(name: String): java.lang.reflect.Field {
        var type: Class<*>? = this
        while (type != null) {
            type.declaredFields.firstOrNull { it.name == name }?.let { return it.apply { isAccessible = true } }
            type = type.superclass
        }
        throw NoSuchFieldException(name)
    }
}
