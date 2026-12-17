@file:OptIn(io.github.suqi8.coui.kmp.interfaces.ExperimentalScrollBarApi::class)

package com.cosmod.launcherglass.haptic

import android.provider.Settings
import androidx.activity.viewModels
import android.content.Context
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import com.cosmod.launcherglass.ui.SettingsProvider
import com.cosmod.launcherglass.ui.UiLanguage
import com.cosmod.launcherglass.ui.onextbox.ColorOs17MediaSeekBar
import com.cosmod.launcherglass.ui.onextbox.LocalChromeNativeBlurEnabled
import com.kostubet.cpi.design.CouiPageScaffold
import com.kostubet.cpi.design.CouiTopBarStyle
import com.kostubet.cpi.design.LocalCouiBlurEnabled
import com.kostubet.cpi.design.PageList
import com.kostubet.cpi.design.cpiColorScheme
import com.kostubet.cpi.design.isWideWindow
import com.kostubet.cpi.design.panelBlur
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.ButtonDefaults
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardDefaults
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.SegmentButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.basic.TextButton
import io.github.suqi8.coui.kmp.basic.TextField
import io.github.suqi8.coui.kmp.basic.TextFieldMode
import io.github.suqi8.coui.kmp.blur.MaterialBlurDefaults
import io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Add
import io.github.suqi8.coui.kmp.icon.extended.Delete
import io.github.suqi8.coui.kmp.icon.extended.Edit
import io.github.suqi8.coui.kmp.icon.extended.Folder
import io.github.suqi8.coui.kmp.icon.extended.Info
import io.github.suqi8.coui.kmp.icon.extended.Music
import io.github.suqi8.coui.kmp.icon.extended.Pause
import io.github.suqi8.coui.kmp.icon.extended.Play
import io.github.suqi8.coui.kmp.icon.extended.Redo
import io.github.suqi8.coui.kmp.icon.extended.Tune
import io.github.suqi8.coui.kmp.icon.extended.Undo
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.layout.DialogDefaults
import io.github.suqi8.coui.kmp.overlay.OverlayDialog
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.OverlayDropdownPreference
import io.github.suqi8.coui.kmp.preference.PreferenceCategory
import io.github.suqi8.coui.kmp.preference.PreferenceCategoryTitleType
import io.github.suqi8.coui.kmp.preference.SliderPreference
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

internal class PendingRingtone : androidx.lifecycle.ViewModel() {
    var project: HapticPattern? = null
}

class HapticStudioActivity : ComponentActivity() {
    private enum class Page { HOME, GENERATOR, EDITOR, LAB, LIBRARY, HARDWARE }
    private enum class EditorTool { POINTS, EFFECTS, RANGE, PATTERN }

    private sealed interface StudioDialog {
        data class AdaptImport(val imported: HapticPattern) : StudioDialog
        data object ResetPattern : StudioDialog
        data class CallBinding(val tag: String, val caption: String) : StudioDialog
        data class SaveName(val copy: Boolean, val initial: String) : StudioDialog
        data class NumberEdit(val title: String, val initial: Int, val range: IntRange, val onApply: (Int) -> Unit) : StudioDialog
        data class LibraryEntryAction(val entry: HapticLibrary.Entry) : StudioDialog
        data object RecordRhythm : StudioDialog
    }

    private lateinit var motor: HapticMotor
    private lateinit var player: HapticPreview
    private lateinit var store: HapticLibrary
    private val work = Executors.newSingleThreadExecutor()

    private var page by mutableStateOf(Page.HOME)
    private var editorTool by mutableStateOf(EditorTool.POINTS)
    private var activeDialog by mutableStateOf<StudioDialog?>(null)

    private var pattern by mutableStateOf(HapticPattern.empty("Новый паттерн"))
    private var original by mutableStateOf<HapticPattern?>(null)
    private var audio by mutableStateOf<Uri?>(null)
    private var waveform by mutableStateOf<HapticAnalysis.Track?>(null)
    private var ringtoneSource: HapticPreview.RingtoneSource? = null
    private var selectedId by mutableStateOf<String?>(null)
    private var entries by mutableStateOf<List<HapticLibrary.Entry>>(emptyList())
    private var style by mutableStateOf(HapticStyle.BALANCED)
    private var generator by mutableStateOf(HapticStyle.BALANCED.options())
    private var cursor by mutableIntStateOf(0)
    private var selected by mutableStateOf<Int?>(null)
    private var regionStart by mutableIntStateOf(0)
    private var regionEnd by mutableStateOf<Int?>(null)
    private var compare by mutableStateOf(false)
    private var previewAudio by mutableStateOf(true)
    private var channel by mutableStateOf(HapticChannel.AMPLITUDE)
    private var drawMode by mutableStateOf(HapticDrawMode.POINT)
    private var isPlaying by mutableStateOf(false)

    private var activeGraph: HapticTimeline? = null
    private var editorViewport: HapticTimeline.Viewport? = null
    private var dragBefore: HapticPattern? = null
    private val undo = ArrayDeque<HapticPattern>()
    private val redo = ArrayDeque<HapticPattern>()
    private var undoCount by mutableIntStateOf(0)
    private var redoCount by mutableIntStateOf(0)
    private var busy by mutableStateOf(false)

    private var slide by mutableStateOf(HapticSlide.INTENSITY)
    private var lastContinuousSlide by mutableStateOf(HapticSlide.INTENSITY)
    private var curve by mutableStateOf(HapticCurve.SMOOTH_STEP)
    private var adsr by mutableStateOf(HapticAdsr())
    private var labDuration by mutableIntStateOf(900)
    private var labStrength by mutableIntStateOf(70)
    private var labSharpness by mutableIntStateOf(65)
    private var labFrequency by mutableIntStateOf(50)
    private var labFrequencyEnd by mutableIntStateOf(80)
    private var labDensity by mutableIntStateOf(3)
    private var taps by mutableStateOf(HapticTapTrain())
    private var labLeadIn by mutableIntStateOf(0)
    private var labTail by mutableIntStateOf(0)
    private var tapTail by mutableIntStateOf(0)
    private var repeatLab by mutableStateOf(false)
    private var repeatTaps by mutableStateOf(false)
    private var labCursor by mutableIntStateOf(0)
    private var labFromEditor by mutableStateOf(false)

    private var callVibrationEnabled by mutableStateOf(false)
    private var callAdapterStatus by mutableStateOf<String?>(null)
    private var callBindings by mutableStateOf<Map<String, String>>(emptyMap())
    private var cachedLabKey: List<Any?>? = null
    private var cachedLabPattern: HapticPattern? = null

    private val ru get() = resources.configuration.locales[0].language == "ru"
    private fun t(en: String, russian: String) = if (ru) russian else en

