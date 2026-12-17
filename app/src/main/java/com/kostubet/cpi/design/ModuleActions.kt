package com.kostubet.cpi.design

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import com.cosmod.launcherglass.BuildConfig
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.camera.CameraZoomSettings
import com.cosmod.launcherglass.haptic.HapticStudioActivity
import com.cosmod.launcherglass.ui.BannerTestNotification
import com.cosmod.launcherglass.ui.DiagnosticsArchive
import com.cosmod.launcherglass.ui.FlexibleGridSettings
import com.cosmod.launcherglass.ui.SettingsDefaults
import com.cosmod.launcherglass.ui.SettingsProvider
import com.cosmod.launcherglass.ui.SettingsTransfer
import com.cosmod.launcherglass.ui.ShadeGlassSettings
import com.cosmod.launcherglass.ui.SoftGlassSettings
import com.cosmod.launcherglass.update.CpiUpdateActivity
import com.cosmod.launcherglass.util.Ba31kAnimationSettings
import com.cosmod.launcherglass.util.LsposedScopeStatus
import com.cosmod.launcherglass.util.RuntimeBuildState
import com.cosmod.launcherglass.util.SuUtil
import com.cosmod.launcherglass.util.SystemUiControl
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal enum class ConfirmKind {
    RESTART_LAUNCHER,
    RESTART_SYSTEM_UI,
    RESTART_SIDEBAR,
    RESTART_CAMERA,
    SOFT_REBOOT,
    RESET_FLEX_GRID,
    RESET_SHADE,
    RESET_NOTIFICATIONS,
    RESET_MOTION,
    INFO_ONLY,
}

internal data class DialogModel(
    val title: String,
    val summary: String,
    val kind: ConfirmKind = ConfirmKind.INFO_ONLY,
    val positiveLabel: String = "Подтвердить",
    val visible: Boolean = true,
)

