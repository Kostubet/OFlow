package com.cosmod.launcherglass.xposed

/** Follows the native toggle animator; dragging the panel doesn't change selection. */
internal class ControlTileFill(initiallyActive: Boolean) {
    private var selected = initiallyActive
    private var displayed = if (initiallyActive) 1f else 0f
    private var previous = displayed
    private var progress = 0f
    val toggling: Boolean get() = previous != (if (selected) 1f else 0f)
    val hasSelection: Boolean get() = selected || displayed > 0f

    fun selection(active: Boolean, toggleProgress: Float?): Float {
        val target = if (active) 1f else 0f
        if (selected != active) {
            selected = active
            previous = displayed
            progress = 0f
        }
        val next = toggleProgress ?: 1f
        if (next >= 1f || next < progress) previous = target
        progress = next
        displayed = previous + (target - previous) * next
        return displayed
    }
}
