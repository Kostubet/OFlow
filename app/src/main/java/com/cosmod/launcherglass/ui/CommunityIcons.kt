package com.cosmod.launcherglass.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Favorites
import io.github.suqi8.coui.kmp.icon.extended.FavoritesFill

internal val COUIIcons.CommunityHeart get() = Favorites
internal val COUIIcons.CommunityHeartFill get() = FavoritesFill

// COUI uses a heart for Favorites, so draw a distinct star with the same stroke weight.
private val outlineStar by lazy { star(false) }
private val filledStar by lazy { star(true) }

internal val COUIIcons.CommunityStar get() = outlineStar
internal val COUIIcons.CommunityStarFill get() = filledStar

private fun star(filled: Boolean): ImageVector = ImageVector.Builder(
    name = if (filled) "CommunityStarFill" else "CommunityStar",
    defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f,
).apply {
    val ink = SolidColor(Color.Black)
    path(fill = if (filled) ink else null, stroke = if (filled) null else ink,
        strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
        moveTo(12f, 3.0f)
        lineTo(14.86f, 8.75f)
        lineTo(21.25f, 9.68f)
        lineTo(16.63f, 14.16f)
        lineTo(17.72f, 20.54f)
        lineTo(12f, 17.52f)
        lineTo(6.28f, 20.54f)
        lineTo(7.37f, 14.16f)
        lineTo(2.75f, 9.68f)
        lineTo(9.14f, 8.75f)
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

private val bookmark by lazy {
    ImageVector.Builder("CommunityBookmark", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
            strokeLineJoin = StrokeJoin.Round, strokeLineCap = StrokeCap.Round) {
            moveTo(7f, 4f)
            lineTo(17f, 4f)
            quadTo(18.5f, 4f, 18.5f, 5.5f)
            lineTo(18.5f, 20f)
            lineTo(12f, 16f)
            lineTo(5.5f, 20f)
            lineTo(5.5f, 5.5f)
            quadTo(5.5f, 4f, 7f, 4f)
            close()
        }
    }.build()
}

private val pencil by lazy {
    ImageVector.Builder("CommunityPencil", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
            strokeLineJoin = StrokeJoin.Round, strokeLineCap = StrokeCap.Round) {
            moveTo(4f, 20f)
            lineTo(5.2f, 14.7f)
            lineTo(15.7f, 4.2f)
            quadTo(16.8f, 3.1f, 17.9f, 4.2f)
            lineTo(19.8f, 6.1f)
            quadTo(20.9f, 7.2f, 19.8f, 8.3f)
            lineTo(9.3f, 18.8f)
            close()
            moveTo(14.2f, 5.7f)
            lineTo(18.3f, 9.8f)
        }
    }.build()
}

internal val COUIIcons.CommunityBookmark get() = bookmark
internal val COUIIcons.CommunityPencil get() = pencil
