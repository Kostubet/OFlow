package com.cosmod.launcherglass.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.icon.COUIIcons

// COUI 2.1 ships both star states but has no heart or notification bell in the icon set.
private val heartOutline by lazy { heart(false) }
private val heartSolid by lazy { heart(true) }

internal val COUIIcons.CommunityHeart get() = heartOutline
internal val COUIIcons.CommunityHeartFill get() = heartSolid

private fun heart(filled: Boolean): ImageVector = ImageVector.Builder(
    name = if (filled) "CommunityHeartFill" else "CommunityHeart",
    defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    val ink = SolidColor(Color.Black)
    path(fill = if (filled) ink else null, stroke = if (filled) null else ink,
        strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
        moveTo(12f, 20.25f)
        curveTo(11.62f, 20.25f, 11.32f, 20.12f, 11.02f, 19.86f)
        curveTo(5.58f, 15.10f, 2.75f, 12.30f, 2.75f, 8.67f)
        curveTo(2.75f, 5.84f, 4.86f, 3.9f, 7.49f, 3.9f)
        curveTo(9.42f, 3.9f, 11.08f, 4.98f, 12f, 6.37f)
        curveTo(12.92f, 4.98f, 14.58f, 3.9f, 16.51f, 3.9f)
        curveTo(19.14f, 3.9f, 21.25f, 5.84f, 21.25f, 8.67f)
        curveTo(21.25f, 12.3f, 18.42f, 15.10f, 12.98f, 19.86f)
        curveTo(12.68f, 20.12f, 12.38f, 20.25f, 12f, 20.25f)
        close()
    }
}.build()

private val bell by lazy {
    ImageVector.Builder(name = "CommunityBell", defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 24f, viewportHeight = 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
            strokeLineJoin = StrokeJoin.Round, strokeLineCap = StrokeCap.Round) {
            moveTo(5f, 17.5f)
            lineTo(19f, 17.5f)
            curveTo(19.85f, 17.5f, 20.14f, 16.61f, 19.57f, 16.03f)
            curveTo(18.14f, 14.56f, 17.82f, 13.46f, 17.82f, 9.56f)
            curveTo(17.82f, 6.19f, 15.28f, 3.75f, 12f, 3.75f)
            curveTo(8.72f, 3.75f, 6.18f, 6.19f, 6.18f, 9.56f)
            curveTo(6.18f, 13.46f, 5.86f, 14.56f, 4.43f, 16.03f)
            curveTo(3.86f, 16.61f, 4.15f, 17.5f, 5f, 17.5f)
            close()
            moveTo(10f, 20.2f)
            curveTo(10.49f, 20.78f, 11.15f, 21.05f, 12f, 21.05f)
            curveTo(12.85f, 21.05f, 13.51f, 20.78f, 14f, 20.2f)
        }
    }.build()
}

internal val COUIIcons.CommunityBell get() = bell
