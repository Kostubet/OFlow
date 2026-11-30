package com.cosmod.launcherglass.util

import org.junit.Assert.assertEquals
import org.junit.Test

class LauncherGridIconScaleTest {
    @Test
    fun rebuildKeepsTheRequestedSizeAfterStockResetsItsTransform() {
        for (requested in listOf(.88f, 1.18f)) {
            val current = LauncherGridIconScale.baseScale(requested, requested, 1f, null) * requested
            val restored = LauncherGridIconScale.baseScale(1f, requested, 1f, null) * requested
            assertEquals(requested, current, .001f)
            assertEquals(requested, restored, .001f)
        }
    }

    @Test
    fun aNewStockAnimationScaleOverridesTheCachedScale() {
        assertEquals(.8f, LauncherGridIconScale.baseScale(1.18f, 1.18f, 1f, .8f), .001f)
    }

    @Test
    fun reorderBounceReturnsToTheIconCenterWithoutAnAbruptPivotChange() {
        assertEquals(120f, LauncherGridIconScale.reorderPivot(120f, 100f, 1f), .001f)
        assertEquals(110f, LauncherGridIconScale.reorderPivot(120f, 100f, .96f), .001f)
        assertEquals(100f, LauncherGridIconScale.reorderPivot(120f, 100f, .9f), .001f)
    }

    @Test
    fun keepsStretchedShortcutInsideBothCells() {
        assertEquals(1.03f, LauncherGridIconScale.fit(1.18f, 1f, 420, 245, 210f, 119f, 392, 177, 8f), .001f)
    }

    @Test
    fun checksBothAxesAroundTheExistingCenter() {
        assertEquals(1.05f, LauncherGridIconScale.fit(1.18f, 1f, 245, 410, 113f, 212f, 200, 280, 8f), .001f)
        assertEquals(1.18f, LauncherGridIconScale.fit(1.18f, 1f, 245, 245, 122f, 122f, 180, 180, 8f), .001f)
    }

    @Test
    fun twoCellFolderFitsTheEnlargedIconColumns() {
        val requested = 1.2f
        val horizontal = LauncherGridIconScale.gridAxis(480, 230, 115f, 180, requested, 4f)
        val vertical = LauncherGridIconScale.gridAxis(230, 230, 115f, 180, requested, 4f)
        val scale = minOf(horizontal.fit(requested, 420f), vertical.fit(requested, 180f))
        assertEquals(466f / 420f, scale, .001f)
        val normalIconLeft = 115f - 180f * requested / 2f
        val pivot = horizontal.pivot(30f, 240f, scale, 230f)
        assertEquals(normalIconLeft, pivot + (30f - pivot) * scale, .001f)
        assertEquals(1.2f, vertical.fit(requested, 180f), .001f)
    }

    @Test
    fun folderPreservesNativeSizeAndHonorsAsymmetricIconInsets() {
        val axis = LauncherGridIconScale.gridAxis(480, 230, 105f, 180, 1.1f, 4f)
        assertEquals(6f, axis.start, .001f)
        assertEquals(454f, axis.end, .001f)
        assertEquals(448f / 410f, axis.fit(1.2f, 410f), .001f)
        assertEquals(.9f, axis.fit(.9f, 410f), .001f)
        assertEquals(1f, axis.fit(1f, 410f), .001f)
    }

    @Test
    fun aTightCellUsesTheWholeAnimationToReachItsLimit() {
        val end = LauncherGridIconScale.fit(1.18f, 1f, 420, 245, 210f, 119f, 392, 177, 8f)
        assertEquals(1f, LauncherGridIconScale.interpolate(1f, end, 0f), .001f)
        assertEquals(1.015f, LauncherGridIconScale.interpolate(1f, end, .5f), .001f)
        assertEquals(end, LauncherGridIconScale.interpolate(1f, end, 1f), .001f)
    }

    @Test
    fun capsManualEnlargementButPreservesNativeAndSmallerSizes() {
        assertEquals(.92f, LauncherGridIconScale.fit(1f, .8f, 200, 200, 100f, 100f, 200, 200, 8f), .001f)
        assertEquals(1f, LauncherGridIconScale.fit(1.18f, 1f, 200, 200, 100f, 100f, 200, 200, 8f), .001f)
        assertEquals(.9f, LauncherGridIconScale.fit(.9f, 1f, 200, 200, 100f, 100f, 200, 200, 8f), .001f)
    }
}
