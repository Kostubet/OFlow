package com.cosmod.launcherglass.xposed

import android.graphics.Matrix
import android.graphics.Rect
import com.cosmod.launcherglass.util.AppWindowDeformation
import com.cosmod.launcherglass.util.ProjectiveIconTransform

/** Apply the app's perspective around the native icon's own center. */
internal class GenieIconProjection {
    val matrix = FloatArray(16)
    fun share(window: GenieTransitionLayers.SharedProjection, crop: Rect): Boolean {
        if (crop.isEmpty) return false
        val left = crop.left.toFloat()
        val top = crop.top.toFloat()
        val width = crop.width().toFloat()
        val height = crop.height().toFloat()
        // The icon spans the same normalized shape as the app window, including
        // when they have separate native transforms and drastically different sizes.
        return window.deformation.writeCenteredMatrix(matrix, left, top, width, height, window.weight) &&
            ProjectiveIconTransform.bounded(matrix, left, top, width, height)
    }

    fun asMatrix() = Matrix().apply {
        setValues(floatArrayOf(matrix[0], matrix[1], matrix[3], matrix[4], matrix[5], matrix[7],
            matrix[12], matrix[13], matrix[15]))
    }
}
