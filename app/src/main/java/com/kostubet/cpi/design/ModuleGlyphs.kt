package com.kostubet.cpi.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** Navigation and toolbar vectors from the CPI-KBE module's drawable resources. */
internal object ModuleGlyphs {
    val filledTabs = listOf(
        glyph("ic_cpi_home", "M12,2L2,10H4V21H10V15H14V21H20V10H22L12,2Z"),
        glyph("ic_cpi_features", "M3,3H10V10H3ZM14,3H21V10H14ZM3,14H10V21H3ZM14,14H21V21H14Z"),
        glyph("ic_cpi_module", "M12,2A10,10 0,1 0,12 22A10,10 0,0 0,12 2ZM11,10H13V18H11ZM11,6H13V8H11Z"),
    )
    val outlineTabs = listOf(
        glyph("ic_cpi_home_outline", "M3,10L12,3L21,10V21H15V15H9V21H3Z", outline = true),
        glyph("ic_cpi_features_outline", "M4,4H10V10H4ZM14,4H20V10H14ZM4,14H10V20H4ZM14,14H20V20H14Z", outline = true),
        glyph("ic_cpi_module_outline", "M12,2.5A9.5,9.5 0,1 0,12 21.5A9.5,9.5 0,0 0,12 2.5M12,11V17M12,7V7.2", outline = true),
    )
    val restart = glyph("ic_restart", "M12,5V2L7,7l5,5V8c3.31,0 6,2.69 6,6s-2.69,6 -6,6 -6,-2.69 -6,-6H3c0,4.97 4.03,9 9,9s9,-4.03 9,-9 -4.03,-9 -9,-9Z")

    private fun glyph(name: String, data: String, outline: Boolean = false): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(
                pathData = PathParser().parsePathString(data).toNodes(),
                pathFillType = PathFillType.EvenOdd,
                fill = if (outline) null else SolidColor(Color.White),
                stroke = if (outline) SolidColor(Color.White) else null,
                strokeLineWidth = if (outline) 1.75f else 0f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
            .build()
}