internal class ModuleRuntimeStatus(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val isModuleActive: () -> Boolean,
) {
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val refreshing = AtomicBoolean(false)
    @Volatile private var disposed = false

    var rootStatus by mutableStateOf(context.getString(R.string.ui_status_checking))
        private set
    var lsposedStatus by mutableStateOf(context.getString(R.string.ui_status_checking))
        private set
    var cameraZoomState by mutableStateOf(context.getString(R.string.ui_status_checking))
        private set

    fun refresh() {
        if (disposed || !refreshing.compareAndSet(false, true)) return
        executor.execute {
            try {
                if (disposed) return@execute
                val masterOn = prefs.getBoolean(
                    SettingsProvider.KEY_ENABLED,
                    SettingsDefaults.boolean(SettingsProvider.KEY_ENABLED),
                )
                val camEnabled = (prefs.getBoolean(CameraZoomSettings.PHOTO_ANIM, SettingsDefaults.boolean(CameraZoomSettings.PHOTO_ANIM)) ||
                    prefs.getBoolean(CameraZoomSettings.VIDEO_LENS_SMOOTHING, false) ||
                    prefs.getBoolean(CameraZoomSettings.LENS_CROP, SettingsDefaults.boolean(CameraZoomSettings.LENS_CROP)) ||
                    prefs.getBoolean(CameraZoomSettings.DEFAULT_GALLERY, SettingsDefaults.boolean(CameraZoomSettings.DEFAULT_GALLERY))) &&
                    masterOn
                val runtime = CameraZoomSettings.status(context)
                val state = runtime?.getString("state", null)
                val resolvedCam = when {
                    !camEnabled -> context.getString(R.string.ui_cherrypick_disabled)
                    state == CameraZoomSettings.STATE_ACTIVE -> context.getString(R.string.camera_zoom_status_active)
                    state == CameraZoomSettings.STATE_READY -> context.getString(R.string.camera_zoom_status_ready)
                    state == CameraZoomSettings.STATE_OBSERVING -> context.getString(R.string.camera_zoom_status_observing)
                    state == CameraZoomSettings.STATE_UNSUPPORTED -> context.getString(R.string.camera_zoom_status_unsupported)
                    state == CameraZoomSettings.STATE_ERROR -> context.getString(R.string.camera_zoom_status_error)
                    else -> context.getString(R.string.camera_zoom_status_wait)
                }

                val rootOk = runCatching { SuUtil.execute("id") }.getOrDefault(false)
                val scope = if (rootOk) runCatching { LsposedScopeStatus.read(context) }.getOrNull() else null
                val lspActive = scope?.enabled ?: isModuleActive()
                val missing = lspActive && scope?.launcherSelected == false
                fun loaded(role: String) = RuntimeBuildState.loaded(
                    prefs.getString("runtime_${role}_version", null),
                    prefs.getInt("runtime_${role}_build", 0),
                    BuildConfig.VERSION_NAME,
                    BuildConfig.VERSION_CODE,
                )
                val loadedLauncher = loaded("launcher")
                val loadedSystemUi = loaded("systemui")
                val pending = ArrayList<String>()
                if (lspActive && masterOn && !loadedLauncher) {
                    pending.add(context.getString(R.string.ui_runtime_launcher))
                }
                if (lspActive && masterOn &&
                    (prefs.getBoolean("island_glass_enabled", false) ||
                        prefs.getBoolean("banner_glass_enabled", false) ||
                        prefs.getBoolean("volume_glass_enabled", false)) &&
                    !loadedSystemUi
                ) {
                    pending.add("System UI")
                }
                val unverified = lspActive && scope == null && !loadedLauncher
                val active = lspActive && !missing && masterOn

                val resolvedRoot = when {
                    rootOk -> context.getString(R.string.ui_root_available)
                    else -> context.getString(R.string.ui_device_unknown)
                }
                val resolvedLsp = when {
                    missing -> context.getString(R.string.ui_scope_missing)
                    pending.isNotEmpty() -> context.getString(R.string.ui_status_restart_pending, pending.joinToString(", "))
                    unverified -> context.getString(R.string.ui_scope_unknown)
                    active -> context.getString(R.string.ui_cherrypick_enabled)
                    else -> context.getString(R.string.ui_cherrypick_disabled)
                }
                mainHandler.post {
                    if (!disposed) {
                        cameraZoomState = resolvedCam
                        rootStatus = resolvedRoot
                        lsposedStatus = resolvedLsp
                    }
                }
            } finally {
                refreshing.set(false)
            }
        }
    }

    fun updateCameraStatus() {
        if (disposed) return
        executor.execute {
            if (disposed) return@execute
            val enabled = (prefs.getBoolean(CameraZoomSettings.PHOTO_ANIM, SettingsDefaults.boolean(CameraZoomSettings.PHOTO_ANIM)) ||
                prefs.getBoolean(CameraZoomSettings.VIDEO_LENS_SMOOTHING, false) ||
                prefs.getBoolean(CameraZoomSettings.LENS_CROP, SettingsDefaults.boolean(CameraZoomSettings.LENS_CROP)) ||
                prefs.getBoolean(CameraZoomSettings.DEFAULT_GALLERY, SettingsDefaults.boolean(CameraZoomSettings.DEFAULT_GALLERY))) &&
                prefs.getBoolean(SettingsProvider.KEY_ENABLED, SettingsDefaults.boolean(SettingsProvider.KEY_ENABLED))
            val runtime = CameraZoomSettings.status(context)
            val state = runtime?.getString("state", null)
            val resolved = when {
                !enabled -> context.getString(R.string.ui_cherrypick_disabled)
                state == CameraZoomSettings.STATE_ACTIVE -> context.getString(R.string.camera_zoom_status_active)
                state == CameraZoomSettings.STATE_READY -> context.getString(R.string.camera_zoom_status_ready)
                state == CameraZoomSettings.STATE_OBSERVING -> context.getString(R.string.camera_zoom_status_observing)
                state == CameraZoomSettings.STATE_UNSUPPORTED -> context.getString(R.string.camera_zoom_status_unsupported)
                state == CameraZoomSettings.STATE_ERROR -> context.getString(R.string.camera_zoom_status_error)
                else -> context.getString(R.string.camera_zoom_status_wait)
            }
            mainHandler.post {
                if (!disposed) cameraZoomState = resolved
            }
        }
    }

    fun release() {
        disposed = true
        mainHandler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    fun valueFor(rowId: String, fallback: String?): String? = when (rowId) {
        "overview-ui_root_status" -> rootStatus
        "overview-ui_lsposed_status" -> lsposedStatus
        "camera-camera_zoom_state" -> cameraZoomState
        else -> fallback
    }
}

internal class ModuleActions(
    private val activity: Activity,
    private val prefs: SharedPreferences,
    private val settings: Settings,
    private val status: ModuleRuntimeStatus,
    private val onRequestImportConfig: () -> Unit,
    private val onRequestExportConfig: (title: String, payload: String) -> Unit,
    private val onRequestTestBannerNotification: () -> Unit = {},
) {
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val refreshing = AtomicBoolean(false)
    @Volatile private var disposed = false
    @Volatile private var busy = false

    fun restartDialog(kind: ConfirmKind): DialogModel {
        val (title, confirmation) = when (kind) {
            ConfirmKind.RESTART_LAUNCHER -> R.string.ui_restart_launcher to R.string.ui_restart_launcher_confirm
            ConfirmKind.RESTART_SYSTEM_UI -> R.string.ui_restart_systemui to R.string.ui_restart_systemui_confirm
            ConfirmKind.RESTART_CAMERA -> R.string.ui_restart_camera to R.string.ui_restart_camera_confirm
            ConfirmKind.RESTART_SIDEBAR -> R.string.soft_glass_sidebar_restart to R.string.soft_glass_sidebar_restart_confirm
            ConfirmKind.SOFT_REBOOT -> R.string.ui_soft_restart to R.string.ui_soft_restart_confirm
            else -> error("Expected a restart action")
        }
        return DialogModel(
            title = activity.getString(title),
            summary = activity.getString(confirmation),
            kind = kind,
            positiveLabel = activity.getString(R.string.ui_restart_systemui_action),
        )
    }

    fun sendTestBanner() = onRequestTestBannerNotification()

    fun handleRowAction(row: Setting, showDialog: (DialogModel) -> Unit) {
        when (row.id) {
            "restarts-ui_restart_launcher" -> showDialog(restartDialog(ConfirmKind.RESTART_LAUNCHER))
            "restarts-ui_restart_systemui",
            "flex-grid-flexible_grid_apply",
            -> showDialog(restartDialog(ConfirmKind.RESTART_SYSTEM_UI))
            "restarts-soft_glass_sidebar_restart" -> showDialog(restartDialog(ConfirmKind.RESTART_SIDEBAR))
            "restarts-camera" -> showDialog(restartDialog(ConfirmKind.RESTART_CAMERA))
            "restarts-ui_soft_restart" -> showDialog(restartDialog(ConfirmKind.SOFT_REBOOT))
            "flex-grid-flexible_grid_reset" -> showDialog(
                DialogModel(
                    title = activity.getString(R.string.flexible_grid_reset),
                    summary = activity.getString(R.string.flexible_grid_reset_confirm),
                    kind = ConfirmKind.RESET_FLEX_GRID,
                    positiveLabel = activity.getString(R.string.flexible_grid_reset_action),
                ),
            )
            "shade-shade_glass_reset" -> showDialog(
                DialogModel(
                    title = row.title,
                    summary = if (settings.isEn) {
                        "Reset Control Center glass settings to defaults?"
                    } else {
                        "Сбросить настройки стекла центра управления к значениям по умолчанию?"
                    },
                    kind = ConfirmKind.RESET_SHADE,
                    positiveLabel = if (settings.isEn) "Reset" else "Сбросить",
                ),
            )
            "notifications-shade_glass_reset" -> showDialog(
                DialogModel(
                    title = row.title,
                    summary = if (settings.isEn) {
                        "Reset notification shade glass settings to defaults?"
                    } else {
                        "Сбросить настройки стекла центра уведомлений к значениям по умолчанию?"
                    },
                    kind = ConfirmKind.RESET_NOTIFICATIONS,
                    positiveLabel = if (settings.isEn) "Reset" else "Сбросить",
                ),
            )
            "motion-ui_reset_section" -> showDialog(
                DialogModel(
                    title = row.title,
                    summary = activity.getString(R.string.ui_reset_section_confirm),
                    kind = ConfirmKind.RESET_MOTION,
                    positiveLabel = if (settings.isEn) "Reset" else "Сбросить",
                ),
            )
            "banners-test-channel" -> {
                runCatching { BannerTestNotification.openSettings(activity) }
                    .onFailure { toast(if (settings.isEn) "Unable to open channel settings" else "Не удалось открыть настройки канала") }
            }
            "updates-3-0" -> {
                runCatching { activity.startActivity(Intent(activity, CpiUpdateActivity::class.java)) }
                    .onFailure { toast(if (settings.isEn) "Unable to open updates" else "Не удалось открыть экран обновлений") }
            }
            "haptic-Добавить точку",
            "haptic-Предпросмотр вибрации",
            "haptic-Выбрать мелодию",
            "haptic-Сгенерировать паттерн",
            "haptic-Сохранить паттерн",
            -> openHapticStudio()
            "diagnostics-2-0" -> exportDiagnostics()
            "import-config-Выбрать файл" -> onRequestImportConfig()
            "export-config-Экспорт конфигурации", "export-config-share" -> {
                val title = settings.read(Setting("export-config-Название конфига", "inputRow", ""), "")
                val desc = settings.read(Setting("export-config-Описание", "inputRow", ""), "")
                if (row.id == "export-config-share") shareCurrent(title, desc)
                else previewExport(title.trim(), desc.trim())
            }
            "presets-3-0" -> {
                val name = settings.read(Setting("presets-2-0", "inputRow", ""), "").trim()
                previewExport(name.ifBlank { "OFlow" }, "")
            }
            "camera-camera_zoom_refresh" -> {
                status.updateCameraStatus()
                toast(if (settings.isEn) "Diagnostics refreshed" else "Диагностика обновлена")
            }
            "camera-photo-reset" -> {
                settings.flushPendingCommits()
                CameraZoomSettings.resetPhotoTuning(prefs)
                settings.reloadFromPrefs()
                notifyHooks()
                toast(activity.getString(R.string.camera_zoom_photo_reset_done))
            }
            "about-6-0", "links-2-1" -> openUrl("https://t.me/KostubetTopics")
            "about-6-1", "links-2-0", "links-Сайт проекта" -> openUrl("https://github.com/Kostubet/OFlow")
            "about-ui_support_project" -> openUrl("https://boosty.to/kostubet/single-payment/donation/845158/target?share=target_link")
            else -> showDialog(
                DialogModel(
                    title = row.title,
                    summary = if (settings.isEn) "Done." else "Действие выполнено.",
                    kind = ConfirmKind.INFO_ONLY,
                    positiveLabel = if (settings.isEn) "Close" else "Закрыть",
                ),
            )
        }
    }

    fun openHapticStudio() {
        runCatching { activity.startActivity(Intent(activity, HapticStudioActivity::class.java)) }
            .onFailure { toast(if (settings.isEn) "Unable to open Haptic Studio" else "Не удалось открыть Haptic Studio") }
    }

    fun loadLocalProfiles(scope: ProfileScope): LinkedHashMap<String, String> {
        val profiles = linkedMapOf<String, String>()
        prefs.getString(scope.legacyKey, null)?.let {
            profiles[activity.getString(R.string.ui_saved_settings_legacy)] = it
        }
        prefs.getString(scope.storageKey, null)?.let { json ->
            runCatching {
                val stored = JSONObject(json)
                stored.keys().forEach { name -> profiles[name] = stored.getString(name) }
            }
        }
        return profiles
    }

    fun saveLocalProfile(name: String, scope: ProfileScope): Boolean {
        settings.flushPendingCommits()
        val trimmed = name.trim()
        if (trimmed.isEmpty()) {
            toast(activity.getString(R.string.ui_saved_settings_name))
            return false
        }
        val profiles = loadLocalProfiles(scope)
        if (profiles.keys.any { it.equals(trimmed, ignoreCase = true) }) {
            toast(activity.getString(R.string.ui_saved_settings_duplicate))
            return false
        }
        val payload = JSONObject(profiles as Map<*, *>).put(trimmed, SettingsTransfer.export(prefs, scope.keys))
        prefs.edit().putString(scope.storageKey, payload.toString()).remove(scope.legacyKey).apply()
        toast(activity.getString(R.string.ui_preset_saved))
        return true
    }

    fun applyLocalProfile(name: String, scope: ProfileScope): Boolean {
        settings.flushPendingCommits()
        val raw = loadLocalProfiles(scope)[name] ?: return false
        val values = runCatching { SettingsTransfer.parseDocument(raw, acceptOutdated = true).values }.getOrNull() ?: run {
            toast(activity.getString(R.string.ui_preset_error))
            return false
        }
        if (values.keys.none { it in scope.keys }) return false
        SettingsTransfer.write(prefs.edit(), values, scope.keys).apply()
        notifyHooks()
        settings.reloadFromPrefs()
        status.refresh()
        toast(if (settings.isEn) "Applied: $name" else "Применено: $name")
        return true
    }

    fun deleteLocalProfile(name: String, scope: ProfileScope): Boolean {
        val profiles = loadLocalProfiles(scope)
        if (!profiles.containsKey(name)) return false
        profiles.remove(name)
        prefs.edit().apply {
            if (profiles.isEmpty()) remove(scope.storageKey)
            else putString(scope.storageKey, JSONObject(profiles as Map<*, *>).toString())
            remove(scope.legacyKey)
        }.apply()
        toast(activity.getString(R.string.ui_saved_settings_deleted))
        return true
    }

    fun resetSection(scope: ProfileScope) {
        require(scope.name != "ALL")
        settings.flushPendingCommits()
        SettingsTransfer.write(prefs.edit(), emptyMap(), scope.keys).apply()
        notifyHooks()
        settings.reloadFromPrefs()
        status.refresh()
        toast(if (settings.isEn) "Section reset" else "Настройки раздела сброшены")
    }

    fun applyConfigDocument(doc: SettingsTransfer.Document) {
        SettingsTransfer.write(prefs.edit(), doc.values, SettingsDefaults.portable().keys).apply()
        notifyHooks()
        settings.reloadFromPrefs()
        status.refresh()
        val title = doc.metadata.title
        toast(
            if (title.isNotBlank()) {
                if (settings.isEn) "Applied: $title" else "Применено: $title"
            } else {
                if (settings.isEn) "Configuration applied" else "Конфигурация применена"
            },
        )
    }

    fun executeConfirmed(kind: ConfirmKind) {
        when (kind) {
            ConfirmKind.RESTART_LAUNCHER -> restartLauncher()
            ConfirmKind.RESTART_SYSTEM_UI -> restartSystemUi()
            ConfirmKind.RESTART_SIDEBAR -> restartSidebar()
            ConfirmKind.RESTART_CAMERA -> restartCamera()
            ConfirmKind.SOFT_REBOOT -> softReboot()
            ConfirmKind.RESET_FLEX_GRID -> {
                val gen = prefs.getInt(FlexibleGridSettings.RESET_GENERATION, 0)
                prefs.edit().putInt(FlexibleGridSettings.RESET_GENERATION, gen + 1).apply()
                notifyHooks()
                restartSystemUi()
            }
            ConfirmKind.RESET_SHADE -> resetShadePanel(control = true)
            ConfirmKind.RESET_NOTIFICATIONS -> resetShadePanel(control = false)
            ConfirmKind.RESET_MOTION -> resetMotion()
            ConfirmKind.INFO_ONLY -> Unit
        }
    }

    private fun restartLauncher() {
        if (busy) return
        busy = true
        executor.execute {
            val ok = runCatching { SuUtil.restartLauncher(activity) }.getOrDefault(false)
            mainHandler.post {
                busy = false
                toast(
                    if (ok) activity.getString(R.string.ui_launcher_restarted)
                    else activity.getString(R.string.ui_launcher_restart_error),
                )
                status.refresh()
            }
        }
    }

    private fun restartSidebar() {
        if (busy) return
        busy = true
        executor.execute {
            val ok = runCatching { SuUtil.restartSidebar(activity) }.getOrDefault(false)
            mainHandler.post {
                busy = false
                toast(
                    if (ok) activity.getString(R.string.soft_glass_sidebar_restarted)
                    else activity.getString(R.string.soft_glass_sidebar_restart_failed),
                )
            }
        }
    }

    private fun restartCamera() {
        if (busy) return
        busy = true
        executor.execute {
            val ok = runCatching { SuUtil.restartCamera() }.getOrDefault(false)
            mainHandler.post {
                busy = false
                toast(
                    if (ok) activity.getString(R.string.ui_camera_restarted)
                    else activity.getString(R.string.ui_camera_restart_error),
                )
                status.updateCameraStatus()
            }
        }
    }

    private fun softReboot() {
        if (busy) return
        busy = true
        executor.execute {
            val ok = runCatching { SuUtil.execute("am restart") }.getOrDefault(false)
            mainHandler.post {
                busy = false
                if (!ok && !activity.isFinishing) {
                    toast(activity.getString(R.string.ui_soft_restart_error))
                }
            }
        }
    }

    private fun restartSystemUi() {
        val request = Intent(SystemUiControl.ACTION).setPackage("com.android.systemui")
        try {
            activity.sendOrderedBroadcast(
                request,
                null,
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context?, intent: Intent?) {
                        if (activity.isDestroyed || activity.isFinishing) return
                        val accepted = resultCode == SystemUiControl.ACCEPTED
                        val msg = if (accepted) {
                            activity.getString(R.string.ui_systemui_restarting)
                        } else {
                            activity.getString(R.string.ui_systemui_restart_unavailable)
                        }
                        toast(msg)
                        status.refresh()
                    }
                },
                mainHandler,
                0,
                null,
                null,
            )
        } catch (_: Exception) {
            toast(activity.getString(R.string.ui_systemui_restart_unavailable))
        }
    }

    fun release() {
        mainHandler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
    }

    private fun resetShadePanel(control: Boolean) {
        settings.flushPendingCommits()
        val surface = if (control) SoftGlassSettings.Surface.CONTROL else SoftGlassSettings.Surface.SHADE
        val panel = if (control) ShadeGlassSettings.Panel.CONTROL else ShadeGlassSettings.Panel.NOTIFICATIONS
        prefs.edit().apply {
            surface.keys().forEach(::remove)
            ShadeGlassSettings.panelKeys(panel).forEach(::remove)
            panel.components.forEach { comp ->
                remove(comp.mode)
                remove(comp.radius)
                remove(comp.opacity)
                remove(comp.blurOpacity)
            }
            if (control) {
                remove(ShadeGlassSettings.CONTROL_NATIVE_TILE_BLUR)
                remove(ShadeGlassSettings.DISABLE_BACKDROP_ZOOM)
                remove(ShadeGlassSettings.CONTROL_TILE_HUE)
                remove(ShadeGlassSettings.CONTROL_TILE_SATURATION)
                remove(ShadeGlassSettings.CONTROL_TILE_BRIGHTNESS)
                remove(ShadeGlassSettings.CONTROL_TILE_TINT_OPACITY)
                remove(ShadeGlassSettings.CONTROL_OUTLINE)
                remove(ShadeGlassSettings.CONTROL_OUTLINE_WIDTH)
                remove(ShadeGlassSettings.CONTROL_OUTLINE_WIDTH_STEPS)
                remove(ShadeGlassSettings.CONTROL_OUTLINE_OPACITY)
                remove(ShadeGlassSettings.CONTROL_BACKGROUND)
                remove(ShadeGlassSettings.CONTROL_BACKGROUND_RADIUS)
                remove(ShadeGlassSettings.CONTROL_BACKGROUND_BLUR_OPACITY)
                remove(ShadeGlassSettings.CONTROL_BACKGROUND_DARKNESS)
                remove(ShadeGlassSettings.CONTROL_BACKGROUND_BRIGHTNESS)
            }
        }.apply()
        notifyHooks()
        settings.reloadFromPrefs()
        toast(if (settings.isEn) "Panel settings reset" else "Настройки панели сброшены")
    }

    private fun resetMotion() {
        settings.flushPendingCommits()
        prefs.edit().apply {
            (Ba31kAnimationSettings.booleans.keys + Ba31kAnimationSettings.integers.keys).forEach(::remove)
        }.apply()
        notifyHooks()
        settings.reloadFromPrefs()
        toast(if (settings.isEn) "Animation settings reset" else "Настройки анимаций сброшены")
    }

    private fun exportDiagnostics() {
        if (busy) return
        busy = true
        toast(if (settings.isEn) "Collecting diagnostics…" else "Сбор диагностики…")
        executor.execute {
            val file = runCatching { DiagnosticsArchive.create(activity, prefs) }.getOrNull()
            mainHandler.post {
                busy = false
                if (file == null) {
                    toast(if (settings.isEn) "Failed to create diagnostics archive" else "Не удалось создать архив диагностики")
                    return@post
                }
                runCatching {
                    val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.logs", file)
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    activity.startActivity(Intent.createChooser(share, if (settings.isEn) "Export diagnostics" else "Экспорт диагностики"))
                }.onFailure {
                    toast(if (settings.isEn) "Saved archive: ${file.name}" else "Архив сохранён: ${file.name}")
                }
            }
        }
    }

    data class FilePreview(val document: SettingsTransfer.Document, val exportJson: String? = null)
    var filePreview by mutableStateOf<FilePreview?>(null)
        private set

    fun closePreview() {
        filePreview = null
    }

    private fun previewExport(title: String, description: String) {
        settings.flushPendingCommits()
        val snapshot = SettingsTransfer.export(prefs)
        executor.execute {
            val result = runCatching {
                val json = SettingsTransfer.withMetadata(snapshot, SettingsTransfer.Metadata(title, description))
                FilePreview(SettingsTransfer.parseDocument(json), json)
            }
            showPreview(result)
        }
    }

    fun importConfigFromUri(uri: Uri) {
        settings.flushPendingCommits()
        executor.execute {
            showPreview(runCatching {
                val doc = activity.contentResolver.openInputStream(uri)
                    ?.use(SettingsTransfer::readLocalDocument) ?: error("Cannot open config")
                FilePreview(doc)
            })
        }
    }

    private fun showPreview(result: Result<FilePreview>) {
        mainHandler.post {
            if (!disposed) result.onSuccess { filePreview = it }.onFailure {
                toast(activity.getString(R.string.ui_settings_transfer_error, it.message.orEmpty()))
            }
        }
    }

    fun acceptPreview(preview: FilePreview) {
        if (filePreview !== preview) return
        closePreview()
        if (preview.exportJson != null) {
            onRequestExportConfig(preview.document.metadata.title, preview.exportJson)
        } else {
            settings.flushPendingCommits()
            applyConfigDocument(preview.document)
        }
    }

    fun shareCurrent(title: String, description: String = "") {
        settings.flushPendingCommits()
        shareJson(SettingsTransfer.export(prefs), title.take(SettingsTransfer.TITLE_LIMIT), description.take(SettingsTransfer.DESCRIPTION_LIMIT))
    }

    fun sharePreview(preview: FilePreview) {
        shareJson(preview.exportJson ?: return)
    }

    fun shareJson(payload: String, title: String? = null, description: String = "") {
        executor.execute {
            val result = runCatching {
                val directory = java.io.File(activity.cacheDir, "shared-settings").apply { mkdirs() }
                val cutoff = System.currentTimeMillis() - 86_400_000L
                directory.listFiles()?.filter { it.isFile && it.name.startsWith("OFlow-") && it.lastModified() < cutoff }
                    ?.forEach { it.delete() }
                val file = java.io.File.createTempFile("OFlow-", ".json", directory)
                val json = if (title == null) payload else SettingsTransfer.withMetadata(
                    payload, SettingsTransfer.Metadata(title.trim().ifBlank { "OFlow" }.take(SettingsTransfer.TITLE_LIMIT), description.trim())
                )
                SettingsTransfer.parseDocument(json, acceptOutdated = true)
                file.writeText(json)
                FileProvider.getUriForFile(activity, "${activity.packageName}.logs", file)
            }
            mainHandler.post {
                if (disposed) return@post
                runCatching {
                    val uri = result.getOrThrow()
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = android.content.ClipData.newUri(activity.contentResolver, "OFlow", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    activity.startActivity(Intent.createChooser(send, activity.getString(R.string.ui_share_settings)))
                }.onFailure { toast(activity.getString(R.string.ui_settings_transfer_error, it.message.orEmpty())) }
            }
        }
    }

    fun exportConfigToUri(uri: Uri, payload: String) {
        executor.execute {
            val result = runCatching {
                require(payload.isNotBlank())
                activity.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(payload) }
                    ?: error("Write failed")
            }
            mainHandler.post {
                result.onSuccess { toast(if (settings.isEn) "Configuration saved" else "Конфигурация сохранена") }
                    .onFailure { toast(if (settings.isEn) "Config export error" else "Ошибка экспорта конфигурации") }
            }
        }
    }

    private fun openUrl(url: String) {
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            toast(activity.getString(R.string.ui_link_error))
        }
    }

    private fun notifyHooks() {
        runCatching { activity.contentResolver.notifyChange(SettingsProvider.CONTENT_URI, null) }
    }

    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }


}
