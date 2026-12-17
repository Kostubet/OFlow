package com.kostubet.cpi.design

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.camera.ZoomTuning
import com.cosmod.launcherglass.ui.CameraZoomCurveView
import com.cosmod.launcherglass.ui.DesktopAppearance
import com.cosmod.launcherglass.ui.ConfigPreviewSurface
import com.cosmod.launcherglass.ui.applyConfigPreviewMaterial
import com.cosmod.launcherglass.ui.ShadeGlassPreview
import com.cosmod.launcherglass.ui.ShadeGlassSettings
import com.cosmod.launcherglass.ui.SoftGlassSettings
import com.cosmod.launcherglass.ui.FeatureSections
import com.cosmod.launcherglass.ui.FolderSettingsKeys
import com.cosmod.launcherglass.ui.GlassDispersionSettings
import com.cosmod.launcherglass.ui.GlassEngineSettings
import com.cosmod.launcherglass.ui.GlassPreview
import com.cosmod.launcherglass.ui.GlobalGlassSettings
import com.cosmod.launcherglass.ui.LockscreenSettings
import com.cosmod.launcherglass.ui.NativePreviewScenes
import com.cosmod.launcherglass.ui.SettingsDefaults
import com.cosmod.launcherglass.ui.SettingsProvider
import com.cosmod.launcherglass.ui.SurfaceTintSettings
import com.cosmod.launcherglass.ui.WidgetSettings
import com.cosmod.launcherglass.util.DockToneMatrix
import com.cosmod.launcherglass.util.FolderPreviewKind
import com.cosmod.launcherglass.util.IconPalette
import com.cosmod.launcherglass.util.NativeWidgetPreviews
import com.cosmod.launcherglass.util.PreviewIcons
import com.cosmod.launcherglass.util.PreviewPhotoStore
import com.cosmod.launcherglass.util.PreviewWallpaper
import com.cosmod.launcherglass.util.SurfacePreviewKind
import com.cosmod.launcherglass.util.WidgetElementTint
import com.cosmod.launcherglass.util.WidgetPreviewKind
import com.cosmod.launcherglass.xposed.SurfaceTints
import com.cosmod.launcherglass.xposed.WidgetMaterialSettings
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
internal fun FunctionSystemPreview(
    kind: FunctionPreviewKind,
    settings: Settings,
) {
    val refreshed = settings.layout == PreviewLayout.Refreshed
    when (kind) {
        FunctionPreviewKind.Shade -> LiveShadePreviewCard(
            panel = ShadeGlassSettings.Panel.CONTROL,
            settings = settings,
            refreshed = refreshed,
        )
        FunctionPreviewKind.ShadeNotifications -> LiveShadePreviewCard(
            panel = ShadeGlassSettings.Panel.NOTIFICATIONS,
            settings = settings,
            refreshed = refreshed,
        )
        FunctionPreviewKind.Camera -> CameraZoomCurveCard(
            settings = settings,
            refreshed = refreshed,
        )
        else -> LiveGlassPreviewCard(
            kind = kind,
            settings = settings,
            refreshed = refreshed,
        )
    }
}

