package com.cosmod.launcherglass.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.util.FolderPreviewKind
import com.cosmod.launcherglass.util.IconPalette
import com.cosmod.launcherglass.util.NativeWidgetPreviews
import com.cosmod.launcherglass.util.PreviewIcons
import com.cosmod.launcherglass.util.PreviewWallpaper
import com.cosmod.launcherglass.util.SurfacePreviewKind
import com.cosmod.launcherglass.util.WidgetPreviewKind
import com.kostubet.cpi.design.readDesktopIcons
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val configPreviewSurfaces = listOf(
    ConfigPreviewSurface.ICONS to R.string.community_section_icons,
    ConfigPreviewSurface.FOLDERS to R.string.community_section_folders,
    ConfigPreviewSurface.PHOTO to R.string.community_section_widgets,
    ConfigPreviewSurface.DOCK to R.string.community_section_dock,
    ConfigPreviewSurface.BANNERS to R.string.community_preview_banners,
    ConfigPreviewSurface.LIVE to R.string.community_preview_live,
    ConfigPreviewSurface.VOLUME to R.string.community_preview_volume,
    ConfigPreviewSurface.LOCKSCREEN to R.string.community_section_lockscreen,
)

private data class ConfigPreviewAssets(
    val wallpaper: Bitmap?,
    val tone: IconPalette.WallpaperTone?,
    val icons: List<PreviewIcons.Icon> = emptyList(),
    val folders: Map<FolderPreviewKind, NativePreviewScenes.Scene> = emptyMap(),
    val content: NativePreviewScenes.Scene? = null,
)

@Composable
internal fun CommunityConfigPreview(document: SettingsTransfer.Document, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val dark = COUITheme.colorScheme.isDark
    val labels = configPreviewSurfaces.map { (_, label) -> stringResource(label) }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val surface = configPreviewSurfaces[selected.coerceIn(configPreviewSurfaces.indices)].first
    val settings = remember(document) {
        Bundle().apply {
            for ((key, value) in SettingsTransfer.appliedValues(document.values)) {
                when (value) {
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                }
            }
        }
    }
    var assets by remember(surface, dark) { mutableStateOf<ConfigPreviewAssets?>(null) }
    var loaded by remember(surface, dark) { mutableStateOf(false) }
    LaunchedEffect(surface, dark) {
        assets = withContext(Dispatchers.IO) {
            runCatching { loadConfigPreview(context.applicationContext, surface) }.getOrNull()
        }
        loaded = true
    }

    Card(modifier.fillMaxWidth(), insideMargin = PaddingValues(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OverlayDropdownPreference(
                title = stringResource(R.string.ui_config_preview_title),
                items = labels,
                selectedIndex = selected,
                onSelectedIndexChange = { selected = it },
                renderInRootScaffold = false,
            )
            val current = assets
            val unavailable = current == null || when (surface) {
                ConfigPreviewSurface.ICONS -> current.icons.isEmpty()
                ConfigPreviewSurface.FOLDERS -> current.folders.isEmpty()
                ConfigPreviewSurface.DOCK -> current.content == null
                else -> false
            }
            when {
                !loaded -> CommunityLoading(R.string.ui_config_loading)
                unavailable -> BasicComponent(title = stringResource(R.string.ui_config_preview_unavailable))
                current != null -> {
                    val systemDark = IconPalette.isSystemDark(context.applicationContext)
                    val viewHeight = if (surface == ConfigPreviewSurface.LOCKSCREEN || surface == ConfigPreviewSurface.VOLUME) 192.dp else 150.dp
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().height(viewHeight).clip(RoundedCornerShape(16.dp)),
                        factory = { GlassPreview(it, dark, useDeviceWallpaperColor = false) },
                        update = { view ->
                            val bannerDark = applyConfigPreviewMaterial(
                                context, view, surface, Bundle(settings), dark, systemDark,
                                preloadedTone = current.tone,
                            )
                            view.setScene(current.wallpaper, current.icons)
                            view.setFolderScenes(current.folders)
                            view.setContentScene(
                                current.content ?: when (surface) {
                                    ConfigPreviewSurface.PHOTO -> NativePreviewScenes.widgetSample(context, WidgetPreviewKind.BATTERY)
                                    ConfigPreviewSurface.BANNERS -> NativePreviewScenes.notification(context, 0, bannerDark ?: dark)
                                    ConfigPreviewSurface.LIVE -> NativePreviewScenes.liveAlert(context, dark)
                                    ConfigPreviewSurface.VOLUME -> NativePreviewScenes.volume(context, dark)
                                    else -> null
                                },
                                surface == ConfigPreviewSurface.PHOTO,
                            )
                            view.contentDescription = labels[selected]
                        },
                    )
                }
            }
        }
    }
}

private fun loadConfigPreview(context: Context, surface: ConfigPreviewSurface): ConfigPreviewAssets {
    val wallpaper = runCatching { PreviewWallpaper.read(context) }.getOrNull()
    val tone = IconPalette.wallpaperTone(context)
    val packs = context.getSharedPreferences(SettingsProvider.PREFS_NAME, Context.MODE_PRIVATE)
        .getString("ui_preview_apps", "").orEmpty().split('|').filter(String::isNotBlank)
    return when (surface) {
        ConfigPreviewSurface.ICONS -> ConfigPreviewAssets(wallpaper, tone, icons = readDesktopIcons(context, packs, 3))
        ConfigPreviewSurface.FOLDERS -> {
            val icons = PreviewIcons.readInstalled(context, packs, limit = 9)
            val folders = FolderPreviewKind.entries.mapNotNull { kind ->
                val scene = NativeWidgetPreviews.folder(context, kind) ?: NativePreviewScenes.folder(kind, icons)
                scene?.let { kind to it }
            }.toMap()
            ConfigPreviewAssets(wallpaper, tone, folders = folders)
        }
        ConfigPreviewSurface.PHOTO -> ConfigPreviewAssets(
            wallpaper, tone, content = NativeWidgetPreviews.read(context, WidgetPreviewKind.BATTERY),
        )
        ConfigPreviewSurface.DOCK -> ConfigPreviewAssets(
            wallpaper, tone,
            content = NativeWidgetPreviews.material(context, SurfacePreviewKind.DOCK)
                ?: NativePreviewScenes.dock(PreviewIcons.readInstalled(context, packs, limit = 4)),
        )
        ConfigPreviewSurface.LIVE -> ConfigPreviewAssets(
            wallpaper, tone, content = NativeWidgetPreviews.material(context, SurfacePreviewKind.LIVE),
        )
        ConfigPreviewSurface.VOLUME -> ConfigPreviewAssets(
            wallpaper, tone, content = NativeWidgetPreviews.material(context, SurfacePreviewKind.VOLUME),
        )
        else -> ConfigPreviewAssets(wallpaper, tone)
    }
}
