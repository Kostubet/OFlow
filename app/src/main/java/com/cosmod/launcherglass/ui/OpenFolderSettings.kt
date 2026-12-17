package com.cosmod.launcherglass.ui

internal object OpenFolderSettings {
    const val WORKSPACE_BLUR = "folder_workspace_blur"
    const val CENTERED = "folder_centered_presentation"
    const val MATERIAL = "open_folder_material"
    const val INHERIT = 0
    const val STOCK = 1
    const val CUSTOM = 2
    const val PREFIX = "open_folder_glass"
    const val STYLE = "${PREFIX}_style"
    const val BLUR = "${PREFIX}_blur"
    const val OPACITY = "${PREFIX}_opacity"
    const val WIDTH = "${PREFIX}_width"
    const val DISTORTION = "${PREFIX}_distortion"
    const val DISPERSION = "${PREFIX}_dispersion"

    val integers = mapOf(WORKSPACE_BLUR to 100, MATERIAL to INHERIT, STYLE to 1, BLUR to 18, OPACITY to 20,
        WIDTH to 42, DISTORTION to 90, DISPERSION to 0)
    val maximums = mapOf(WORKSPACE_BLUR to 100, MATERIAL to CUSTOM, STYLE to 1, BLUR to 60, DISTORTION to 300)
}
