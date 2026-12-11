package com.kostubet.cpi.design

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.ui.DesktopAppearance
import com.cosmod.launcherglass.ui.FeatureSections
import com.cosmod.launcherglass.ui.GlassDispersionSettings
import com.cosmod.launcherglass.ui.GlassPreview
import com.cosmod.launcherglass.ui.GlobalGlassSettings
import com.cosmod.launcherglass.ui.SettingsDefaults
import com.cosmod.launcherglass.ui.SettingsProvider
import com.cosmod.launcherglass.util.IconBackdropFilter
import com.cosmod.launcherglass.util.IconPalette
import com.cosmod.launcherglass.util.PlateTone
import com.cosmod.launcherglass.util.PreviewIcons
import com.cosmod.launcherglass.util.PreviewWallpaper
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.SegmentButtonDefaults
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.basic.TextFieldMode
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.CheckboxPreference
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val iconStylePage = "icons-style"
private val iconPages = setOf("icons", "icons-colors", iconStylePage)
private val mainIconStyleSettings = listOf("icons-style-3-0", "icons-style-3-1", "icons-style-ui_liquid_distortion")

internal class IconPreviewState {
    var mode by mutableIntStateOf(0)
    var refreshToken by mutableIntStateOf(0)

    private var fraction by mutableFloatStateOf(.5f)
    val divider get() = fraction

    fun setDivider(value: Float) {
        fraction = value.coerceIn(0f, 1f)
    }

    fun shiftDivider(delta: Float) = setDivider(fraction + delta)

    fun refresh() {
        refreshToken++
    }
}

/** Put the shared native ColorOS preview at the start of every feature page. */
internal fun prepareIconStyleSections(
    pageId: String,
    list: LazyListScope,
    groups: List<Group>,
    settings: Settings,
    catalog: Catalog,
): List<Group> {
    if (pageId !in iconPages) {
        val scene = functionPreviewKind(pageId) ?: return groups
        list.item(key = "function-preview-$pageId") { FunctionSystemPreview(scene, settings) }
        return groups
    }

    val styleGroups = if (pageId == iconStylePage) groups else catalog.groups(iconStylePage, settings.layout)
    val rows = styleGroups.flatMap(Group::rows).associateBy(Setting::id)
    list.item(key = "icons-preview") { IconStylePreview(settings) }
    if (pageId != iconStylePage) return groups

    val sections = arrangeIconStyleSections(groups, rows, settings.isEn)
    val remaining = mutableListOf<Group>()
    sections.forEach { group ->
        if (group.rows.all { it.kind == "dropdownRow" || it.kind == "sliderRow" }) {
            list.item(key = group.rows.first().id) { IconStyleControlGroup(group, settings) }
        } else {
            remaining.add(group)
        }
    }
    return remaining
}

internal fun arrangeIconStyleSections(
    groups: List<Group>,
    rows: Map<String, Setting>,
    isEn: Boolean = false,
): List<Group> {
    val primary = mainIconStyleSettings.mapNotNull(rows::get)
    if (primary.isEmpty()) return groups
    return listOf(Group("", primary)) + groups.mapNotNull { group ->
        val rest = group.rows.filterNot { it.id in mainIconStyleSettings }
        if (rest.isEmpty()) null else Group(group.title.ifBlank { if (isEn) "Blur" else "Размытие" }, rest)
    }
}

@Composable
internal fun DetailPageSegment(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier,
    choices: List<Choice>,
    material: Boolean,
    dragAnimation: Boolean,
) {
    if (choices.any { it.to == iconStylePage }) {
        SearchMaterialSegment(labels, selectedIndex, onSelect, modifier, dragAnimation)
    } else {
        SegmentButton(
            items = labels,
            selectedIndex = selectedIndex,
            onSelectedIndexChange = onSelect,
            modifier = modifier,
            materialEffect = material,
            dragAnimationEnabled = dragAnimation,
        )
    }
}

@Composable
private fun SearchMaterialSegment(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier,
    dragAnimation: Boolean,
) {
    val dark = COUITheme.colorScheme.isDark
    Box(modifier) {
        SearchCapsuleMaterial(Modifier.matchParentSize())
        SegmentButton(
            items = labels,
            selectedIndex = selectedIndex,
            onSelectedIndexChange = onSelect,
            modifier = Modifier.fillMaxWidth(),
            materialEffect = false,
            dragAnimationEnabled = dragAnimation,
            responsiveWidthEnabled = false,
            colors = SegmentButtonDefaults.segmentButtonColors(
                backgroundColor = Color.Transparent,
                indicatorColor = if (dark) Color(0x24FFFFFF) else Color(0x1C000000),
                indicatorShadowColor = Color.Transparent,
                indicatorShadowEndColor = Color.Transparent,
            ),
        )
    }
}