@Composable
private fun LiveShadePreviewCard(
    panel: ShadeGlassSettings.Panel,
    settings: Settings,
    refreshed: Boolean,
) {
    val dark = COUITheme.colorScheme.isDark
    val rev = settings.revision
    val surface = if (panel == ShadeGlassSettings.Panel.CONTROL) {
        SoftGlassSettings.Surface.CONTROL
    } else {
        SoftGlassSettings.Surface.SHADE
    }
    @Suppress("UNUSED_EXPRESSION")
    rev
    val currentBundle = remember(settings, rev) { settings.snapshotBundle() }
    val bundleRef = remember { arrayOf(currentBundle) }
    val previewHolder = remember { arrayOfNulls<ShadeGlassPreview>(1) }
    DisposableEffect(Unit) {
        onDispose { previewHolder[0]?.release() }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = pageGutter(refreshed))
            .padding(bottom = 14.dp),
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = if (refreshed) 24.dp else CardDefaults.CornerRadius,
            insideMargin = PaddingValues(12.dp),
        ) {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.shade_glass_preview),
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
                    color = COUITheme.colorScheme.labelPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(235.dp)
                        .clip(RoundedCornerShape(18.dp)),
                    factory = { ctx ->
                        val readInt: (String) -> Int = { key ->
                            val b = bundleRef[0]
                            if (b.containsKey(key)) b.getInt(key) else SettingsDefaults.integer(key)
                        }
                        val readBool: (String) -> Boolean = { key ->
                            val b = bundleRef[0]
                            if (b.containsKey(key)) b.getBoolean(key) else SettingsDefaults.boolean(key)
                        }
                        val sectionEnabled: () -> Boolean = {
                            readBool(SettingsProvider.KEY_ENABLED) &&
                                readBool(FeatureSections.key("SHADE"))
                        }
                        val backdropReader: (() -> ShadeGlassSettings.Profile)? =
                            if (panel == ShadeGlassSettings.Panel.CONTROL) {
                                {
                                    ShadeGlassSettings.controlBackground(
                                        sectionEnabled() && readBool(ShadeGlassSettings.CONTROL_BACKGROUND),
                                        readBool(panel.highRefresh),
                                        readInt,
                                    )
                                }
                            } else null
                        ShadeGlassPreview(
                            context = ctx,
                            panel = panel,
                            dark = dark,
                            readBackground = backdropReader,
                            readTileTone = {
                                if (panel == ShadeGlassSettings.Panel.CONTROL && sectionEnabled()) {
                                    ShadeGlassSettings.tileBackground(readInt)
                                } else AndroidColor.TRANSPARENT
                            },
                            readOutline = {
                                ShadeGlassSettings.outline(
                                    panel == ShadeGlassSettings.Panel.CONTROL &&
                                        sectionEnabled() &&
                                        readBool(ShadeGlassSettings.CONTROL_OUTLINE),
                                    readInt,
                                )
                            },
                            read = {
                                if (!sectionEnabled() || !readBool(surface.enabled)) null
                                else SoftGlassSettings.profile(
                                    surface,
                                    { key, _ -> readInt(key) },
                                    readBool,
                                )
                            },
                        ).also { previewHolder[0] = it }
                    },
                    update = { view ->
                        bundleRef[0] = currentBundle
                        view.refresh()
                    },
                )
            }
        }
    }
}

@Composable
private fun CameraZoomCurveCard(
    settings: Settings,
    refreshed: Boolean,
) {
    val isEn = settings.isEn
    val rev = settings.revision
    val ink = COUITheme.colorScheme.labelPrimary.toArgb()
    val accent = COUITheme.colorScheme.labelTheme.toArgb()
    // Slider value in 0..100 mapped linearly to LegacyMainActivity's 0.6x..6.0x (default 3.0x at 24/54).
    var targetUi by remember { mutableFloatStateOf(24f * 100f / 54f) }
    val step = ((targetUi / 100f) * 54f).toInt().coerceIn(0, 54)
    val targetRatio = (step + 6) / 10.0

    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = pageGutter(refreshed))
            .padding(bottom = 14.dp),
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = if (refreshed) 24.dp else CardDefaults.CornerRadius,
            insideMargin = PaddingValues(12.dp),
        ) {
            Column(Modifier.fillMaxWidth()) {
                BasicComponent(
                    title = stringResource(R.string.camera_zoom_preview),
                    summary = stringResource(R.string.camera_zoom_preview_hint),
                )
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(128.dp)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    factory = { ctx -> CameraZoomCurveView(ctx, ink, accent) },
                    update = { view ->
                        @Suppress("UNUSED_EXPRESSION")
                        rev
                        view.preview(targetRatio, ZoomTuning())
                    },
                )
                Spacer(Modifier.height(4.dp))
                val zoomLocale = remember(isEn) { Locale.forLanguageTag(if (isEn) "en" else "ru") }
                StableSliderRow(
                    value = targetUi,
                    onValueChange = { targetUi = it },
                    title = stringResource(R.string.camera_zoom_preview_target),
                    summary = null,
                    label = String.format(zoomLocale, "%.1f×", targetRatio),
                    initialLabel = "6.0×",
                    material = false,
                )
            }
        }
    }
}