    private val pendingTone by viewModels<PendingRingtone>()
    private var installingTone by mutableStateOf(false)
    private val writeSettings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val project = pendingTone.project ?: return@registerForActivityResult
        pendingTone.project = null
        if (Settings.System.canWrite(this)) applyTone(project)
        else message(t("Ringtone unchanged. System settings access was not granted.",
            "Рингтон не изменён. Нет разрешения менять системные настройки."))
    }
    private val chooseTone = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@registerForActivityResult
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        audio = uri
        changePattern(pattern.copy(audio = uri.toString(), ringtoneVibration = false))
        requestTone(pattern)
    }
    private val openAudio = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@registerForActivityResult
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        analyze(uri, false)
    }
    private val ringtonePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val uri = result.data?.let {
            IntentCompat.getParcelableExtra(it, RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
        } ?: return@registerForActivityResult
        val actual = if (RingtoneManager.isDefault(uri)) actualRingtone() else uri
        actual?.let(::importRingtone) ?: message(t("No system ringtone selected", "Системный рингтон не выбран"))
    }
    private val openPattern = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            task({ requireNotNull(contentResolver.openInputStream(it)).use { input -> HapticPatternCodec.read(input, false) } }) { imported ->
                val hz = imported.points.any { point -> point.hz > 0 }
                val pitch = imported.points.any { point -> point.pitch != 0f }
                if ((hz && motor.frequency == null) || (pitch && !motor.richTap)) {
                    activeDialog = StudioDialog.AdaptImport(imported)
                } else acceptImport(imported)
            }
        }
    }
    private var exportProject: HapticPattern? = null
    private val export = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val snapshot = exportProject ?: pattern
        exportProject = null
        if (uri != null) task({
            requireNotNull(contentResolver.openOutputStream(uri, "wt")).use {
                it.write(HapticPatternCodec.encode(snapshot, false).toByteArray(Charsets.UTF_8))
            }
        }) { message(t("Pattern exported", "Паттерн экспортирован")) }
    }

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(UiLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences(SettingsProvider.PREFS_NAME, MODE_PRIVATE)
        val themeSetting = prefs.getInt("ui_theme", 0)
        val materialEnabled = prefs.getBoolean("coloros_ui_effects", true)

        motor = HapticMotor(this)
        store = HapticLibrary(this)
        pattern = pendingTone.project ?: HapticPattern.empty(t("Untitled pattern", "Новый паттерн"))
        audio = pattern.audio?.let(Uri::parse)
        player = HapticPreview(
            this,
            motor,
            { ms ->
                if (page == Page.LAB) labCursor = ms else cursor = ms
                isPlaying = player.playing
                activeGraph?.let {
                    it.cursor = ms
                    if (page == Page.EDITOR && player.playing) it.follow(ms)
                }
            },
            {
                isPlaying = false
                message(t("Cannot play this selection", "Не удалось воспроизвести фрагмент"))
            },
        )
        refreshCallState()

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
        )
        window.isNavigationBarContrastEnforced = false

        setContent {
            val dark = when (themeSetting) {
                1 -> false
                2 -> true
                else -> isSystemInDarkTheme()
            }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            val colors = remember(dark) { cpiColorScheme(dark) }
            COUITheme(colors = colors) {
                CompositionLocalProvider(
                    LocalCouiBlurEnabled provides materialEnabled,
                    LocalCOUIMaterialEffectEnabled provides materialEnabled,
                    LocalChromeNativeBlurEnabled provides materialEnabled,
                ) {
                    HapticStudioScreen()
                }
            }
        }

        task(store::read) { entries = it }
    }

    override fun onStop() {
        player.stop()
        isPlaying = false
        super.onStop()
    }

    override fun onDestroy() {
        work.shutdownNow()
        super.onDestroy()
    }

    private fun refreshCallState() {
        callVibrationEnabled = HapticRingStore.enabled(this)
        callAdapterStatus = HapticRingStore.status(this)
        callBindings = mapOf(
            "default" to (HapticRingStore.bindingName(this, "default") ?: t("System", "Системная")),
            "sim1" to (HapticRingStore.bindingName(this, "sim1") ?: t("System", "Системная")),
            "sim2" to (HapticRingStore.bindingName(this, "sim2") ?: t("System", "Системная")),
        )
    }

    private fun navigateTo(next: Page) {
        if (page == Page.EDITOR) activeGraph?.let { editorViewport = it.viewport() }
        player.stop()
        isPlaying = false
        page = next
    }

    private fun navigateBack() {
        if (activeDialog != null) {
            activeDialog = null
            return
        }
        if (page == Page.HOME) {
            finish()
            return
        }
        if (page == Page.EDITOR) activeGraph?.let { editorViewport = it.viewport() }
        player.stop()
        isPlaying = false
        val destination = if (page == Page.LAB && labFromEditor) Page.EDITOR else Page.HOME
        labFromEditor = false
        page = destination
    }

    @Composable
    private fun HapticStudioScreen() {
        BackHandler(enabled = activeDialog != null || page != Page.HOME) {
            navigateBack()
        }
        val listStates = remember { Page.entries.associateWith { LazyListState() } }
        val accent = COUITheme.colorScheme.labelTheme
        val primaryText = COUITheme.colorScheme.labelPrimary
        CouiPageScaffold(
            title = title(page),
            onBack = ::navigateBack,
            topBarStyle = CouiTopBarStyle.Refreshed,
            wide = isWideWindow(),
            actions = {
                if (page == Page.EDITOR) {
                    TextButton(
                        text = t("Save", "Сохранить"),
                        onClick = { save(false) },
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        minHeight = 40.dp,
                        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                    )
                }
            },
        ) { chrome ->
            val currentListState = listStates.getValue(page)
            PageList(chrome, chrome.contentPadding, currentListState) {
                when (page) {
                    Page.HOME -> renderHome(primaryText, accent)
                    Page.GENERATOR -> renderGenerator()
                    Page.EDITOR -> renderEditor(primaryText, accent)
                    Page.LAB -> renderLab(primaryText, accent)
                    Page.LIBRARY -> renderLibrary()
                    Page.HARDWARE -> renderHardware()
                }
            }
            StudioDialogsHost()
        }
    }

    private fun androidx.compose.foundation.lazy.LazyListScope.studioCategory(title: String) {
        item(key = "cat-$title") {
            val colors = COUITheme.colorScheme
            PreferenceCategory(
                title = title,
                titleType = PreferenceCategoryTitleType.Medium,
                titleColor = if (colors.isDark) colors.labelTheme else Color(0xFF9D1825),
                insideMargin = PaddingValues(start = 26.dp, end = 26.dp, top = 7.dp, bottom = 9.dp),
            )
        }
    }

    private fun androidx.compose.foundation.lazy.LazyListScope.studioCard(
        key: String,
        insideMargin: PaddingValues = PaddingValues(0.dp),
        content: @Composable () -> Unit,
    ) {
        item(key = key) {
            val colors = COUITheme.colorScheme
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 18.dp),
            ) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 24.dp,
                    insideMargin = insideMargin,
                    colors = CardDefaults.defaultColors(color = colors.cardBackground),
                ) {
                    content()
                }
            }
        }
    }

    private fun androidx.compose.foundation.lazy.LazyListScope.renderHome(ink: Color, accent: Color) {
        studioCard("home-hero", insideMargin = PaddingValues(14.dp)) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            pattern.name,
                            style = COUITheme.textStyles.headlineXS,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${clock(pattern.length)} · ${pattern.points.size} " + t("points", "точек"),
                            style = COUITheme.textStyles.bodyS,
                            color = COUITheme.colorScheme.labelSecondary,
                        )
                    }
                    TextButton(
                        text = t("Edit", "Редактор"),
                        onClick = { navigateTo(Page.EDITOR) },
                        minHeight = 36.dp,
                        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                    )
                }
                Spacer(Modifier.height(10.dp))
                TimelineViewBox(
                    project = pattern,
                    editable = false,
                    positionProvider = { cursor },
                    heightDp = 136,
                    ink = ink,
                    accent = accent,
                    onSeek = ::seek,
                )
                Spacer(Modifier.height(8.dp))
                PlaybackControlsBar(
                    durationMs = pattern.length,
                    positionProvider = { cursor },
                    playing = isPlaying,
                    canUndo = false,
                    canRedo = false,
                    onPlayPause = ::toggleHomePlayPause,
                    onStop = {
                        player.stop()
                        isPlaying = false
                        seek(regionStart)
                    },
                    onSeek = ::seek,
                )
                Spacer(Modifier.height(6.dp))
                CardListGroup {
                    if (pattern.audio != null || original?.audio != null) {
                        item("home-play-audio") {
                            SwitchPreference(
                                title = t("Play audio with vibration", "Воспроизводить звук вместе с вибрацией"),
                                checked = previewAudio,
                                onCheckedChange = {
                                    player.stop()
                                    isPlaying = false
                                    previewAudio = it
                                },
                            )
                        }
                    }
                    item("home-loop") {
                        SwitchPreference(
                            title = t("Loop fragment", "Зациклить фрагмент"),
                            checked = pattern.repeat,
                            onCheckedChange = { changePattern(pattern.copy(repeat = it)) },
                        )
                    }
                    if (original != null) {
                        item("home-compare") {
                            SwitchPreference(
                                title = t("Compare with original", "Сравнить с оригиналом"),
                                checked = compare,
                                onCheckedChange = {
                                    player.stop()
                                    isPlaying = false
                                    compare = it
                                },
                            )
                        }
                    }
                }
            }
        }

        studioCategory(t("Studio", "Студия"))
        studioCard("home-studio-tools") {
            val tools = listOf(
                Triple(Page.GENERATOR, t("Create from audio or ringtone", "Создать из музыки или рингтона"), COUIIcons.Music),
                Triple(Page.EDITOR, t("Draw curve, edit points and effects", "Рисование кривой, точки и эффекты"), COUIIcons.Edit),
                Triple(Page.LAB, t("Slide, wave and click builder", "Конструктор слайдов, волн и щелчков"), COUIIcons.Tune),
                Triple(Page.LIBRARY, t("Saved patterns, import and export", "Сохранённые паттерны, импорт и экспорт"), COUIIcons.Folder),
                Triple(Page.HARDWARE, t("Vibrator & RichTap capabilities", "Параметры вибромотора и RichTap"), COUIIcons.Info),
            )
            CardListGroup {
                tools.forEach { (dest, sub, icon) ->
                    item(key = "tool-${dest.name}") {
                        ArrowPreference(
                            title = title(dest),
                            summary = sub,
                            startAction = {
                                Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = COUITheme.colorScheme.labelTheme)
                            },
                            onClick = { navigateTo(dest) },
                        )
                    }
                }
            }
        }

        studioCategory(t("Incoming calls", "Входящие звонки"))
        studioCard("home-calls") {
            val adapter = callAdapterStatus
            val adapterText = when (adapter) {
                "coloros17" -> t("ColorOS ringtone adapter loaded", "Адаптер звонков ColorOS загружен")
                "aosp" -> t("Android ringtone adapter loaded", "Адаптер звонков Android загружен")
                "unsupported" -> t("System ringtone vibration is preserved.", "На этой прошивке используется штатная вибрация.")
                else -> t("Enable Telecom in LSPosed.", "Включи область Telecom в LSPosed.")
            }
            CardListGroup {
                item("calls-install") { ApplyRingtoneButton() }
                item("calls-enable") {
                    SwitchPreference(
                        title = t("Use current vibration settings", "Использовать паттерны студии"),
                        checked = callVibrationEnabled,
                        onCheckedChange = {
                            HapticRingStore.enable(this@HapticStudioActivity, it)
                            callVibrationEnabled = it
                        },
                    )
                }
                item("calls-status") {
                    BasicComponent(
                        title = t("Connection", "Подключение"),
                        summary = adapterText,
                    )
                }
                val tags = listOf(
                    "default" to t("Default / matching ringtone", "По умолчанию / по рингтону"),
                    "sim1" to "SIM 1",
                    "sim2" to "SIM 2",
                )
                tags.forEach { (tag, caption) ->
                    item(key = "call-$tag") {
                        ArrowPreference(
                            title = caption,
                            summary = callBindings[tag],
                            onClick = { activeDialog = StudioDialog.CallBinding(tag, caption) },
                        )
                    }
                }
            }
        }
    }

    private fun androidx.compose.foundation.lazy.LazyListScope.renderGenerator() {
        studioCategory(t("Audio source", "Источник аудио"))
        studioCard("gen-source") {
            CardListGroup {
                item("gen-pick-audio") {
                    ArrowPreference(
                        title = t("Choose audio file", "Выбрать аудиофайл"),
                        onClick = { if (!busy) openAudio.launch(arrayOf("audio/*")) },
                    )
                }
                item("gen-pick-ringtone") {
                    ArrowPreference(
                        title = t("Import ringtone vibration", "Импортировать вибрацию рингтона"),
                        onClick = {
                            if (!busy) runCatching {
                                ringtonePicker.launch(Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_RINGTONE)
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                                    putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, audio)
                                })
                            }.onFailure { message(t("Ringtone picker unavailable", "Выбор рингтонов недоступен")) }
                        },
                    )
                }
                item("gen-current-ringtone") {
                    ArrowPreference(
                        title = t("Import current ringtone vibration", "Взять вибрацию текущего рингтона"),
                        onClick = {
                            if (!busy) actualRingtone()?.let(::importRingtone)
                                ?: message(t("No system ringtone selected", "Системный рингтон не выбран"))
                        },
                    )
                }
                waveform?.let { track ->
                    val tempo = track.bpm?.let { "$it BPM" } ?: t("Tempo not identified", "Темп не определён")
                    item("gen-analyzed") {
                        BasicComponent(
                            title = t("Audio analyzed", "Аудио проанализировано"),
                            summary = "${clock(track.length)} · $tempo",
                        )
                    }
                }
            }
        }

        if (audio != null) studioCard("gen-apply-tone") { ApplyRingtoneButton() }

        studioCategory(t("Generation", "Генерация"))
        studioCard("gen-style", insideMargin = PaddingValues(bottom = 12.dp)) {
            Column(Modifier.fillMaxWidth()) {
                OverlayDropdownPreference(
                    title = t("Generation style", "Стиль генерации"),
                    items = HapticStyle.entries.map(::styleName),
                    selectedIndex = style.ordinal,
                    renderInRootScaffold = false,
                    onSelectedIndexChange = {
                        style = HapticStyle.entries[it]
                        generator = style.options()
                    },
                )
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    TextButton(
                        text = if (busy) t("Analyzing…", "Анализ…") else t("Generate", "Сгенерировать"),
                        onClick = {
                            val source = audio ?: pattern.audio?.let(Uri::parse)
                            if (source == null) message(t("Choose audio first", "Сначала выбери аудио"))
                            else if (!busy) analyze(source, true)
                        },
                        enabled = !busy,
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        if (style != HapticStyle.TAPS) {
            studioCategory(t("Continuous vibration", "Непрерывная вибрация"))
            studioCard("gen-continuous") {
                CardListGroup {
                    item("g-sens") { IntSliderRow(t("Accent sensitivity", "Чувствительность к акцентам"), generator.sensitivity, 0, 100) { generator = generator.copy(sensitivity = it) } }
                    item("g-det") { IntSliderRow(t("Detail", "Детализация"), generator.detail, 0, 100) { generator = generator.copy(detail = it) } }
                    item("g-str") { IntSliderRow(t("Intensity", "Интенсивность"), generator.strength, 0, 100) { generator = generator.copy(strength = it) } }
                    item("g-smo") { IntSliderRow(t("Smoothness", "Плавность"), generator.smoothness, 0, 100) { generator = generator.copy(smoothness = it) } }
                    item("g-bas") { IntSliderRow(t("Bass emphasis", "Акцент на басах"), generator.bass, 0, 100) { generator = generator.copy(bass = it) } }
                    item("g-mel") { IntSliderRow(t("Melody sensitivity", "Чувствительность к мелодии"), generator.melody, 0, 100) { generator = generator.copy(melody = it) } }
                    item("g-imp") { IntSliderRow(t("Impulse length", "Длительность импульса"), generator.impulseMs, 25, 400, t(" ms", " мс")) { generator = generator.copy(impulseMs = it) } }
                    item("g-dyn") { IntSliderRow(t("Dynamics", "Динамика"), generator.dynamics, 0, 100) { generator = generator.copy(dynamics = it) } }
                }
            }
        }

        if (style == HapticStyle.TAPS || style == HapticStyle.MIXED) {
            studioCategory(t("Taps", "Постукивания"))
            studioCard("gen-taps") {
                CardListGroup {
                    item("gt-str") { IntSliderRow(t("Tap strength", "Сила удара"), generator.tapStrength, 0, 100) { generator = generator.copy(tapStrength = it) } }
                    item("gt-sens") { IntSliderRow(t("Tap sensitivity", "Чувствительность к ударам"), generator.tapSensitivity, 0, 100) { generator = generator.copy(tapSensitivity = it) } }
                }
            }
        }

        studioCategory(t("Synchronization", "Синхронизация"))
        studioCard("gen-sync") {
            CardListGroup {
                item("gs-rep") { IntSliderRow(t("Accent limit · per sec", "Предел акцентов · в сек"), generator.repetitions, 1, 16, "") { generator = generator.copy(repetitions = it) } }
                item("gs-noi") { IntSliderRow(t("Noise suppression", "Подавление слабых звуков"), generator.noise, 0, 100) { generator = generator.copy(noise = it) } }
                item("gs-off") {
                    IntSliderRow(
                        title = t("Sync offset", "Сдвиг синхронизации"),
                        value = pattern.offset,
                        min = -1500,
                        max = 1500,
                        suffix = t(" ms", " мс"),
                        commitOnRelease = true,
                    ) { changePattern(pattern.copy(offset = it)) }
                }
            }
        }
    }

    private fun androidx.compose.foundation.lazy.LazyListScope.renderEditor(ink: Color, accent: Color) {
        studioCard("ed-timeline", insideMargin = PaddingValues(14.dp)) {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    pattern.name,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    style = COUITheme.textStyles.headlineXS,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                TimelineViewBox(
                    project = pattern,
                    editable = true,
                    positionProvider = { cursor },
                    heightDp = 236,
                    ink = ink,
                    accent = accent,
                    onSeek = ::seek,
                )
                Spacer(Modifier.height(8.dp))
                val _u = undoCount
                val _r = redoCount
                PlaybackControlsBar(
                    durationMs = pattern.length,
                    positionProvider = { cursor },
                    playing = isPlaying,
                    canUndo = _u >= 0 && undo.isNotEmpty(),
                    canRedo = _r >= 0 && redo.isNotEmpty(),
                    onUndo = { restore(undo, redo) },
                    onRedo = { restore(redo, undo) },
                    onPlayPause = ::toggleHomePlayPause,
                    onStop = {
                        player.stop()
                        isPlaying = false
                        seek(regionStart)
                    },
                    onSeek = ::seek,
                )
            }
        }

        studioCard("ed-install-tone") { ApplyRingtoneButton() }

        item(key = "ed-segments") {
            val labels = listOf(
                t("Points", "Точки"),
                t("Effects", "Эффекты"),
                t("Range", "Фрагмент"),
                t("Mix", "Микс"),
            )
            SegmentButton(
                items = labels,
                selectedIndex = editorTool.ordinal,
                onSelectedIndexChange = { editorTool = EditorTool.entries[it] },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp),
            )
        }

        when (editorTool) {
            EditorTool.POINTS -> {
                studioCard("ed-points") {
                    val channels = availableChannels()
                    val point = selectedPoint()
                    CardListGroup {
                        if (channels.size > 1) {
                            item("ed-ch") {
                                OverlayDropdownPreference(
                                    title = t("Envelope", "Огибающая"),
                                    items = channels.map(::channelName),
                                    selectedIndex = channels.indexOf(channel).coerceAtLeast(0),
                                    renderInRootScaffold = false,
                                    onSelectedIndexChange = { channel = channels[it] },
                                )
                            }
                        }
                        item("ed-drawmode") {
                            OverlayDropdownPreference(
                                title = t("Timeline tool", "Инструмент"),
                                items = listOf(t("Navigate", "Навигация"), t("Edit points", "Точки"), t("Freehand", "Рисование кривой")),
                                selectedIndex = drawMode.ordinal,
                                renderInRootScaffold = false,
                                onSelectedIndexChange = {
                                    player.stop()
                                    isPlaying = false
                                    drawMode = HapticDrawMode.entries[it]
                                },
                            )
                        }
                        item("ed-point-info") {
                            BasicComponent(
                                title = t("Control point", "Контрольная точка"),
                                summary = point?.let { "${clock(it.ms)} · ${(it.amplitude * 100).roundToInt()}%" }
                                    ?: t("Tap the timeline to set the position.", "Коснись шкалы, чтобы выбрать время."),
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(
                            text = t("Add point", "Добавить точку"),
                            onClick = {
                                val time = pattern.sourceTimeAt(cursor)
                                changePattern(pattern.replace(pattern.sourcePoint(time)))
                                selected = time
                            },
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            text = t("Delete", "Удалить"),
                            enabled = point != null && point.ms in 1 until pattern.length,
                            onClick = {
                                point?.let {
                                    if (it.ms in 1 until pattern.length) {
                                        changePattern(pattern.copy(points = pattern.points.filterNot { p -> p.ms == it.ms }))
                                        selected = null
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (point != null) {
                        CardListGroup {
                            item("pt-amp") {
                                IntSliderRow(t("Amplitude", "Амплитуда"), (point.amplitude * 100).roundToInt(), 0, 100, "%", commitOnRelease = true) {
                                    editPoint(point.ms) { p -> p.copy(amplitude = it * .01f) }
                                }
                            }
                            if (motor.frequency != null) {
                                val range = frequencyLimits
                                item("pt-hz") {
                                    IntSliderRow(
                                        t("Frequency", "Частота"),
                                        point.hz.takeIf { it > 0 }?.roundToInt() ?: range.start.roundToInt(),
                                        range.start.roundToInt(),
                                        range.endInclusive.roundToInt(),
                                        t(" Hz", " Гц"),
                                        commitOnRelease = true,
                                    ) { editPoint(point.ms) { p -> p.copy(hz = it.toFloat()) } }
                                }
                            }
                            if (motor.richTap) {
                                item("pt-pitch") {
                                    IntSliderRow(t("RichTap frequency offset", "Относительная частота RichTap"), point.pitch.roundToInt(), -100, 100, "", commitOnRelease = true) {
                                        editPoint(point.ms) { p -> p.copy(pitch = it.toFloat()) }
                                    }
                                }
                            }
                            if (motor.envelope != null) {
                                item("pt-sharp") {
                                    IntSliderRow(t("Sharpness", "Резкость"), (point.sharpness * 100).roundToInt(), 0, 100, "%", commitOnRelease = true) {
                                        editPoint(point.ms) { p -> p.copy(sharpness = it * .01f) }
                                    }
                                }
                            }
                            item("pt-curve") {
                                OverlayDropdownPreference(
                                    title = t("Incoming curve", "Кривая перехода"),
                                    items = HapticCurve.entries.map(::curveName),
                                    selectedIndex = point.curve.ordinal,
                                    renderInRootScaffold = false,
                                    onSelectedIndexChange = { editPoint(point.ms) { p -> p.copy(curve = HapticCurve.entries[it]) } },
                                )
                            }
                            if (point.curve == HapticCurve.BEZIER) {
                                item("pt-b1") {
                                    IntSliderRow("Bézier 1", (point.bezierIn * 100).roundToInt(), 0, 100, "", commitOnRelease = true) {
                                        editPoint(point.ms) { p -> p.copy(bezierIn = it * .01f) }
                                    }
                                }
                                item("pt-b2") {
                                    IntSliderRow("Bézier 2", (point.bezierOut * 100).roundToInt(), 0, 100, "", commitOnRelease = true) {
                                        editPoint(point.ms) { p -> p.copy(bezierOut = it * .01f) }
                                    }
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            TextButton(t("Move", "Переместить"), onClick = { movePoint(point, false) }, modifier = Modifier.weight(1f))
                            TextButton(t("Duplicate", "Дублировать"), onClick = { movePoint(point, true) }, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
            EditorTool.EFFECTS -> {
                studioCard("ed-effects") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(
                            t("+ Click", "+ Щелчок"),
                            onClick = { addQuickEffect(HapticSlide.TAPS) },
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            t("+ Slide", "+ Слайд"),
                            onClick = { addQuickEffect(lastContinuousSlide) },
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    CardListGroup {
                        item("eff-rhythm") {
                            ArrowPreference(
                                title = t("Record a rhythm by tapping", "Настучать свой ритм"),
                                onClick = {
                                    player.stop(); isPlaying = false; activeDialog = StudioDialog.RecordRhythm
                                },
                            )
                        }
                        item("eff-slide") {
                            ArrowPreference(
                                title = t("Configure a slide", "Настроить слайд"),
                                onClick = { openLab(lastContinuousSlide) },
                            )
                        }
                        item("eff-taps") {
                            ArrowPreference(
                                title = t("Configure a sequence of clicks", "Настроить серию щелчков"),
                                onClick = { openLab(HapticSlide.TAPS) },
                            )
                        }
                        item("eff-gen") {
                            ArrowPreference(
                                title = t("Sync or import a ringtone", "Автосинхронизация и импорт рингтона"),
                                onClick = { navigateTo(Page.GENERATOR) },
                            )
                        }
                    }
                }
            }
            EditorTool.RANGE -> {
                studioCard("ed-range") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(t("Zoom out", "Меньше"), onClick = { activeGraph?.zoomBy(.5f) }, modifier = Modifier.weight(1f))
                        TextButton(t("Zoom in", "Крупнее"), onClick = { activeGraph?.zoomBy(2f) }, modifier = Modifier.weight(1f))
                    }
                    CardListGroup {
                        item("rng-pos") {
                            ArrowPreference(
                                title = t("Set exact position", "Задать точное время"),
                                summary = "$cursor ms",
                                onClick = {
                                    activeDialog = StudioDialog.NumberEdit(t("Position · ms", "Время · мс"), cursor, 0..pattern.length) {
                                        seek(it)
                                    }
                                },
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(t("Selection start", "Начало фрагмента"), onClick = {
                            regionStart = cursor.coerceAtMost((regionEnd ?: pattern.length) - 1)
                        }, modifier = Modifier.weight(1f))
                        TextButton(t("Selection end", "Конец фрагмента"), onClick = {
                            regionEnd = cursor.coerceAtLeast(regionStart + 1).coerceAtMost(pattern.length)
                        }, modifier = Modifier.weight(1f))
                    }
                    val range = regionEnd
                    if (range != null) {
                        CardListGroup {
                            item("rng-sel") {
                                BasicComponent(
                                    title = t("Selected fragment", "Выбранный фрагмент"),
                                    summary = "${clock(regionStart)} – ${clock(range)}",
                                )
                            }
                            item("rng-clear") {
                                BasicComponent(
                                    title = t("Clear selection", "Снять выделение"),
                                    onClick = { regionStart = 0; regionEnd = null },
                                )
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            TextButton(t("Move group", "Переместить группу"), onClick = { transferGroup(false) }, modifier = Modifier.weight(1f))
                            TextButton(t("Copy group", "Копировать группу"), onClick = { transferGroup(true) }, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
            EditorTool.PATTERN -> {
                studioCard("ed-mix") {
                    CardListGroup {
                        if (pattern.audio != null || original?.audio != null) {
                            item("mix-audio") {
                                SwitchPreference(
                                    title = t("Play audio with vibration", "Воспроизводить звук вместе с вибрацией"),
                                    checked = previewAudio,
                                    onCheckedChange = { player.stop(); isPlaying = false; previewAudio = it },
                                )
                            }
                        }
                        item("mix-loop") {
                            SwitchPreference(
                                title = t("Loop fragment", "Зациклить фрагмент"),
                                checked = pattern.repeat,
                                onCheckedChange = { changePattern(pattern.copy(repeat = it)) },
                            )
                        }
                        if (original != null) {
                            item("mix-compare") {
                                SwitchPreference(
                                    title = t("Compare with original", "Сравнить с оригиналом"),
                                    checked = compare,
                                    onCheckedChange = { player.stop(); isPlaying = false; compare = it },
                                )
                            }
                        }
                        item("mix-int") {
                            IntSliderRow(t("Global intensity", "Общая интенсивность"), pattern.intensity, 0, 150, "%", commitOnRelease = true) {
                                changePattern(pattern.copy(intensity = it))
                            }
                        }
                        if (pattern.audio != null) {
                            item("mix-off") {
                                IntSliderRow(t("Sync offset", "Сдвиг синхронизации"), pattern.offset, -1500, 1500, t(" ms", " мс"), commitOnRelease = true) {
                                    changePattern(pattern.copy(offset = it))
                                }
                            }
                        }
                        item("mix-fi") {
                            IntSliderRow(t("Fade in", "Плавное появление"), pattern.fadeIn, 0, 5000, t(" ms", " мс"), commitOnRelease = true) {
                                changePattern(pattern.copy(fadeIn = it))
                            }
                        }
                        item("mix-fo") {
                            IntSliderRow(t("Fade out", "Плавное затухание"), pattern.fadeOut, 0, 5000, t(" ms", " мс"), commitOnRelease = true) {
                                changePattern(pattern.copy(fadeOut = it))
                            }
                        }
                        item("mix-len") {
                            ArrowPreference(
                                title = t("Duration · ms", "Длительность · мс"),
                                summary = "${pattern.length}",
                                onClick = {
                                    activeDialog = StudioDialog.NumberEdit(t("Duration · ms", "Длительность · мс"), pattern.length, 80..MAX_TRACK_MS) { length ->
                                        val points = pattern.points.filter { it.ms < length && it.ms != pattern.length }
                                        changePattern(pattern.copy(length = length, points = points + HapticPoint(length, 0f)))
                                    }
                                },
                            )
                        }
                        item("mix-reset") {
                            BasicComponent(
                                title = t("Reset pattern", "Сбросить паттерн"),
                                onClick = { activeDialog = StudioDialog.ResetPattern },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun androidx.compose.foundation.lazy.LazyListScope.renderLab(ink: Color, accent: Color) {
        val types = HapticSlide.entries.filter {
            (it != HapticSlide.FREQUENCY || motor.frequency != null || motor.richTap) &&
                (it != HapticSlide.SHARPNESS || motor.envelope != null)
        }
        val currentLabPattern = labPattern()
        val length = labLength

        studioCard("lab-preview", insideMargin = PaddingValues(14.dp)) {
            Column(Modifier.fillMaxWidth()) {
                OverlayDropdownPreference(
                    title = t("Effect", "Эффект"),
                    items = types.map(::slideName),
                    selectedIndex = types.indexOf(slide).coerceAtLeast(0),
                    renderInRootScaffold = false,
                    onSelectedIndexChange = { idx ->
                        player.stop()
                        isPlaying = false
                        labCursor = 0
                        slide = types[idx]
                        if (slide != HapticSlide.TAPS) lastContinuousSlide = slide
                    },
                )
                Spacer(Modifier.height(6.dp))
                TimelineViewBox(
                    project = currentLabPattern,
                    editable = false,
                    positionProvider = { labCursor },
                    heightDp = 166,
                    ink = ink,
                    accent = accent,
                    onSeek = ::seekLab,
                )
                Spacer(Modifier.height(8.dp))
                PlaybackControlsBar(
                    durationMs = length,
                    positionProvider = { labCursor },
                    playing = isPlaying,
                    canUndo = false,
                    canRedo = false,
                    onPlayPause = {
                        if (isPlaying) {
                            player.pause()
                            labCursor = player.position
                            isPlaying = false
                        } else if (!player.resume()) {
                            val repeat = if (slide == HapticSlide.TAPS) repeatTaps else repeatLab
                            isPlaying = true
                            player.play(currentLabPattern, null, labCursor.takeIf { it < currentLabPattern.length } ?: 0, currentLabPattern.length, repeat, 0)
                        } else {
                            isPlaying = true
                        }
                    },
                    onStop = { player.stop(); isPlaying = false; seekLab(0) },
                    onSeek = ::seekLab,
                )
                SwitchPreference(
                    title = t("Repeat preview", "Повторять предпросмотр"),
                    checked = if (slide == HapticSlide.TAPS) repeatTaps else repeatLab,
                    onCheckedChange = {
                        player.stop()
                        isPlaying = false
                        if (slide == HapticSlide.TAPS) repeatTaps = it else repeatLab = it
                    },
                )
                Box(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                    TextButton(
                        text = t("Insert at cursor", "Вставить в дорожку"),
                        onClick = {
                            val project = labPattern()
                            val updated = pattern.insertEffect(cursor, project)
                            if (updated == null) message(t("Pattern limit reached", "Достигнут предел длины или числа точек"))
                            else {
                                val end = (cursor + project.length).coerceAtMost(updated.length)
                                changePattern(updated)
                                labFromEditor = false
                                resetSelection()
                                cursor = end
                                navigateTo(Page.EDITOR)
                            }
                        },
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        studioCategory(if (slide == HapticSlide.TAPS) t("Tap settings", "Настройки постукиваний") else t("Slide settings", "Настройки слайда"))
        studioCard("lab-settings") {
            val ms = t(" ms", " мс")
            CardListGroup {
                if (slide == HapticSlide.TAPS) {
                    item("lt-mode") {
                        OverlayDropdownPreference(
                            title = t("Tap output", "Тип постукивания"),
                            items = listOf(t("System click", "Штатный щелчок"), t("Custom pulse", "Настраиваемый импульс")),
                            selectedIndex = if (taps.customPulse) 1 else 0,
                            renderInRootScaffold = false,
                            onSelectedIndexChange = {
                                player.stop(); isPlaying = false
                                taps = taps.copy(customPulse = it == 1)
                            },
                        )
                    }
                    item("lt-cnt") { IntSliderRow(t("Number of taps", "Количество ударов"), taps.count, 1, 16, "") { stopLabAndApply { taps = taps.copy(count = it) } } }
                    item("lt-f") { IntSliderRow(t("First tap strength", "Сила первого удара"), taps.firstStrength, 0, 100) { stopLabAndApply { taps = taps.copy(firstStrength = it) } } }
                    if (taps.count > 1) {
                        item("lt-l") { IntSliderRow(t("Last tap strength", "Сила последнего удара"), taps.lastStrength, 0, 100) { stopLabAndApply { taps = taps.copy(lastStrength = it) } } }
                    }
                    item("lt-spc") { IntSliderRow(t("Interval", "Интервал"), taps.spacing, 80, 900, ms) { stopLabAndApply { taps = taps.copy(spacing = it) } } }
                    item("lt-del") { IntSliderRow(t("Start delay", "Пауза перед первым ударом"), taps.delay, 0, 1500, ms) { stopLabAndApply { taps = taps.copy(delay = it) } } }
                    item("lt-sw") { IntSliderRow(t("Alternating intervals", "Чередование интервалов"), taps.swing, 0, 35) { stopLabAndApply { taps = taps.copy(swing = it) } } }
                    if (taps.customPulse) {
                        item("lt-pw") { IntSliderRow(t("Pulse width", "Длительность удара"), taps.pulseWidth, 12, 44, ms) { stopLabAndApply { taps = taps.copy(pulseWidth = it) } } }
                    }
                } else {
                    item("ls-amp") { IntSliderRow(t("Amplitude", "Амплитуда"), labStrength, 0, 100) { stopLabAndApply { labStrength = it } } }
                    item("ls-dur") { IntSliderRow(t("Duration", "Длительность"), labDuration, 80, 5000, ms) { stopLabAndApply { labDuration = it } } }
                    item("ls-lead") { IntSliderRow(t("Start delay", "Пауза перед эффектом"), labLeadIn, 0, 1500, ms) { stopLabAndApply { labLeadIn = it } } }
                    item("ls-atk") { IntSliderRow(t("Attack", "Нарастание"), adsr.attack, 1, 2000, ms) { stopLabAndApply { adsr = adsr.copy(attack = it) } } }
                    item("ls-dec") { IntSliderRow(t("Decay", "Начальное затухание"), adsr.decay, 1, 2000, ms) { stopLabAndApply { adsr = adsr.copy(decay = it) } } }
                    item("ls-sus") { IntSliderRow(t("Sustain", "Уровень удержания"), adsr.sustain, 0, 100) { stopLabAndApply { adsr = adsr.copy(sustain = it) } } }
                    item("ls-rel") { IntSliderRow(t("Release", "Окончательное затухание"), adsr.release, 1, 2000, ms) { stopLabAndApply { adsr = adsr.copy(release = it) } } }
                    if (slide == HapticSlide.WAVE || slide == HapticSlide.PULSE_FLOW) {
                        item("ls-den") { IntSliderRow(t("Rhythm density", "Плотность ритма"), labDensity, 1, 8, "") { stopLabAndApply { labDensity = it } } }
                    }
                    if (motor.envelope != null) {
                        item("ls-sh") { IntSliderRow(t("Sharpness", "Резкость"), labSharpness, 0, 100) { stopLabAndApply { labSharpness = it } } }
                    }
                    if (motor.richTap || motor.frequency != null) {
                        item("ls-f0") { IntSliderRow(t("Start frequency position", "Начальная позиция частоты"), labFrequency, 0, 100) { stopLabAndApply { labFrequency = it } } }
                        if (slide == HapticSlide.FREQUENCY) {
                            item("ls-f1") { IntSliderRow(t("End frequency position", "Конечная позиция частоты"), labFrequencyEnd, 0, 100) { stopLabAndApply { labFrequencyEnd = it } } }
                        }
                    }
                    item("ls-curve") {
                        OverlayDropdownPreference(
                            title = t("Transition smoothing", "Плавность перехода"),
                            items = HapticCurve.entries.map(::curveName),
                            selectedIndex = curve.ordinal,
                            renderInRootScaffold = false,
                            onSelectedIndexChange = { stopLabAndApply { curve = HapticCurve.entries[it] } },
                        )
                    }
                }
                item("lab-tail") {
                    IntSliderRow(
                        title = t("End pause", "Пауза после эффекта"),
                        value = if (slide == HapticSlide.TAPS) tapTail else labTail,
                        min = 0,
                        max = 2000,
                        suffix = ms,
                    ) { stopLabAndApply { if (slide == HapticSlide.TAPS) tapTail = it else labTail = it } }
                }
                item("lab-reset") {
                    BasicComponent(title = t("Reset effect settings", "Сбросить настройки эффекта"), onClick = ::resetLab)
                }
            }
        }
    }

    private fun stopLabAndApply(block: () -> Unit) {
        player.stop()
        isPlaying = false
        block()
        labCursor = labCursor.coerceIn(0, labLength)
    }

    private fun androidx.compose.foundation.lazy.LazyListScope.renderLibrary() {
        studioCategory(t("Current pattern", "Текущий паттерн"))
        studioCard("lib-current") {
            CardListGroup {
                item("lib-apply-tone") { ApplyRingtoneButton() }
                item("lib-cur-info") {
                    BasicComponent(title = pattern.name, summary = "${clock(pattern.length)} · ${pattern.points.size} " + t("points", "точек"))
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(t("New", "Новый"), onClick = { acceptImport(HapticPattern.empty(t("Untitled pattern", "Новый паттерн"))) }, modifier = Modifier.weight(1f))
                    TextButton(t("Save", "Сохранить"), onClick = { save(false) }, colors = ButtonDefaults.textButtonColorsPrimary(), modifier = Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(t("Rename", "Переименовать"), onClick = { save(false) }, modifier = Modifier.weight(1f))
                    TextButton(t("Duplicate", "Дублировать"), onClick = { save(true) }, modifier = Modifier.weight(1f))
                }
            }
        }

        studioCategory(t("Transfer", "Перенос"))
        studioCard("lib-transfer") {
            CardListGroup {
                item("lib-imp") {
                    ArrowPreference(
                        title = t("Import pattern", "Импортировать паттерн"),
                        onClick = {
                            if (!busy) openPattern.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                        },
                    )
                }
                item("lib-exp") {
                    ArrowPreference(
                        title = t("Export pattern", "Экспортировать паттерн"),
                        onClick = {
                            exportProject = pattern
                            val fileName = pattern.name.replace(Regex("[^\\p{L}\\p{N} _.-]"), "_").trim().trim('.').ifEmpty { "haptic" }
                            export.launch("$fileName.cpi-haptic.json")
                        },
                    )
                }
            }
        }

        studioCategory(t("Saved patterns", "Сохранённые паттерны"))
        studioCard("lib-saved") {
            if (entries.isEmpty()) {
                BasicComponent(
                    title = t("Library is empty", "Библиотека пуста"),
                    summary = t("Save the current pattern to add it here.", "Сохрани текущий паттерн, чтобы добавить его сюда."),
                )
            } else {
                CardListGroup {
                    entries.forEach { entry ->
                        item(key = "entry-${entry.id}") {
                            ArrowPreference(
                                title = entry.pattern.name,
                                summary = if (selectedId == entry.id) t("Current", "Текущий") else clock(entry.pattern.length),
                                onClick = { activeDialog = StudioDialog.LibraryEntryAction(entry) },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun androidx.compose.foundation.lazy.LazyListScope.renderHardware() {
        val hardware = motor.envelope
        val tier = when {
            !motor.present -> t("No vibrator", "Вибромотор недоступен")
            motor.frequency != null || motor.richTap -> "Pro Haptics"
            motor.amplitude || motor.primitives > 0 || hardware != null -> "Advanced Haptics"
            else -> "Basic Haptics"
        }
        studioCard("hw-info") {
            fun status(value: Boolean) = if (value) t("Available", "Доступно") else t("Unavailable", "Недоступно")
            CardListGroup {
                item("hw-tier") { BasicComponent(title = t("Hardware level", "Возможности устройства"), summary = tier) }
                item("hw-amp") { BasicComponent(title = t("Amplitude control", "Управление амплитудой"), summary = status(motor.amplitude)) }
                item("hw-prim") { BasicComponent(title = t("Native primitives", "Штатные примитивы"), summary = "${motor.primitives} / 8") }
                item("hw-pwle") {
                    BasicComponent(
                        title = "Android PWLE",
                        summary = hardware?.let { "${it.points} · ${it.minimum}–${it.maximum} ms" } ?: status(false),
                    )
                }
                item("hw-freq") {
                    BasicComponent(
                        title = t("Frequency range", "Диапазон частот"),
                        summary = motor.frequency?.let { "${it.start.roundToInt()}–${it.endInclusive.roundToInt()} Hz" } ?: status(false),
                    )
                }
                item("hw-rt") {
                    BasicComponent(
                        title = "RichTap HE 2.0",
                        summary = if (motor.richTap) t("Vendor reports support. Tuning is relative.", "Драйвер сообщает о поддержке. Шкала частоты относительная.") else status(false),
                    )
                }
            }
        }
    }

    @Composable
    private fun TimelineViewBox(
        project: HapticPattern,
        editable: Boolean,
        positionProvider: () -> Int,
        heightDp: Int,
        ink: Color,
        accent: Color,
        onSeek: (Int) -> Unit,
    ) {
        val inkArgb = ink.toArgb()
        val accentArgb = accent.toArgb()
        val activeSource = if (editable && project.audio == audio?.toString()) waveform else null
        val activeChannel = if (editable) channel else HapticChannel.AMPLITUDE
        val activeLimits = channelLimits(activeChannel)
        val activeSelected = if (editable) selected else null
        val activeMode = if (editable) drawMode else HapticDrawMode.NAVIGATE
        val aLabel = t("Audio", "Звук")
        val hLabel = t("Vibration", "Вибрация")
        var graphView by remember { mutableStateOf<HapticTimeline?>(null) }
        DisposableEffect(editable) {
            onDispose {
                val v = graphView
                if (editable && v != null) editorViewport = v.viewport()
                if (activeGraph === v) activeGraph = null
            }
        }
        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .height(heightDp.dp)
                .clip(RoundedCornerShape(14.dp)),
            factory = { ctx ->
                HapticTimeline(
                    context = ctx,
                    ink = inkArgb,
                    accent = accentArgb,
                    change = ::onTimelineStroke,
                    seek = onSeek,
                    cancelChange = ::onTimelineCancel,
                    dragPoint = ::onTimelineDragPoint,
                ).apply {
                    pattern = project
                    editorLanes = editable
                    audioLabel = aLabel
                    hapticLabel = hLabel
                    source = activeSource
                    channel = activeChannel
                    limits = activeLimits
                    selected = activeSelected
                    cursor = positionProvider()
                    drawMode = activeMode
                    if (editable) restoreViewport(editorViewport)
                    graphView = this
                    activeGraph = this
                }
            },
            update = { view ->
                graphView = view
                activeGraph = view
                if (view.pattern != project) view.pattern = project
                if (view.editorLanes != editable) view.editorLanes = editable
                if (view.source !== activeSource) view.source = activeSource
                if (view.channel != activeChannel) view.channel = activeChannel
                if (view.limits != activeLimits) view.limits = activeLimits
                if (view.selected != activeSelected) view.selected = activeSelected
                if (!isPlaying) {
                    val pos = positionProvider()
                    if (view.cursor != pos) view.cursor = pos
                }
                view.drawMode = activeMode
            },
        )
    }

    @Composable
    private fun PlaybackControlsBar(
        durationMs: Int,
        positionProvider: () -> Int,
        playing: Boolean,
        canUndo: Boolean,
        canRedo: Boolean,
        onUndo: () -> Unit = {},
        onRedo: () -> Unit = {},
        onPlayPause: () -> Unit,
        onStop: () -> Unit,
        onSeek: (Int) -> Unit,
    ) {
        val safeMax = durationMs.coerceAtLeast(1).toFloat()
        var scrubbing by remember { mutableFloatStateOf(-1f) }
        val shownPos = if (scrubbing >= 0f) scrubbing.roundToInt() else positionProvider().coerceIn(0, durationMs)
        Column(Modifier.fillMaxWidth().graphicsLayer { clip = false }) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp)
                    .graphicsLayer { clip = false },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    clock(shownPos),
                    style = COUITheme.textStyles.bodyS.copy(fontFeatureSettings = "tnum"),
                    color = COUITheme.colorScheme.labelSecondary,
                    maxLines = 1,
                    softWrap = false,
                )
                ColorOs17MediaSeekBar(
                    value = shownPos.toFloat().coerceIn(0f, safeMax),
                    onValueChange = { scrubbing = it },
                    onValueChangeFinished = {
                        if (scrubbing >= 0f) {
                            onSeek(scrubbing.roundToInt().coerceIn(0, durationMs))
                            scrubbing = -1f
                        }
                    },
                    valueRange = 0f..safeMax,
                    playing = playing,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    clock(durationMs),
                    style = COUITheme.textStyles.bodyS.copy(fontFeatureSettings = "tnum"),
                    color = COUITheme.colorScheme.labelSecondary,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(onClick = onPlayPause, minWidth = 42.dp, minHeight = 42.dp, material = false) {
                        Icon(
                            if (playing) COUIIcons.Pause else COUIIcons.Play,
                            contentDescription = if (playing) t("Pause", "Пауза") else t("Play", "Воспроизвести"),
                            modifier = Modifier.size(22.dp),
                            tint = COUITheme.colorScheme.labelTheme,
                        )
                    }
                    IconButton(onClick = onStop, minWidth = 42.dp, minHeight = 42.dp, material = false) {
                        Icon(
                            StopGlyph,
                            contentDescription = t("Stop", "Остановить"),
                            modifier = Modifier.size(20.dp),
                            tint = COUITheme.colorScheme.labelSecondary,
                        )
                    }
                }
                if (canUndo || canRedo) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(onClick = onUndo, enabled = canUndo, minWidth = 40.dp, minHeight = 40.dp, material = false) {
                            Icon(COUIIcons.Undo, t("Undo", "Назад"), Modifier.size(20.dp),
                                tint = if (canUndo) COUITheme.colorScheme.labelPrimary else COUITheme.colorScheme.labelTertiary)
                        }
                        IconButton(onClick = onRedo, enabled = canRedo, minWidth = 40.dp, minHeight = 40.dp, material = false) {
                            Icon(COUIIcons.Redo, t("Redo", "Вперёд"), Modifier.size(20.dp),
                                tint = if (canRedo) COUITheme.colorScheme.labelPrimary else COUITheme.colorScheme.labelTertiary)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun IntSliderRow(
        title: String,
        value: Int,
        min: Int,
        max: Int,
        suffix: String = "%",
        commitOnRelease: Boolean = false,
        onCommit: (Int) -> Unit,
    ) {
        if (max <= min) return
        var dragging by remember(value) { mutableStateOf<Float?>(null) }
        val shown = (dragging ?: value.toFloat()).roundToInt().coerceIn(min, max)
        val readout = if (suffix.isEmpty()) "$shown" else "$shown$suffix"
        SliderPreference(
            value = shown.toFloat(),
            onValueChange = { next ->
                dragging = next
                if (!commitOnRelease) onCommit(next.roundToInt().coerceIn(min, max))
            },
            onValueChangeFinished = {
                dragging?.let { fin ->
                    onCommit(fin.roundToInt().coerceIn(min, max))
                    dragging = null
                }
            },
            title = title,
            valueRange = min.toFloat()..max.toFloat(),
            material = false,
            endActions = {
                Text(
                    readout,
                    color = COUITheme.colorScheme.labelSecondary,
                    style = COUITheme.textStyles.bodyS.copy(fontFeatureSettings = "tnum"),
                    textAlign = TextAlign.End,
                    maxLines = 1,
                )
            },
        )
    }

    @Composable
    private fun StudioDialogsHost() {
        val dlg = activeDialog ?: return
        val blur = panelBlur(MaterialBlurDefaults::dialog)
        when (dlg) {
            is StudioDialog.AdaptImport -> {
                OverlayDialog(
                    show = true,
                    title = t("Adapt imported pattern?", "Адаптировать паттерн?"),
                    summary = t(
                        "Hardware frequency data will be removed. The amplitude curve will be kept.",
                        "Частотные параметры будут удалены. Кривая амплитуды сохранится.",
                    ),
                    backgroundModifier = blur?.backgroundModifier ?: Modifier,
                    backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                    materialStroke = blur != null,
                    renderInRootScaffold = false,
                    onDismissRequest = { activeDialog = null },
                    onDismissFinished = {},
                ) {
                    DialogButtonBar(
                        negative = DialogButtonBarAction(t("Open as is", "Открыть как есть")) {
                            activeDialog = null
                            acceptImport(dlg.imported)
                        },
                        positive = DialogButtonBarAction(t("Adapt", "Адаптировать"), recommended = true) {
                            activeDialog = null
                            acceptImport(dlg.imported.copy(points = dlg.imported.points.map {
                                it.copy(
                                    hz = if (motor.frequency == null) 0f else it.hz,
                                    pitch = if (!motor.richTap) 0f else it.pitch,
                                )
                            }))
                        },
                    )
                }
            }
            is StudioDialog.ResetPattern -> {
                OverlayDialog(
                    show = true,
                    title = t("Reset pattern?", "Сбросить паттерн?"),
                    summary = t(
                        "The vibration track and its adjustments will be cleared. The audio source and length will be kept.",
                        "Дорожка вибрации и её настройки будут сброшены. Звук и длительность сохранятся.",
                    ),
                    backgroundModifier = blur?.backgroundModifier ?: Modifier,
                    backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                    materialStroke = blur != null,
                    renderInRootScaffold = false,
                    onDismissRequest = { activeDialog = null },
                    onDismissFinished = {},
                ) {
                    DialogButtonBar(
                        negative = DialogButtonBarAction(t("Cancel", "Отмена")) { activeDialog = null },
                        positive = DialogButtonBarAction(t("Reset", "Сбросить"), recommended = true) {
                            activeDialog = null
                            compare = false
                            changePattern(pattern.resetVibration())
                            resetSelection()
                            cursor = 0
                            style = HapticStyle.BALANCED
                            generator = style.options()
                        },
                    )
                }
            }
            is StudioDialog.CallBinding -> {
                OverlayDialog(
                    show = true,
                    title = "${dlg.caption} · ${t("Call vibration", "Вибрация звонка")}",
                    backgroundModifier = blur?.backgroundModifier ?: Modifier,
                    backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                    materialStroke = blur != null,
                    renderInRootScaffold = false,
                    onDismissRequest = { activeDialog = null },
                    onDismissFinished = {},
                ) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CardListGroup {
                            item("cb-cur") {
                                BasicComponent(
                                    title = t("Use current pattern", "Использовать текущий"),
                                    onClick = {
                                        activeDialog = null
                                        val snapshot = pattern
                                        task({
                                            val effect = HapticWaveform.sample(snapshot, 0, snapshot.length, motor.amplitude)
                                            HapticRingStore.put(this@HapticStudioActivity, dlg.tag, snapshot, effect)
                                        }) { refreshCallState() }
                                    },
                                )
                            }
                            item("cb-any") {
                                BasicComponent(
                                    title = t("Use current for any ringtone", "Текущий для любого рингтона"),
                                    onClick = {
                                        activeDialog = null
                                        val snapshot = pattern.copy(audio = null)
                                        task({
                                            val effect = HapticWaveform.sample(snapshot, 0, snapshot.length, motor.amplitude)
                                            HapticRingStore.put(this@HapticStudioActivity, dlg.tag, snapshot, effect)
                                        }) { refreshCallState() }
                                    },
                                )
                            }
                            item("cb-sys") {
                                BasicComponent(
                                    title = t("Restore system vibration", "Вернуть штатную вибрацию"),
                                    onClick = {
                                        activeDialog = null
                                        HapticRingStore.put(this@HapticStudioActivity, dlg.tag, null)
                                        refreshCallState()
                                    },
                                )
                            }
                        }
                        DialogButtonBar(negative = null, positive = DialogButtonBarAction(t("Close", "Закрыть")) { activeDialog = null })
                    }
                }
            }
            is StudioDialog.LibraryEntryAction -> {
                OverlayDialog(
                    show = true,
                    title = dlg.entry.pattern.name,
                    summary = clock(dlg.entry.pattern.length),
                    backgroundModifier = blur?.backgroundModifier ?: Modifier,
                    backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                    materialStroke = blur != null,
                    renderInRootScaffold = false,
                    onDismissRequest = { activeDialog = null },
                    onDismissFinished = {},
                ) {
                    DialogButtonBar(
                        negative = DialogButtonBarAction(t("Remove", "Удалить")) {
                            activeDialog = null
                            task({ store.delete(dlg.entry.id); store.read() }) { updated ->
                                entries = updated
                                if (selectedId == dlg.entry.id) selectedId = null
                            }
                        },
                        positive = DialogButtonBarAction(t("Open", "Открыть"), recommended = true) {
                            activeDialog = null
                            acceptImport(dlg.entry.pattern, dlg.entry.id)
                        },
                    )
                }
            }
            is StudioDialog.SaveName -> {
                var field by remember(dlg) { mutableStateOf(TextFieldValue(dlg.initial)) }
                var error by remember(dlg) { mutableStateOf(false) }
                OverlayDialog(
                    show = true,
                    title = t("Pattern name", "Название паттерна"),
                    backgroundModifier = blur?.backgroundModifier ?: Modifier,
                    backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                    materialStroke = blur != null,
                    renderInRootScaffold = false,
                    onDismissRequest = { activeDialog = null },
                    onDismissFinished = {},
                ) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextField(
                            value = field,
                            onValueChange = { if (it.text.length <= 80) { field = it; error = false } },
                            modifier = Modifier.fillMaxWidth(),
                            backgroundMode = TextFieldMode.Rectangle,
                            cornerRadius = 16.dp,
                            label = if (error) t("Check the value", "Проверь название") else t("Pattern name", "Название паттерна"),
                            singleLine = true,
                        )
                        DialogButtonBar(
                            negative = DialogButtonBarAction(t("Cancel", "Отмена")) { activeDialog = null },
                            positive = DialogButtonBarAction(t("Apply", "Применить"), recommended = true) {
                                val trimmed = field.text.trim()
                                if (trimmed.isEmpty()) {
                                    error = true
                                } else {
                                    activeDialog = null
                                    val snapshot = pattern.copy(name = trimmed)
                                    val id = if (dlg.copy) null else selectedId
                                    task({ store.save(snapshot, id) to store.read() }) { (saved, list) ->
                                        selectedId = saved.id
                                        pattern = saved.pattern
                                        entries = list
                                        message(t("Pattern saved", "Паттерн сохранён"))
                                    }
                                }
                            },
                        )
                    }
                }
            }
            is StudioDialog.NumberEdit -> {
                var field by remember(dlg) { mutableStateOf(TextFieldValue(dlg.initial.toString())) }
                var error by remember(dlg) { mutableStateOf(false) }
                OverlayDialog(
                    show = true,
                    title = dlg.title,
                    backgroundModifier = blur?.backgroundModifier ?: Modifier,
                    backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                    materialStroke = blur != null,
                    renderInRootScaffold = false,
                    onDismissRequest = { activeDialog = null },
                    onDismissFinished = {},
                ) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextField(
                            value = field,
                            onValueChange = { if (it.text.length <= 8) { field = it; error = false } },
                            modifier = Modifier.fillMaxWidth(),
                            backgroundMode = TextFieldMode.Rectangle,
                            cornerRadius = 16.dp,
                            label = if (error) t("Check the value (${dlg.range.first}..${dlg.range.last})", "Проверь (${dlg.range.first}..${dlg.range.last})") else dlg.title,
                            singleLine = true,
                        )
                        DialogButtonBar(
                            negative = DialogButtonBarAction(t("Cancel", "Отмена")) { activeDialog = null },
                            positive = DialogButtonBarAction(t("Apply", "Применить"), recommended = true) {
                                val parsed = field.text.trim().toIntOrNull()?.takeIf { it in dlg.range }
                                if (parsed == null) error = true
                                else {
                                    activeDialog = null
                                    dlg.onApply(parsed)
                                }
                            },
                        )
                    }
                }
            }
            is StudioDialog.RecordRhythm -> {
                val clicks = remember { mutableStateListOf<HapticClick>() }
                var firstTapMs by remember { mutableStateOf(0L) }
                OverlayDialog(
                    show = true,
                    title = t("Record a rhythm", "Запись ритма"),
                    summary = t("${clicks.size} clicks recorded", "Записано щелчков: ${clicks.size}"),
                    backgroundModifier = blur?.backgroundModifier ?: Modifier,
                    backgroundColor = blur?.backgroundColor ?: DialogDefaults.backgroundColor(),
                    materialStroke = blur != null,
                    renderInRootScaffold = false,
                    onDismissRequest = { activeDialog = null },
                    onDismissFinished = {},
                ) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(
                            text = t("Tap here", "Стучи здесь"),
                            onClick = {
                                val now = SystemClock.uptimeMillis()
                                if (clicks.isEmpty()) firstTapMs = now
                                val time = now - firstTapMs
                                val previous = clicks.lastOrNull()?.time ?: -70
                                if (time <= MAX_TRACK_MS - 80 - pattern.sourceTimeAt(cursor) && time - previous >= 70) {
                                    val strength = .7f
                                    clicks.add(HapticClick(time.toInt(), strength))
                                    motor.auditionClick(strength)
                                }
                            },
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            minHeight = 64.dp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        DialogButtonBar(
                            negative = DialogButtonBarAction(t("Cancel", "Отмена")) { activeDialog = null },
                            positive = DialogButtonBarAction(t("Insert", "Вставить"), recommended = true) {
                                val last = clicks.lastOrNull()
                                if (last != null) {
                                    val length = last.time + 80
                                    activeDialog = null
                                    insertEditorEffect(length, tapPoints(length, clicks.toList()), length)
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    private fun toggleHomePlayPause() {
        if (isPlaying) {
            player.pause()
            cursor = player.position
            isPlaying = false
        } else if (!player.resume()) {
            play()
        } else {
            isPlaying = true
        }
    }

    private fun openLab(type: HapticSlide) {
        player.stop()
        isPlaying = false
        labFromEditor = page == Page.EDITOR
        slide = type
        labCursor = 0
        page = Page.LAB
    }

    private fun labLengthValue() = if (slide == HapticSlide.TAPS) taps.length + tapTail
    else labLeadIn + labDuration + labTail
    private val labLength get() = labLengthValue()

    private fun labPattern(): HapticPattern {
        val key = listOf<Any?>(
            slide,
            if (slide == HapticSlide.TAPS) taps.points() else null,
            tapTail,
            labLeadIn,
            labDuration,
            labTail,
            labStrength,
            labSharpness,
            labFrequency,
            labFrequencyEnd,
            labDensity,
            adsr,
            curve,
        )
        if (cachedLabKey == key) cachedLabPattern?.let { return it }
        val built = if (slide == HapticSlide.TAPS) {
            val points = taps.points()
            HapticPattern(
                slideName(slide),
                labLength,
                if (tapTail == 0) points else points + HapticPoint(labLength, 0f),
            )
        } else {
            val hz = motor.frequency
            fun absolute(value: Int) = if (hz == null) 0f else hz.start + (hz.endInclusive - hz.start) * value / 100f
            val raw = slidePoints(
                slide, labLeadIn, labDuration, labStrength * .01f, labSharpness * .01f,
                absolute(labFrequency), absolute(labFrequencyEnd), labDensity, adsr, curve,
            )
            val points = if (hz == null && motor.richTap) raw.map {
                val from = (labFrequency - 50) * 2f
                val to = if (slide == HapticSlide.FREQUENCY) (labFrequencyEnd - 50) * 2f else from
                it.copy(pitch = from + (to - from) * (it.ms - labLeadIn) / labDuration)
            } else raw
            HapticPattern(
                slideName(slide),
                labLength,
                buildList {
                    if (labLeadIn > 0) add(points.first().copy(ms = 0))
                    addAll(points)
                    if (labTail > 0) add(points.last().copy(ms = labLength))
                },
            )
        }
        cachedLabKey = key
        cachedLabPattern = built
        return built
    }

    private fun resetLab() {
        player.stop()
        isPlaying = false
        labCursor = 0
        if (slide == HapticSlide.TAPS) {
            taps = HapticTapTrain()
            tapTail = 0
            repeatTaps = false
            return
        }
        curve = HapticCurve.SMOOTH_STEP
        adsr = HapticAdsr()
        labDuration = 900
        labStrength = 70
        labSharpness = 65
        labFrequency = 50
        labFrequencyEnd = 80
        labDensity = 3
        labLeadIn = 0
        labTail = 0
        repeatLab = false
    }

    private fun seekLab(position: Int) {
        player.stop()
        isPlaying = false
        labCursor = position.coerceIn(0, labLength)
    }

    private fun play() {
        val project = if (compare) original ?: pattern else pattern
        val source = ringtoneSource?.takeIf { it.reference.audio == project.audio }
        if (project.ringtoneVibration && source == null && project.audio != null) {
            if (!busy) loadRingtoneSource(project) {
                val current = if (compare) original ?: pattern else pattern
                if (ringtoneSource?.reference?.audio == current.audio) play()
            }
            return
        }
        val end = minOf(regionEnd ?: project.length, project.length)
        val lower = regionStart.coerceAtMost(end - 1)
        val start = cursor.takeIf { it in lower until end } ?: lower
        isPlaying = true
        player.play(
            project,
            if (previewAudio) project.audio?.let(Uri::parse) else null,
            start,
            end,
            pattern.repeat,
            lower,
            ringtone = source,
        )
    }

    private fun analyze(uri: Uri, generate: Boolean) {
        val cached = waveform.takeIf { audio == uri }
        val options = generator
        val selectedStyle = style
        val snapshot = pattern
        task({
            val source = cached ?: HapticAudio.analyze(this, uri)
            val points = if (generate) HapticAnalysis.generate(source, selectedStyle, options) else null
            source to points
        }) { (source, points) ->
            audio = uri
            waveform = source
            if (points != null) {
                ringtoneSource = null
                val project = snapshot.copy(
                    length = source.length, points = points, audio = uri.toString(),
                    style = selectedStyle, generator = options, ringtoneVibration = false,
                )
                if (snapshot.audio != uri.toString()) {
                    original = null
                    selectedId = null
                    editorViewport = null
                }
                changePattern(project)
                cursor = 0
                resetSelection()
                page = Page.EDITOR
            }
        }
    }

    private fun importRingtone(uri: Uri) {
        if (busy) return
        player.stop()
        isPlaying = false
        task({
            val name = runCatching {
                contentResolver.query(uri, arrayOf(android.provider.MediaStore.Audio.Media.TITLE), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
            HapticAudio.readRingtone(this, uri) to name
        }) { (source, name) ->
            audio = uri
            waveform = source.track
            val points = source.vibration
            if (points == null) {
                page = Page.GENERATOR
                message(t(
                    "This ringtone has no readable vibration track. Use Generate to sync from audio.",
                    "Дорожка вибрации недоступна. Нажми «Сгенерировать», чтобы синхронизировать по звуку.",
                ))
                return@task
            }
            val project = HapticPattern(
                name?.trim()?.take(80)?.takeIf { it.isNotEmpty() } ?: t("System ringtone", "Системный рингтон"),
                source.track.length,
                points,
                audio = uri.toString(),
                ringtoneVibration = true,
            )
            ringtoneSource = HapticPreview.RingtoneSource(project, source.pcm)
            changePattern(project)
            original = project
            selectedId = null
            compare = false
            cursor = 0
            editorViewport = null
            resetSelection()
            page = Page.EDITOR
            message(t("Original ringtone vibration imported", "Исходная вибрация рингтона импортирована"))
        }
    }

    private fun addQuickEffect(type: HapticSlide) {
        val length = if (type == HapticSlide.TAPS) 80 else 320
        val points = if (type == HapticSlide.TAPS) tapPoints(length, listOf(HapticClick(0, .8f)))
        else slidePoints(type, 0, length, .72f, .65f, 0f, 0f, 2, HapticAdsr(40, 60, 65, 90), HapticCurve.SMOOTH_STEP)
        insertEditorEffect(length, points, if (type == HapticSlide.TAPS) 180 else length)
    }

    private fun insertEditorEffect(length: Int, points: List<HapticPoint>, advance: Int) {
        val at = cursor
        val inserted = pattern.insertEffect(at, HapticPattern(pattern.name, length, points))
        if (inserted == null) {
            message(t("No room for the effect", "На шкале нет места для эффекта"))
            return
        }
        changePattern(inserted)
        cursor = (at + advance).coerceAtMost(pattern.length)
        selected = points.maxBy { it.amplitude }.ms.plus(pattern.sourceTimeAt(at))
        activeGraph?.follow(cursor)
    }

    private fun acceptImport(project: HapticPattern, id: String? = null) {
        player.stop()
        isPlaying = false
        pattern = project
        original = project
        selectedId = id
        audio = project.audio?.let(Uri::parse)
        waveform = null
        ringtoneSource = null
        style = project.style ?: HapticStyle.BALANCED
        generator = project.generator
        cursor = 0
        editorViewport = null
        resetSelection()
        undo.clear()
        redo.clear()
        updateHistoryCounters()
        page = Page.EDITOR
        audio?.let { uri ->
            if (project.ringtoneVibration || (project.style == null && uri.authority == "media" &&
                    uri.pathSegments.firstOrNull() == "internal")
            ) {
                loadRingtoneSource(project) {}
            } else analyze(uri, false)
        }
    }

    private fun loadRingtoneSource(project: HapticPattern, ready: () -> Unit) {
        val uri = project.audio?.let(Uri::parse) ?: return
        task({ HapticAudio.readRingtone(this, uri) }) { decoded ->
            val points = decoded.vibration
            if (points != null && (project.ringtoneVibration || project.points == points)) {
                val reference = HapticPattern(
                    project.name, decoded.track.length, points,
                    audio = uri.toString(), ringtoneVibration = true,
                )
                ringtoneSource = HapticPreview.RingtoneSource(reference, decoded.pcm)
                if (pattern.audio == project.audio) {
                    if (!pattern.ringtoneVibration) pattern = pattern.copy(ringtoneVibration = true)
                    original = reference
                }
            } else if (pattern.audio == project.audio && project.ringtoneVibration) {
                pattern = pattern.copy(ringtoneVibration = false)
                message(t("Original vibration track unavailable", "Исходная вибродорожка недоступна"))
            }
            if (audio == uri) waveform = decoded.track
            ready()
        }
    }

    @Composable
    private fun ApplyRingtoneButton() {
        TextButton(
            text = if (installingTone) t("Applying…", "Применение…")
                else t("Apply as ringtone", "Применить как рингтон"),
            onClick = {
                if (!busy && !installingTone) {
                    player.stop()
                    isPlaying = false
                    val source = audio?.toString() ?: pattern.audio
                    if (source == null) {
                        chooseTone.launch(arrayOf("audio/*"))
                    } else requestTone(pattern.copy(audio = source))
                }
            },
            colors = ButtonDefaults.textButtonColorsPrimary(),
            modifier = Modifier.fillMaxWidth(),
        )
    }

    private fun requestTone(project: HapticPattern) {
        if (Settings.System.canWrite(this)) {
            applyTone(project)
            return
        }
        pendingTone.project = project
        message(t("Allow OFlow to change system settings, then return to Studio.",
            "Разреши OFlow изменять системные настройки и вернись в студию."))
        runCatching {
            writeSettings.launch(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")))
        }.onFailure {
            pendingTone.project = null
            message(t("Open Change system settings for OFlow.", "Открой разрешение «Изменение системных настроек» для OFlow."))
        }
    }

    private fun applyTone(project: HapticPattern) {
        if (installingTone) return
        installingTone = true
        val amplitude = motor.amplitude
        val app = applicationContext
        work.submit {
            val result = runCatching {
                val effect = HapticWaveform.sample(project, 0, project.length, amplitude)
                if (effect.levels.none { it > 0 }) return@runCatching false
                HapticRingtoneInstaller.install(app, project, effect)
                true
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                installingTone = false
                result.onSuccess { installed ->
                    if (!installed) {
                        message(t("Add vibration to the pattern first.", "Сначала добавь вибрацию в паттерн."))
                        return@onSuccess
                    }
                    refreshCallState()
                    val master = getSharedPreferences(SettingsProvider.PREFS_NAME, MODE_PRIVATE)
                        .getBoolean(SettingsProvider.KEY_ENABLED, true)
                    val notice = when {
                        !master -> t("Ringtone set. Enable OFlow for the pattern.", "Рингтон установлен. Для паттерна включи OFlow.")
                        callAdapterStatus == "unsupported" -> t("Ringtone set. This firmware uses system vibration.",
                            "Рингтон установлен. На этой прошивке используется системная вибрация.")
                        callAdapterStatus == null -> t("Ringtone set and pattern saved. Check Telecom in LSPosed.",
                            "Рингтон установлен, паттерн сохранён. Проверь область Telecom в LSPosed.")
                        else -> t("Ringtone and vibration pattern applied", "Рингтон и паттерн вибрации применены")
                    }
                    Toast.makeText(this, notice, Toast.LENGTH_LONG).show()
                }.onFailure {
                    message(t("Could not set ringtone. Check the audio file and system settings access.",
                        "Не удалось установить рингтон. Проверь аудиофайл и разрешение менять системные настройки."))
                }
            }
        }
    }

    private fun save(copy: Boolean) {
        if (busy) return
        val initial = if (copy) pattern.name.take(72) + t(" copy", " копия") else pattern.name
        activeDialog = StudioDialog.SaveName(copy, initial)
    }

    private fun selectedPoint() = pattern.points.firstOrNull { it.ms == selected }
    private fun editPoint(ms: Int, change: (HapticPoint) -> HapticPoint) {
        changePattern(pattern.replace(change(pattern.sourcePoint(ms))))
    }

    private fun onTimelineStroke(samples: List<Pair<Int, Float>>, finished: Boolean) {
        if (dragBefore == null) {
            player.stop()
            isPlaying = false
            dragBefore = pattern
        }
        val ms = samples.last().first
        pattern = requireNotNull(dragBefore).paintStroke(channel, samples)
        selected = pattern.sourceTimeAt(ms)
        cursor = ms
        if (finished) {
            dragBefore?.takeIf { it != pattern }?.let(::record)
            dragBefore = null
        }
    }

    private fun onTimelineDragPoint(source: Int, time: Int, value: Float, finished: Boolean) {
        if (dragBefore == null) {
            player.stop()
            isPlaying = false
            dragBefore = pattern
        }
        val snapshot = requireNotNull(dragBefore)
        val (updated, movedTo) = snapshot.movePoint(source, time, channel, value)
        pattern = updated
        selected = movedTo
        cursor = (movedTo + pattern.offset).coerceIn(0, pattern.length)
        if (finished) {
            dragBefore = null
            if (pattern != snapshot) record(snapshot)
        }
    }

    private fun onTimelineCancel() {
        val prev = dragBefore ?: return
        dragBefore = null
        pattern = prev
        selected = null
    }

    private fun seek(ms: Int) {
        player.stop()
        isPlaying = false
        cursor = ms.coerceIn(0, pattern.length)
        val nearest = pattern.points.minByOrNull { abs(it.ms + pattern.offset - cursor) }
        selected = nearest?.ms?.takeIf { abs(it + pattern.offset - cursor) <= maxOf(18, pattern.length / 100) }
        if (page == Page.EDITOR) activeGraph?.follow(cursor)
    }

    private fun movePoint(point: HapticPoint, copy: Boolean) {
        if (!copy && point.ms !in 1 until pattern.length) return
        val initial = (point.ms + if (copy) 100 else 0).coerceIn(1, pattern.length - 1)
        activeDialog = StudioDialog.NumberEdit(t("Position · ms", "Время · мс"), initial, 1 until pattern.length) { target ->
            val base = if (copy) pattern else pattern.copy(points = pattern.points.filterNot { it.ms == point.ms })
            changePattern(base.replace(point.copy(ms = target)))
            selected = target
        }
    }

    private fun transferGroup(copy: Boolean) {
        val end = regionEnd ?: return
        val from = regionStart
        val group = pattern.points.filter { it.ms in from..end && it.ms in 1 until pattern.length }
        if (group.isEmpty()) return
        activeDialog = StudioDialog.NumberEdit(t("New group start · ms", "Начало группы · мс"), from, 0..(pattern.length - (end - from))) { target ->
            val index = if (copy) pattern.points.associateBy { it.ms }.toMutableMap()
            else pattern.points.filterNot { it in group }.associateBy { it.ms }.toMutableMap()
            for (point in group) {
                val newTime = (point.ms - from + target).coerceIn(1, pattern.length - 1)
                index[newTime] = point.copy(ms = newTime)
            }
            if (index.size <= MAX_HAPTIC_POINTS) {
                changePattern(pattern.copy(points = index.values.sortedBy { it.ms }))
                regionStart = target
                regionEnd = target + (end - from)
            }
        }
    }

    private fun resetSelection() {
        regionStart = 0
        regionEnd = null
        selected = null
    }

    private fun changePattern(next: HapticPattern) {
        if (pattern == next) return
        player.stop()
        isPlaying = false
        record(pattern)
        pattern = next
        cursor = cursor.coerceAtMost(next.length)
        if (regionStart >= next.length || (regionEnd ?: 0) > next.length) resetSelection()
    }

    private fun record(previous: HapticPattern) {
        if (undo.size == 24) undo.removeFirst()
        undo.addLast(previous)
        redo.clear()
        updateHistoryCounters()
    }

    private fun updateHistoryCounters() {
        undoCount = undo.size
        redoCount = redo.size
    }

    private fun restore(from: ArrayDeque<HapticPattern>, to: ArrayDeque<HapticPattern>) {
        val restored = from.removeLastOrNull() ?: return
        player.stop()
        isPlaying = false
        to.addLast(pattern)
        pattern = restored
        cursor = cursor.coerceAtMost(pattern.length)
        resetSelection()
        updateHistoryCounters()
    }

    private val frequencyLimits get() = motor.frequency ?: (0f..1f)
    private fun channelLimits(mode: HapticChannel): ClosedFloatingPointRange<Float> = when (mode) {
        HapticChannel.FREQUENCY -> frequencyLimits
        HapticChannel.RICHTAP -> -100f..100f
        else -> 0f..1f
    }
    private fun availableChannels() = HapticChannel.entries.filter {
        when (it) {
            HapticChannel.AMPLITUDE -> true
            HapticChannel.FREQUENCY -> motor.frequency != null
            HapticChannel.RICHTAP -> motor.richTap
            HapticChannel.SHARPNESS -> motor.envelope != null
        }
    }
    private fun channelName(value: HapticChannel) = when (value) {
        HapticChannel.AMPLITUDE -> t("Amplitude", "Амплитуда")
        HapticChannel.FREQUENCY -> t("Frequency · Hz", "Частота · Гц")
        HapticChannel.RICHTAP -> t("RichTap relative frequency", "Относительная частота RichTap")
        HapticChannel.SHARPNESS -> t("Sharpness", "Резкость")
    }
    private fun slideName(value: HapticSlide) = listOf(
        t("Intensity slide", "Скольжение амплитуды"), t("Frequency slide", "Скольжение частоты"),
        t("Soft rise", "Мягкое нарастание"), t("Soft fall", "Мягкое затухание"),
        t("Haptic wave", "Волна"), t("Pulse flow", "Поток импульсов"),
        t("Sharpness transition", "Переход резкости"), t("Custom curve", "Своя кривая"),
        t("Taps", "Постукивания"),
    )[value.ordinal]
    private fun curveName(value: HapticCurve) = listOf(
        t("Linear", "Линейная"), t("Ease in", "Плавный старт"), t("Ease out", "Плавный финиш"),
        t("Ease in out", "Плавный старт и финиш"), t("Smooth step", "Мягкая S-кривая"), "Bézier",
    )[value.ordinal]
    private fun styleName(value: HapticStyle) = listOf(
        "Balanced", "Smooth", "Dynamic", "Bass Focus", "Melody Flow", "Precision", "Custom AI",
        t("Taps", "Постукивания"), t("Slides and taps", "Слайды и постукивания"),
    )[value.ordinal]
    private fun title(value: Page) = when (value) {
        Page.HOME -> "Haptic Studio"
        Page.GENERATOR -> t("Smart Generator", "Генератор")
        Page.EDITOR -> t("Manual Editor", "Редактор")
        Page.LAB -> "Haptic Lab"
        Page.LIBRARY -> t("Pattern Library", "Библиотека")
        Page.HARDWARE -> t("Hardware Capabilities", "Возможности мотора")
    }
    private fun actualRingtone() = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_RINGTONE)
    private fun clock(ms: Int): String {
        val m = ms / 60_000
        val s = (ms / 1000) % 60
        val hs = (ms / 10) % 100
        return buildString(8) {
            append(m)
            append(':')
            if (s < 10) append('0')
            append(s)
            append('.')
            if (hs < 10) append('0')
            append(hs)
        }
    }
    private fun message(value: String) { Toast.makeText(this, value, Toast.LENGTH_SHORT).show() }

    private fun <T> task(action: () -> T, completed: (T) -> Unit) {
        if (busy) return
        busy = true
        work.submit {
            val result = runCatching(action)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                busy = false
                result.onSuccess(completed).onFailure {
                    message(t("Could not complete the operation", "Не удалось завершить операцию"))
                }
            }
        }
    }

    private companion object {
        val StopGlyph: ImageVector by lazy {
            ImageVector.Builder("haptic_stop", 24.dp, 24.dp, 24f, 24f)
                .addPath(
                    pathData = PathParser().parsePathString("M7,7 H17 V17 H7 Z").toNodes(),
                    pathFillType = PathFillType.NonZero,
                    fill = SolidColor(Color.White),
                )
                .build()
        }
    }
}