internal fun iconDetailBarStyle(choices: List<Choice>, normalStyle: CouiTopBarStyle): CouiTopBarStyle =
    if (choices.any { it.to == iconStylePage }) CouiTopBarStyle.Small else normalStyle

@Composable
private fun IconStyleControlGroup(group: Group, settings: Settings) {
    val refreshed = settings.layout == PreviewLayout.Refreshed
    if (group.title.isNotBlank()) PreferenceCategory(title = group.title)
    CompositionLocalProvider(LocalCOUIMaterialEffectEnabled provides false) {
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = pageGutter(refreshed)).padding(bottom = 16.dp),
            cornerRadius = if (refreshed) 24.dp else 20.dp,
            insideMargin = PaddingValues(vertical = 3.dp),
        ) {
            CardListGroup {
                group.rows.forEach { row ->
                    item(key = row.id) {
                        if (row.kind == "dropdownRow" && row.choices.isNotEmpty()) {
                            OverlayDropdownPreference(
                                title = row.title,
                                summary = row.summary,
                                items = row.choices.map(Choice::label),
                                selectedIndex = settings.read(row, row.selected).coerceIn(row.choices.indices),
                                onSelectedIndexChange = { settings.write(row, it) },
                                renderInRootScaffold = false,
                            )
                        } else if (row.kind == "sliderRow") {
                            val value = settings.read(row, row.value)
                            val label = settings.formatSlider(row, value)
                            StableSliderRow(
                                value,
                                { settings.write(row, it) },
                                row.title,
                                row.summary,
                                label,
                                row.valueLabel,
                                material = false,
                                onValueChangeFinished = { settings.flushPendingCommits() },
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class DesktopIconPreviewAssets(
    val wallpaper: Bitmap? = null,
    val icons: List<PreviewIcons.Icon> = emptyList(),
    val wallpaperTone: IconPalette.WallpaperTone? = null,
    val loaded: Boolean = false,
)

@Composable
private fun IconStylePreview(settings: Settings) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val preview = settings.iconPreview
    val refreshed = settings.layout == PreviewLayout.Refreshed
    val dark = COUITheme.colorScheme.isDark
    val rev = settings.revision
    val isEn = settings.isEn

    var showAppsDialog by remember { mutableStateOf(false) }
    var selectedPackages by remember {
        mutableStateOf(
            settings.sharedPrefs.getString("ui_preview_apps", "").orEmpty()
                .split('|').filter(String::isNotBlank).take(3),
        )
    }
    var assets by remember { mutableStateOf(DesktopIconPreviewAssets()) }

    LaunchedEffect(selectedPackages, preview.refreshToken, lifecycleOwner) {
        val loaded = withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val wall = runCatching { PreviewWallpaper.read(appCtx) }.getOrNull()
            val icons = readDesktopIcons(appCtx, selectedPackages, limit = 3)
            val tone = IconPalette.wallpaperTone(appCtx)
            DesktopIconPreviewAssets(wall, icons, tone, loaded = true)
        }
        assets = loaded
        if (withContext(Dispatchers.IO) { PreviewWallpaper.isLive(context.applicationContext) }) {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(1500L)
                    val frame = withContext(Dispatchers.IO) {
                        runCatching { PreviewWallpaper.readLive(context.applicationContext) }.getOrNull()
                    }
                    if (frame != null) {
                        assets = assets.copy(wallpaper = frame)
                    }
                }
            }
        }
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
                    text = stringResource(R.string.ui_glass_preview),
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
                    color = COUITheme.colorScheme.labelPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(108.dp)
                        .clip(RoundedCornerShape(18.dp)),
                    factory = { ctx -> GlassPreview(ctx, dark) },
                    update = { view ->
                        @Suppress("UNUSED_EXPRESSION")
                        rev
                        view.setScene(assets.wallpaper, assets.icons)
                        applyDesktopIconMaterial(
                            context = context,
                            preview = view,
                            bundle = settings.snapshotBundle(),
                            preloadedTone = assets.wallpaperTone,
                        )
                    },
                )

                Spacer(Modifier.height(6.dp))
                CardListGroup {
                    item(key = "preview-apps") {
                        ArrowPreference(
                            title = stringResource(R.string.ui_preview_apps),
                            summary = if (selectedPackages.isEmpty()) null else {
                                if (isEn) "${selectedPackages.size} selected" else "Выбрано: ${selectedPackages.size}"
                            },
                            onClick = { showAppsDialog = true },
                        )
                    }
                }

                if (assets.loaded && assets.icons.isEmpty()) {
                    Text(
                        text = stringResource(R.string.ui_preview_icons_missing),
                        modifier = Modifier.padding(start = 4.dp, top = 6.dp, end = 4.dp),
                        color = COUITheme.colorScheme.labelSecondary,
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }

    if (showAppsDialog) {
        PreviewAppsPickerDialog(
            initial = selectedPackages,
            isEn = isEn,
            onDismiss = { showAppsDialog = false },
            onApply = { chosen ->
                selectedPackages = chosen
                settings.sharedPrefs.edit().putString("ui_preview_apps", chosen.joinToString("|")).apply()
                preview.refresh()
                showAppsDialog = false
            },
        )
    }
}

internal fun readDesktopIcons(context: Context, packages: List<String>, limit: Int): List<PreviewIcons.Icon> {
    val fromLauncher = runCatching { PreviewIcons.read(context, packages) }.getOrNull().orEmpty()
    if (fromLauncher.isNotEmpty()) return fromLauncher.take(limit)
    return runCatching { PreviewIcons.readInstalled(context, packages, limit = limit) }.getOrNull().orEmpty()
}

private fun applyDesktopIconMaterial(
    context: Context,
    preview: GlassPreview,
    bundle: Bundle,
    preloadedTone: IconPalette.WallpaperTone? = null,
) {
    val working = Bundle(bundle)
    GlobalGlassSettings.apply(working)
    FeatureSections.apply(working)
    val systemDark = IconPalette.isSystemDark(context.applicationContext)
    val appearance = DesktopAppearance.read(working, systemDark)
    DesktopAppearance.apply(working, appearance, systemDark)

    fun readInt(key: String): Int =
        if (working.containsKey(key)) working.getInt(key) else SettingsDefaults.integer(key)

    fun readBool(key: String): Boolean =
        if (working.containsKey(key)) working.getBoolean(key) else SettingsDefaults.boolean(key)

    val nativeDark = if (working.containsKey(SettingsProvider.KEY_NATIVE_ICON_DARK)) {
        working.getBoolean(SettingsProvider.KEY_NATIVE_ICON_DARK)
    } else {
        systemDark
    }
    val iconDark = if (appearance.mode !in setOf(DesktopAppearance.Mode.MANUAL, DesktopAppearance.Mode.STOCK)) {
        appearance.iconDark(systemDark)
    } else {
        nativeDark
    }

    val wallpaperTone by lazy { preloadedTone ?: IconPalette.wallpaperTone(context) }
    val enabled = readBool(SettingsProvider.KEY_ENABLED) && working.getBoolean(FeatureSections.key("ICONS"), true)
    val tone = readBool(SettingsProvider.KEY_BLUR_TONE_ENABLED)
    val palette = if (!enabled) null else {
        val keys = SettingsProvider.colorKeys(iconDark)
        val clear = readInt(SettingsProvider.KEY_ICON_APPEARANCE) == 0
        val wallTone = wallpaperTone?.takeIf { !clear && readBool(IconPalette.FOLLOW_WALLPAPER) }
        IconPalette.from(
            readInt(SettingsProvider.KEY_COLOR_MODE),
            wallTone?.hue ?: readInt(keys[0]),
            wallTone?.saturationAt(readInt(keys[1])) ?: readInt(keys[1]),
            readInt(if (clear) SettingsProvider.KEY_CLEAR_BRIGHTNESS else keys[2]),
            iconDark,
            clear,
        ).withLogo(
            readBool("icon_logo_tint"),
            readInt("icon_logo_hue"),
            readInt("icon_logo_saturation"),
            readInt("icon_logo_brightness"),
        )
    }
    val saturation = if (tone) readInt(SettingsProvider.KEY_BLUR_SATURATION) else 100
    val vibrancy = if (tone) readInt(SettingsProvider.KEY_BLUR_VIBRANCY) else 0
    val base = GlassPreview.Material(
        enabled = enabled && readBool(SettingsProvider.KEY_BLUR_ENABLED),
        liquid = readInt(SettingsProvider.KEY_BLUR_STYLE) == 1,
        blur = readInt(SettingsProvider.KEY_BLUR_RADIUS),
        opacity = if (tone) readInt(SettingsProvider.KEY_BG_OPACITY) else 0,
        width = readInt(SettingsProvider.KEY_LIQUID_WIDTH),
        distortion = readInt(SettingsProvider.KEY_LIQUID_DISTORTION),
        dispersion = readInt(GlassDispersionSettings.ICONS),
        corner = 28,
        saturation = saturation,
        vibrancy = vibrancy,
        brightness = if (tone) readInt(SettingsProvider.KEY_BLUR_LIGHTENING) else 50,
        tiles = 3,
        iconPalette = palette?.copy(background = PlateTone.iconSaturation(palette.background, saturation, null)),
        backgroundFilter = palette?.let { IconBackdropFilter.create(vibrancy, it) },
        iconScale = readInt("launcher_icon_size"),
    )
    preview.configure(working, 0)
    preview.show(base)
}

private data class InstalledAppEntry(val pkg: String, val label: String)

@Composable
private fun PreviewAppsPickerDialog(
    initial: List<String>,
    isEn: Boolean,
    onDismiss: () -> Unit,
    onApply: (List<String>) -> Unit,
) {
    val context = LocalContext.current
    var selection by remember { mutableStateOf(initial.take(3)) }
    var query by remember { mutableStateOf(TextFieldValue()) }
    val entries by produceState<List<InstalledAppEntry>?>(null) {
        value = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .distinctBy { it.activityInfo.packageName }
                .map { InstalledAppEntry(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        }
    }

    val blur = panelBlur(MaterialBlurDefaults::dialog)
    OverlayDialog(
        show = true,
        title = if (isEn) "Preview apps" else "Приложения для предпросмотра",
        summary = if (isEn) "Pick up to 3 apps (${selection.size}/3)" else "Выберите до 3 приложений (${selection.size}/3)",
        backgroundModifier = blur?.backgroundModifier ?: Modifier,
        backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
        materialStroke = blur != null,
        renderInRootScaffold = false,
        onDismissRequest = onDismiss,
        onDismissFinished = {},
    ) {
        Column(Modifier.fillMaxWidth()) {
            TextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                backgroundMode = TextFieldMode.Rectangle,
                cornerRadius = 16.dp,
                label = if (isEn) "Search apps" else "Поиск приложений",
                singleLine = true,
            )
            BasicComponent(
                title = if (isEn) "Use desktop icons automatically" else "Брать иконки с рабочего стола",
                onClick = { selection = emptyList() },
            )
            val visible = remember(entries, query.text) {
                entries?.filter {
                    it.label.contains(query.text, true) || it.pkg.contains(query.text, true)
                }
            }
            val iconCache = remember { android.util.LruCache<String, ImageBitmap>(120) }
            LazyColumn(Modifier.fillMaxWidth().height(290.dp)) {
                if (visible == null) {
                    item {
                        Text(
                            if (isEn) "Loading apps…" else "Загрузка приложений…",
                            modifier = Modifier.padding(16.dp),
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                    }
                } else {
                    items(visible, key = { it.pkg }) { entry ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val cached = remember(entry.pkg) { iconCache.get(entry.pkg) }
                            val bmp by produceState<ImageBitmap?>(cached, entry.pkg) {
                                if (cached == null) {
                                    val decoded = withContext(Dispatchers.IO) {
                                        runCatching {
                                            context.packageManager.getApplicationIcon(entry.pkg).toBitmap(96, 96).asImageBitmap()
                                        }.getOrNull()
                                    }
                                    if (decoded != null) {
                                        iconCache.put(entry.pkg, decoded)
                                        value = decoded
                                    }
                                }
                            }
                            bmp?.let {
                                Image(it, null, Modifier.padding(end = 10.dp).size(32.dp))
                            }
                            Box(Modifier.weight(1f)) {
                                CheckboxPreference(
                                    title = entry.label,
                                    summary = entry.pkg,
                                    checked = entry.pkg in selection,
                                    enabled = entry.pkg in selection || selection.size < 3,
                                    onCheckedChange = { checked ->
                                        selection = if (checked) selection + entry.pkg else selection - entry.pkg
                                    },
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            DialogButtonBar(
                negative = DialogButtonBarAction(if (isEn) "Cancel" else "Отмена", onClick = onDismiss),
                positive = DialogButtonBarAction(if (isEn) "Apply" else "Применить", recommended = true, onClick = {
                    onApply(selection)
                }),
            )
        }
    }
}