private data class LivePreviewAssets(
    val wallpaper: Bitmap? = null,
    val icons: List<PreviewIcons.Icon> = emptyList(),
    val folders: Map<FolderPreviewKind, NativePreviewScenes.Scene> = emptyMap(),
    val scene: NativePreviewScenes.Scene? = null,
    val wallpaperTone: IconPalette.WallpaperTone? = null,
    val loading: Boolean = true,
)

@Composable
private fun LiveGlassPreviewCard(
    kind: FunctionPreviewKind,
    settings: Settings,
    refreshed: Boolean,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dark = COUITheme.colorScheme.isDark
    val rev = settings.revision
    val prefs = settings.sharedPrefs
    val isEn = settings.isEn

    var refreshToken by remember(kind) { mutableIntStateOf(0) }
    var lockSurfaceIdx by rememberSaveable(kind) { mutableIntStateOf(LockscreenSettings.Surface.NOTIFICATIONS.ordinal) }
    var widgetKindIdx by remember(kind) {
        val legacy = WidgetPreviewKind.fromLegacy(prefs.getInt("ui_preview_widget_kind", 0)).ordinal
        mutableIntStateOf(prefs.getInt("ui_preview_widget_kind_v2", legacy).coerceIn(WidgetPreviewKind.entries.indices))
    }
    var photoRevision by remember(kind) { mutableIntStateOf(0) }
    var assets by remember(kind, dark) { mutableStateOf(LivePreviewAssets()) }

    @Suppress("UNUSED_EXPRESSION")
    rev
    val bundle = remember(settings, rev) { settings.snapshotBundle() }
    var bannerStyle by remember { mutableIntStateOf(prefs.getInt("ui_preview_banner_style", 0).coerceIn(0, 2)) }
    val lockSamples = if (kind == FunctionPreviewKind.Lock) remember(context, dark, lockSurfaceIdx) {
        NativePreviewScenes.lockSamples(context, LockscreenSettings.Surface.entries[lockSurfaceIdx], dark)
    } else emptyList()
    val bannerScene = if (kind == FunctionPreviewKind.Banner) remember(context, dark, bannerStyle) {
        NativePreviewScenes.notification(context, bannerStyle, dark)
    } else null

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                runCatching { PreviewPhotoStore.replace(context.applicationContext, uri) }
                withContext(Dispatchers.Main) { photoRevision++ }
            }
        }
    }

    LaunchedEffect(kind, dark, widgetKindIdx, photoRevision, refreshToken) {
        assets = assets.copy(loading = true)
        val ioResult = withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val wallpaper = runCatching { PreviewWallpaper.read(appCtx) }.getOrNull()
            val wallpaperTone = IconPalette.wallpaperTone(appCtx)
            val chosenApps = prefs.getString("ui_preview_apps", "").orEmpty()
                .split('|').filter(String::isNotBlank)

            val desktopIcons = when (kind) {
                FunctionPreviewKind.Folder -> runCatching {
                    PreviewIcons.readInstalled(appCtx, chosenApps, limit = 9)
                }.getOrDefault(emptyList())
                FunctionPreviewKind.Glass -> readDesktopIcons(appCtx, chosenApps, limit = 3)
                else -> emptyList()
            }

            val folders = if (kind == FunctionPreviewKind.Folder) {
                coroutineScope {
                    FolderPreviewKind.entries.map { fk ->
                        async {
                            val scene = runCatching { NativeWidgetPreviews.folder(appCtx, fk) }.getOrNull()
                                ?: runCatching { NativePreviewScenes.folder(fk, desktopIcons) }.getOrNull()
                            scene?.let { fk to it }
                        }
                    }.awaitAll().filterNotNull().toMap()
                }
            } else emptyMap()

            val ioScene: NativePreviewScenes.Scene? = when (kind) {
                FunctionPreviewKind.Volume -> runCatching { NativePreviewScenes.volume(appCtx, dark) }.getOrNull()
                FunctionPreviewKind.Live -> runCatching { NativePreviewScenes.liveAlert(appCtx, dark) }.getOrNull()
                FunctionPreviewKind.Dock -> runCatching {
                    NativeWidgetPreviews.material(appCtx, SurfacePreviewKind.DOCK)
                        ?: NativePreviewScenes.dock(
                            PreviewIcons.readInstalled(appCtx, emptyList(), limit = 4),
                        )
                }.getOrNull()
                FunctionPreviewKind.Widgets -> {
                    val wk = WidgetPreviewKind.entries[widgetKindIdx]
                    val userPhoto = if (wk.family == "photo") {
                        runCatching { PreviewPhotoStore.read(appCtx) }.getOrNull()
                            ?.let { NativePreviewScenes.photo(it, wk) }
                    } else null
                    userPhoto
                        ?: runCatching { NativeWidgetPreviews.read(appCtx, wk) }.getOrNull()
                        ?: if (wk.family == "photo") {
                            wallpaper?.let { NativePreviewScenes.photo(it, wk) }
                        } else null
                }
                else -> null
            }

            LivePreviewAssets(
                wallpaper = wallpaper,
                icons = desktopIcons,
                folders = folders,
                scene = ioScene,
                wallpaperTone = wallpaperTone,
                loading = false,
            )
        }

        val finalScene = if (kind == FunctionPreviewKind.Widgets && ioResult.scene == null) {
            val wk = WidgetPreviewKind.entries[widgetKindIdx]
            if (wk.family != "photo") {
                runCatching { NativePreviewScenes.widget(context, wk) }.getOrNull()
                    ?: runCatching { NativePreviewScenes.widgetSample(context, wk) }.getOrNull()
            } else null
        } else ioResult.scene

        assets = ioResult.copy(scene = finalScene)

    }

    val previewHeight = when (kind) {
        FunctionPreviewKind.Volume -> 225.dp
        FunctionPreviewKind.Widgets -> 166.dp
        FunctionPreviewKind.Folder -> 128.dp
        else -> 108.dp
    }
    val previewVisible = when (kind) {
        FunctionPreviewKind.Folder -> assets.folders.isNotEmpty()
        FunctionPreviewKind.Widgets, FunctionPreviewKind.Dock -> assets.scene != null
        else -> true
    }

    val widgetOptions = listOf(
        stringResource(R.string.ui_preview_battery_square),
        stringResource(R.string.ui_preview_photo_square),
        stringResource(R.string.ui_preview_photo_wide),
        stringResource(R.string.ui_preview_weather_square),
        stringResource(R.string.ui_preview_weather_wide),
    )
    val lockSurfaces = LockscreenSettings.Surface.entries.map { stringResource(it.title) }
    val folderLabels = listOf(
        stringResource(R.string.ui_preview_folder_standard),
        stringResource(R.string.ui_preview_folder_stretched),
        stringResource(R.string.ui_preview_folder_large),
    )
    val missingFolders = if (kind == FunctionPreviewKind.Folder) {
        FolderPreviewKind.entries.filterNot(assets.folders::containsKey)
    } else emptyList()

    val showRefresh = kind in setOf(
        FunctionPreviewKind.Folder,
        FunctionPreviewKind.Widgets,
        FunctionPreviewKind.Dock,
    )
    val hasControls = showRefresh || kind == FunctionPreviewKind.Banner ||
        kind == FunctionPreviewKind.Widgets ||
        kind == FunctionPreviewKind.Lock

    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = pageGutter(refreshed))
            .padding(bottom = 14.dp),
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = if (refreshed) 24.dp else CardDefaults.CornerRadius,
            insideMargin = PaddingValues(12.dp),
        ) {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.ui_glass_preview),
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
                    color = COUITheme.colorScheme.labelPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (previewVisible) {
                    AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(previewHeight)
                            .clip(RoundedCornerShape(18.dp)),
                        factory = { ctx -> GlassPreview(ctx, dark) },
                        update = { view ->
                            @Suppress("UNUSED_EXPRESSION")
                            rev
                            val loose = if (kind == FunctionPreviewKind.Glass) assets.icons else emptyList()
                            view.setScene(assets.wallpaper, loose)
                            view.setFolderScenes(assets.folders)
                            view.setLockSamples(lockSamples)
                            view.setContentScene(bannerScene ?: assets.scene, kind == FunctionPreviewKind.Widgets)
                            val surface = when (kind) {
                                FunctionPreviewKind.Banner -> ConfigPreviewSurface.BANNERS
                                FunctionPreviewKind.Live -> ConfigPreviewSurface.LIVE
                                FunctionPreviewKind.Volume -> ConfigPreviewSurface.VOLUME
                                else -> null
                            }
                            if (surface != null) {
                                applyConfigPreviewMaterial(context, view, surface, Bundle(bundle), dark, dark,
                                    preloadedTone = assets.wallpaperTone)
                            } else applyLiveGlassMaterial(
                                context = context,
                                preview = view,
                                kind = kind,
                                bundle = bundle,
                                lockSurface = LockscreenSettings.Surface.entries[lockSurfaceIdx],
                                preloadedTone = assets.wallpaperTone,
                            )
                        },
                    )
                }

                if (kind == FunctionPreviewKind.Folder && missingFolders.isNotEmpty()) {
                    val missingText = if (assets.loading) {
                        stringResource(R.string.ui_preview_widget_loading)
                    } else {
                        stringResource(R.string.ui_preview_folder_missing) + "\n" +
                            missingFolders.joinToString(" · ") { folderLabels[it.ordinal] }
                    }
                    Text(
                        text = missingText,
                        modifier = Modifier.padding(start = 4.dp, top = 6.dp, end = 4.dp),
                        color = COUITheme.colorScheme.labelSecondary,
                        fontSize = 12.sp,
                    )
                }

                if ((kind == FunctionPreviewKind.Widgets || kind == FunctionPreviewKind.Dock) && !previewVisible) {
                    val statusText = when {
                        assets.loading -> stringResource(R.string.ui_preview_widget_loading)
                        kind == FunctionPreviewKind.Dock -> stringResource(R.string.ui_preview_dock_missing)
                        WidgetPreviewKind.entries[widgetKindIdx].family == "photo" ->
                            stringResource(R.string.ui_preview_photo_choose_hint)
                        else -> stringResource(R.string.ui_preview_widget_missing)
                    }
                    Text(
                        text = statusText,
                        modifier = Modifier.padding(start = 4.dp, top = 6.dp, end = 4.dp),
                        color = COUITheme.colorScheme.labelSecondary,
                        fontSize = 12.sp,
                    )
                }

                if (hasControls) {
                    Spacer(Modifier.height(6.dp))
                    CardListGroup {
                        if (kind == FunctionPreviewKind.Banner) {
                            item(key = "banner-kind") {
                                OverlayDropdownPreference(
                                    title = stringResource(R.string.ui_preview_style),
                                    items = listOf(stringResource(R.string.ui_preview_sms),
                                        stringResource(R.string.ui_preview_mail), stringResource(R.string.ui_preview_music)),
                                    selectedIndex = bannerStyle,
                                    renderInRootScaffold = false,
                                    onSelectedIndexChange = {
                                        bannerStyle = it
                                        prefs.edit().putInt("ui_preview_banner_style", it).apply()
                                    },
                                )
                            }
                        }
                        if (kind == FunctionPreviewKind.Widgets) {
                            item(key = "widget-kind") {
                                OverlayDropdownPreference(
                                    title = stringResource(R.string.ui_preview_widget),
                                    items = widgetOptions,
                                    selectedIndex = widgetKindIdx.coerceIn(widgetOptions.indices),
                                    renderInRootScaffold = false,
                                    onSelectedIndexChange = { idx ->
                                        widgetKindIdx = idx
                                        prefs.edit().putInt("ui_preview_widget_kind_v2", idx).apply()
                                    },
                                )
                            }
                            if (WidgetPreviewKind.entries[widgetKindIdx].family == "photo") {
                                item(key = "widget-photo-pick") {
                                    BasicComponent(
                                        title = stringResource(R.string.ui_preview_pick_photo),
                                        onClick = {
                                            photoPicker.launch(
                                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                            )
                                        },
                                    )
                                }
                            }
                        }

                        if (kind == FunctionPreviewKind.Lock) {
                            item(key = "lock-surface") {
                                OverlayDropdownPreference(
                                    title = stringResource(R.string.ui_preview_style),
                                    items = lockSurfaces,
                                    selectedIndex = lockSurfaceIdx.coerceIn(lockSurfaces.indices),
                                    renderInRootScaffold = false,
                                    onSelectedIndexChange = { lockSurfaceIdx = it },
                                )
                            }
                        }

                        if (showRefresh) {
                            item(key = "refresh-surface") {
                                BasicComponent(
                                    title = stringResource(R.string.ui_preview_widget_refresh),
                                    onClick = { refreshToken++ },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun applyLiveGlassMaterial(
    context: Context,
    preview: GlassPreview,
    kind: FunctionPreviewKind,
    bundle: Bundle,
    lockSurface: LockscreenSettings.Surface,
    preloadedTone: IconPalette.WallpaperTone? = null,
) {
    val working = Bundle(bundle)
    GlobalGlassSettings.apply(working)
    FeatureSections.apply(working)
    val systemDark = IconPalette.isSystemDark(context.applicationContext)
    val appearance = DesktopAppearance.read(working, systemDark)
    if (kind == FunctionPreviewKind.Widgets) {
        DesktopAppearance.apply(working, appearance, systemDark)
    }
    val nativeDark = if (working.containsKey(SettingsProvider.KEY_NATIVE_ICON_DARK)) {
        working.getBoolean(SettingsProvider.KEY_NATIVE_ICON_DARK)
    } else {
        systemDark
    }
    val iconDark = nativeDark
    val wallpaperTone by lazy { preloadedTone ?: IconPalette.wallpaperTone(context) }

    fun readInt(key: String): Int {
        if (working.containsKey(key)) return working.getInt(key)
        val base = key.removePrefix("folder_")
        if (base != key && base in FolderSettingsKeys.integers) {
            return working.getInt(base, SettingsDefaults.integer(base))
        }
        return SettingsDefaults.integer(key)
    }

    fun readBool(key: String): Boolean {
        if (working.containsKey(key)) return working.getBoolean(key)
        val base = key.removePrefix("folder_")
        if (base != key && base in FolderSettingsKeys.booleans) {
            return working.getBoolean(base, SettingsDefaults.boolean(base))
        }
        return SettingsDefaults.boolean(key)
    }

    val masterEnabled = readBool(SettingsProvider.KEY_ENABLED)
    val globalOpacity = GlobalGlassSettings.opacity(working)

    var previewOptics: GlassEngineSettings.Optics? = null
    var largeFolderMat: GlassPreview.Material? = null

    val material = when (kind) {
        FunctionPreviewKind.Folder -> {
            val sectionOn = masterEnabled && working.getBoolean(FeatureSections.key("FOLDERS"), true)
            val own = readBool(FolderSettingsKeys.OWN)
            fun key(base: String) = if (own) FolderSettingsKeys.key(base) else base
            val tone = readBool(key(SettingsProvider.KEY_BLUR_TONE_ENABLED))
            val baseMat = GlassPreview.Material(
                enabled = sectionOn && readBool(SettingsProvider.KEY_FOLDER_BLUR_ENABLED),
                liquid = readInt(key(SettingsProvider.KEY_BLUR_STYLE)) == 1,
                blur = readInt(key(SettingsProvider.KEY_BLUR_RADIUS)),
                opacity = if (tone) readInt(key(SettingsProvider.KEY_BG_OPACITY)) else 0,
                width = readInt(key(SettingsProvider.KEY_LIQUID_WIDTH)),
                distortion = readInt(key(SettingsProvider.KEY_LIQUID_DISTORTION)),
                dispersion = readInt(if (own) GlassDispersionSettings.FOLDERS else GlassDispersionSettings.ICONS),
                corner = 28,
                saturation = if (tone) readInt(key(SettingsProvider.KEY_BLUR_SATURATION)) else 100,
                vibrancy = if (tone) readInt(key(SettingsProvider.KEY_BLUR_VIBRANCY)) else 0,
                brightness = if (tone) readInt(key(SettingsProvider.KEY_BLUR_LIGHTENING)) else 50,
                tiles = 1,
                plateColor = if (iconDark) 0xff181818.toInt() else 0xffeeeeee.toInt(),
            )
            val finished = applyTint(baseMat, 1, wallpaperTone, ::readInt, ::readBool).let { m ->
                m.copy(
                    backgroundFilter = if (m.saturation == 100) null else ColorMatrixColorFilter(
                        ColorMatrix().apply { setSaturation(m.saturation / 100f) },
                    ),
                )
            }
            if (readBool("large_folder_glass_own")) {
                val large = finished.copy(
                    liquid = readInt("large_folder_glass_style") == 1,
                    blur = readInt(GlassEngineSettings.key(GlassEngineSettings.LARGE_FOLDERS, GlassEngineSettings.Parameter.BLUR_RADIUS)),
                    width = readInt("large_folder_glass_width"),
                    distortion = readInt("large_folder_glass_strength"),
                    opacity = readInt("large_folder_glass_opacity"),
                )
                largeFolderMat = applyTint(large, 1, wallpaperTone, ::readInt, ::readBool)
            }
            finished
        }
        FunctionPreviewKind.Widgets -> {
            val sectionOn = masterEnabled && working.getBoolean(FeatureSections.key("PHOTO"), true)
            val baseMat = GlassPreview.Material(
                enabled = sectionOn && readBool(SettingsProvider.KEY_PHOTO_WIDGET_BLUR),
                liquid = readInt(SettingsProvider.KEY_PHOTO_WIDGET_MATERIAL) == 1,
                blur = readInt(WidgetSettings.RADIUS),
                opacity = readInt(SettingsProvider.KEY_PHOTO_WIDGET_OPACITY),
                width = readInt(SettingsProvider.KEY_PHOTO_WIDGET_LIQUID_WIDTH),
                distortion = readInt(SettingsProvider.KEY_PHOTO_WIDGET_LIQUID_DISTORTION),
                dispersion = readInt(GlassDispersionSettings.PHOTOS),
                corner = readInt(SettingsProvider.KEY_PHOTO_WIDGET_CORNER),
            )
            val profile = WidgetMaterialSettings.read(working, wallpaperTone)
            val active = sectionOn && profile.enabled
            val backgroundTint = profile.backgroundTint.takeIf { active }
            baseMat.copy(
                opacity = backgroundTint?.opacity ?: globalOpacity,
                plateColor = backgroundTint?.color ?: android.graphics.Color.WHITE,
                backgroundFilter = profile.backdropFilter.takeIf { active },
                widgetContentFilter = profile.tintFilter.takeIf { active },
                contentOpacity = if (active) profile.opacity else 100,
                fade = if (active) profile.fade else 0,
                fadeHeight = readInt(WidgetSettings.FADE_HEIGHT),
                fadeSmoothness = readInt(WidgetSettings.FADE_SMOOTHNESS),
                shade = readInt(SettingsProvider.KEY_PHOTO_WIDGET_SHADE),
                rimStrength = readInt(SettingsProvider.KEY_PHOTO_WIDGET_RIM),
                elementsFollowBackground = active && readBool("widget_elements_follow_background"),
                elementFilter = if (active && readBool("widget_logo_tint") && !readBool("widget_elements_follow_background")) {
                    ColorMatrixColorFilter(
                        WidgetElementTint.matrix(
                            SurfaceTints.color(
                                readInt("widget_logo_hue"),
                                readInt("widget_logo_saturation"),
                                readInt("widget_logo_brightness"),
                                0,
                            ),
                            readInt("widget_logo_transparency"),
                        ),
                    )
                } else null,
            )
        }
        FunctionPreviewKind.Dock -> {
            val sectionOn = masterEnabled && working.getBoolean(FeatureSections.key("DOCK"), true)
            val baseMat = GlassPreview.Material(
                enabled = sectionOn && readInt(SettingsProvider.KEY_DOCK_STYLE) > 0,
                liquid = readInt(SettingsProvider.KEY_DOCK_STYLE) == 2,
                blur = readInt(SettingsProvider.KEY_DOCK_BLUR),
                opacity = readInt("dock_opacity"),
                width = readInt(SettingsProvider.KEY_DOCK_LIQUID_WIDTH),
                distortion = readInt(SettingsProvider.KEY_DOCK_LIQUID_DISTORTION),
                dispersion = readInt(GlassDispersionSettings.DOCK),
                corner = readInt(SettingsProvider.KEY_DOCK_CORNER),
                backgroundFilter = ColorMatrixColorFilter(
                    DockToneMatrix.values(readInt("dock_backdrop_saturation"), readInt("dock_backdrop_darkness")),
                ),
            )
            applyTint(baseMat, 3, wallpaperTone, ::readInt, ::readBool)
        }
        FunctionPreviewKind.Lock -> {
            val sectionOn = masterEnabled && working.getBoolean(FeatureSections.key("LOCKSCREEN"), true)
            val profile = LockscreenSettings.read(working, lockSurface)
            val round = when (lockSurface) {
                LockscreenSettings.Surface.PIN, LockscreenSettings.Surface.SHORTCUTS, LockscreenSettings.Surface.CAPSULE -> 50
                else -> if (profile.corner < 0) 30 else profile.corner
            }
            val wide = lockSurface in setOf(LockscreenSettings.Surface.NOTIFICATIONS, LockscreenSettings.Surface.CAPSULE)
            previewOptics = GlassEngineSettings.optics(working, lockSurface.key("new_engine"))
            val baseMat = GlassPreview.Material(
                enabled = sectionOn && profile.enabled,
                liquid = profile.liquid,
                blur = profile.blur,
                opacity = profile.opacity,
                width = profile.width,
                distortion = profile.distortion,
                dispersion = profile.dispersion,
                corner = round,
                banner = wide,
                tiles = 1,
                saturation = profile.saturation,
                brightness = profile.backdropBrightness / 2,
            )
            applyTint(baseMat, lockSurface.edgeSurface, wallpaperTone, ::readInt, ::readBool)
        }
        FunctionPreviewKind.Glass -> {
            val sectionOn = masterEnabled && working.getBoolean(FeatureSections.key("GLASS"), true)
            val style = readInt(GlobalGlassSettings.STYLE)
            previewOptics = GlassEngineSettings.Optics(
                blur = GlassEngineSettings.Blur(opacity = readInt(GlobalGlassSettings.BLUR_OPACITY)),
                lensHeight = readInt(GlobalGlassSettings.LENS_HEIGHT),
                softWidth = readInt(GlobalGlassSettings.SOFT_WIDTH).takeIf { style == 2 },
            )
            val baseMat = GlassPreview.Material(
                enabled = sectionOn && readBool(GlobalGlassSettings.ENABLED),
                liquid = style > 0,
                blur = readInt(GlobalGlassSettings.BLUR),
                opacity = readInt(GlobalGlassSettings.OPACITY),
                width = readInt(GlobalGlassSettings.WIDTH),
                distortion = readInt(GlobalGlassSettings.DISTORTION),
                dispersion = readInt(GlobalGlassSettings.DISPERSION),
                corner = 30,
            )
            applyTint(baseMat, 1, wallpaperTone, ::readInt, ::readBool)
        }
        else -> return
    }

    val scope = when (kind) {
        FunctionPreviewKind.Folder -> 1
        FunctionPreviewKind.Widgets -> 2
        FunctionPreviewKind.Dock -> 3
        FunctionPreviewKind.Lock -> lockSurface.edgeSurface
        else -> -1
    }
    preview.setLargeFolderMaterial(largeFolderMat)
    preview.configure(working, scope, previewOptics)
    preview.show(material)
}

private fun applyTint(
    material: GlassPreview.Material,
    scope: Int,
    wallpaperTone: IconPalette.WallpaperTone?,
    readInt: (String) -> Int,
    readBool: (String) -> Boolean,
): GlassPreview.Material {
    if (scope < 0 || !readBool(SurfaceTintSettings.key(scope, "enabled"))) return material
    fun key(field: String) = SurfaceTintSettings.key(scope, field)
    val tone = wallpaperTone?.takeIf { readBool(key("wallpaper")) }
    val rawOpacity = readInt(key("opacity"))
    return material.copy(
        plateColor = SurfaceTints.color(
            readInt(key("hue")),
            readInt(key("saturation")),
            readInt(key("brightness")),
            readInt(key("lightness")),
            tone,
        ),
        opacity = rawOpacity,
    )
}
