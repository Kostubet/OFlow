// From ONextBox by MiToverG422 and contributors. SPDX-License-Identifier: GPL-3.0-only
package com.cosmod.launcherglass.ui.onextbox

import android.graphics.Path as AndroidPath
import android.graphics.RectF
import java.lang.reflect.Constructor
import java.lang.reflect.Method

private object OplusSmoothPathCache {
    @Volatile
    private var resolved = false
    private var ctor: Constructor<*>? = null
    private var rectMethod: Method? = null
    private var floatMethod: Method? = null

    private fun ensureResolved() {
        if (resolved) return
        synchronized(this) {
            if (resolved) return
            runCatching {
                val adapterClass = Class.forName("com.oplus.graphics.OplusPathAdapter")
                val c = adapterClass.getConstructor(AndroidPath::class.java, Int::class.javaPrimitiveType)
                val directionClass = AndroidPath.Direction::class.java
                val rMethod = runCatching {
                    adapterClass.getMethod(
                        "addSmoothRoundRect",
                        RectF::class.java,
                        Float::class.javaPrimitiveType,
                        Float::class.javaPrimitiveType,
                        Float::class.javaPrimitiveType,
                        directionClass,
                    )
                }.getOrNull()
                val fMethod = if (rMethod == null) {
                    adapterClass.getMethod(
                        "addSmoothRoundRect",
                        Float::class.javaPrimitiveType,
                        Float::class.javaPrimitiveType,
                        Float::class.javaPrimitiveType,
                        Float::class.javaPrimitiveType,
                        Float::class.javaPrimitiveType,
                        Float::class.javaPrimitiveType,
                        Float::class.javaPrimitiveType,
                        directionClass,
                    )
                } else null
                ctor = c
                rectMethod = rMethod
                floatMethod = fMethod
            }
            resolved = true
        }
    }

    fun add(path: AndroidPath, rect: RectF, radius: Float, weight: Float): Boolean {
        ensureResolved()
        val c = ctor ?: return false
        return runCatching {
            val adapter = c.newInstance(path, 1)
            val r = rectMethod
            if (r != null) {
                r.invoke(adapter, rect, radius, radius, weight, AndroidPath.Direction.CCW)
            } else {
                floatMethod?.invoke(
                    adapter,
                    rect.left,
                    rect.top,
                    rect.right,
                    rect.bottom,
                    radius,
                    radius,
                    weight,
                    AndroidPath.Direction.CCW,
                ) ?: return false
            }
            true
        }.getOrDefault(false)
    }
}

internal fun addOplusSmoothRoundRect(
    path: AndroidPath,
    rect: RectF,
    radius: Float,
    weight: Float = 2.5f,
): Boolean = OplusSmoothPathCache.add(path, rect, radius, weight)
