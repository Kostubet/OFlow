package com.kostubet.cpi.design

import android.app.Activity
import android.content.SharedPreferences
import android.net.Uri
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import java.lang.ref.WeakReference
import androidx.compose.ui.Modifier
import com.cosmod.launcherglass.community.CommunityAccount
import com.cosmod.launcherglass.community.CommunityOAuth
import com.cosmod.launcherglass.ui.rememberCommunityRequest
import com.cosmod.launcherglass.community.CommunityApi
import com.cosmod.launcherglass.ui.CatalogFilter
import com.cosmod.launcherglass.ui.CommunityAdminScreen
import com.cosmod.launcherglass.ui.CommunityCatalogPage
import com.cosmod.launcherglass.ui.CommunityConfigScreen
import com.cosmod.launcherglass.ui.CommunityConnectionsScreen
import com.cosmod.launcherglass.ui.CommunityProfileEditScreen
import com.cosmod.launcherglass.ui.CommunityNotificationsScreen
import com.cosmod.launcherglass.ui.CommunityProfileScreen
import com.cosmod.launcherglass.ui.CommunityPublishScreen
import com.cosmod.launcherglass.ui.SettingsTransfer
import com.cosmod.launcherglass.ui.onextbox.LocalChromeNativeBlurEnabled
import io.github.suqi8.coui.kmp.effect.LocalCOUIMaterialEffectEnabled
import io.github.suqi8.coui.kmp.nav.core.NavDisplay
import io.github.suqi8.coui.kmp.nav.core.NavKey
import io.github.suqi8.coui.kmp.nav.core.rememberNavBackStack
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.serialization.Serializable

class OFlowSession(
    activity: Activity,
    prefs: SharedPreferences,
    isModuleActive: () -> Boolean,
    onLanguageChanged: (String) -> Unit,
    onRequestImportConfig: () -> Unit,
    onRequestExportConfig: (title: String, description: String) -> Unit,
    onRequestTestBannerNotification: () -> Unit = {},
) {
    internal val catalog = Catalog(activity)
    internal val settings = Settings(activity, prefs, onLanguageChanged)
    internal val status = ModuleRuntimeStatus(activity, prefs, isModuleActive)
    internal val actions = ModuleActions(
        activity = activity,
        prefs = prefs,
        settings = settings,
        status = status,
        onRequestImportConfig = onRequestImportConfig,
        onRequestExportConfig = onRequestExportConfig,
        onRequestTestBannerNotification = onRequestTestBannerNotification,
    )
    private val music = BannerSound(activity)
    private var snow: Snowfall? = null
    private var snowHost: WeakReference<FrameLayout>? = null
    private var active = false
    private var snowEnabled = settings.snow
    private var darkMode = false
    internal var communitySignIn by mutableStateOf<CommunityOAuth.Result?>(null)
        private set
    internal var communityFilter by mutableStateOf(CatalogFilter.ALL)
    internal var communityRevision by mutableIntStateOf(0)
    internal var communityEntry by mutableStateOf<CommunityApi.Entry?>(null)
    internal var communityInboxRequest by mutableIntStateOf(0)
    internal var communityUnread by mutableIntStateOf(0)

    internal fun communitySnapshot(): String {
        return SettingsTransfer.export(settings.sharedPrefs)
    }

    internal fun communityProfileChanged() {
        communityUnread = 0
        communityRevision++
    }

    internal fun onCommunitySignInResult(result: Any) {
        communitySignIn = result as? CommunityOAuth.Result
    }

    fun clearCommunitySignIn() {
        communitySignIn = null
    }

    fun openHapticStudio() {
        actions.openHapticStudio()
    }

    fun attachSnow(activity: Activity) {
        snowHost = WeakReference(activity.findViewById(android.R.id.content))
        if (snowEnabled) ensureSnow()
    }

    private fun ensureSnow(): Snowfall? {
        snow?.let { return it }
        val content = snowHost?.get() ?: return null
        return Snowfall(content.context).also {
            it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            content.addView(it, FrameLayout.LayoutParams(-1, -1))
            snow = it
        }
    }

    fun updateVisualState(dark: Boolean, snowOn: Boolean, melodyOn: Boolean) {
        darkMode = dark
        snowEnabled = snowOn
        val view = if (snowOn && active) ensureSnow() else snow
        view?.update(active && snowEnabled, dark)
        if (!melodyOn) music.stop()
    }

    fun playMelody() {
        if (settings.melody) music.play()
    }

    fun onResume() {
        active = true
        if (snowEnabled) ensureSnow()?.update(true, darkMode) else snow?.update(false, darkMode)
        status.refresh()
    }

    fun onPause() {
        active = false
        snow?.update(false, darkMode)
        music.stop()
        settings.flushPendingCommits()
    }

    fun onDestroy() {
        active = false
        settings.flushPendingCommits()
        music.stop()
        snow?.update(false, darkMode)
        snow = null
        snowHost = null
        status.release()
        actions.release()
    }

    fun refreshStatus() {
        status.refresh()
    }

    fun importConfig(uri: Uri) {
        actions.importConfigFromUri(uri)
    }

    fun exportConfig(uri: Uri, title: String, description: String) {
        actions.exportConfigToUri(uri, title, description)
    }
}

@Serializable
private sealed interface Route : NavKey {
    @Serializable data object Home : Route
    @Serializable data class Details(val id: String) : Route
    @Serializable data class CommunityConfig(val id: String, val commentId: String? = null) : Route
    @Serializable data class CommunityProfile(val id: String) : Route
    @Serializable data class CommunityAdministration(val id: String?) : Route
    @Serializable data class CommunityConnections(val id: String, val outgoing: Boolean) : Route
    @Serializable data object CommunityEditProfile : Route
    @Serializable data class CommunityPublish(val nickname: String) : Route
    @Serializable data object CommunityInbox : Route
}

@Composable
fun OFlowRoot(
    session: OFlowSession,
    onSystemBars: (dark: Boolean) -> Unit,
) {
    val settings = session.settings
    val dark = when (settings.theme) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }
    LaunchedEffect(dark, settings.snow, settings.melody) {
        session.updateVisualState(dark, settings.snow, settings.melody)
        onSystemBars(dark)
    }
    val colors = remember(dark) { cpiColorScheme(dark) }
    COUITheme(colors = colors) {
        CompositionLocalProvider(
            LocalCouiBlurEnabled provides settings.material,
            LocalCOUIMaterialEffectEnabled provides settings.material,
            LocalChromeNativeBlurEnabled provides settings.material,
        ) {
            val backStack = rememberNavBackStack<Route>(Route.Home)
            val back: () -> Unit = remember(backStack) {
                { if (backStack.size > 1) backStack.removeAt(backStack.lastIndex) }
            }
            val openConfig: (String, String?) -> Unit = { id, commentId ->
                val route = Route.CommunityConfig(id, commentId)
                if (backStack.lastOrNull() != route) backStack.add(route)
            }
            val openProfile: (String) -> Unit = { id ->
                val route = Route.CommunityProfile(id)
                if (backStack.lastOrNull() != route) backStack.add(route)
            }
            val open: (String) -> Unit = remember(backStack, session.catalog) {
                { id ->
                    if (id == "haptic") {
                        session.openHapticStudio()
                    } else if (id in session.catalog.byId) {
                        val route = Route.Details(id)
                        val existing = backStack.indexOf(route)
                        if (existing < 0) backStack.add(route)
                        else while (backStack.lastIndex > existing) backStack.removeAt(backStack.lastIndex)
                    }
                }
            }
            val ownProfileRequest = rememberCommunityRequest()
            val openOwnProfile: () -> Unit = {
                if (!CommunityAccount.configured) open("account")
                else ownProfileRequest.run({
                    runCatching { identity?.let { profile() } }.getOrNull()
                }) { current ->
                    val route = current?.id ?: current?.name?.let { "@$it" }
                    if (route != null) openProfile(route) else open("account")
                }
            }
            LaunchedEffect(session.communitySignIn) {
                if (session.communitySignIn != null && backStack.lastOrNull() != Route.Details("account")) {
                    open("account")
                }
            }
            LaunchedEffect(session.communityInboxRequest) {
                if (session.communityInboxRequest > 0) {
                    session.communityInboxRequest = 0
                    if (backStack.lastOrNull() != Route.CommunityInbox) {
                        open("community")
                        backStack.add(Route.CommunityInbox)
                    }
                }
            }
            NavDisplay(backStack, modifier = Modifier.fillMaxSize(), onBack = back) {
                entry<Route.Home> {
                    RootPages(
                        catalog = session.catalog,
                        settings = settings,
                        status = session.status,
                        actions = session.actions,
                        open = open,
                        onMelody = { session.playMelody() },
                        onProfile = openOwnProfile,
                        active = backStack.lastOrNull() == Route.Home,
                    )
                }
                entry<Route.Details> { route ->
                    if (route.id == "community") CommunityCatalogPage(
                        snapshot = session::communitySnapshot,
                        filter = session.communityFilter,
                        refreshRevision = session.communityRevision,
                        onFilterSelected = { session.communityFilter = it },
                        onOpenConfig = {
                            session.communityEntry = it
                            openConfig(it.id, null)
                        },
                        onOpenPublish = { backStack.add(Route.CommunityPublish(it)) },
                        onAccount = { open("account") },
                        onInbox = { backStack.add(Route.CommunityInbox) },
                        unread = session.communityUnread,
                        onUnreadChanged = { session.communityUnread = it },
                        onBack = back,
                    ) else DetailPage(
                        catalog = session.catalog,
                        settings = settings,
                        status = session.status,
                        actions = session.actions,
                        session = session,
                        page = session.catalog[route.id],
                        onOpenProfile = openProfile,
                        onEditProfile = { backStack.add(Route.CommunityEditProfile) },
                        open = open,
                        back = back,
                    )
                }
                entry<Route.CommunityConfig> { route ->
                    CommunityConfigScreen(
                        configId = route.id,
                        highlightedCommentId = route.commentId,
                        initialEntry = session.communityEntry?.takeIf { it.id == route.id },
                        snapshot = session::communitySnapshot,
                        onApply = session.actions::applyConfigDocument,
                        onOpenAuthor = openProfile,
                        onAccount = { open("account") },
                        onRemoved = { session.communityRevision++; back() },
                        onBack = back,
                        revision = session.communityRevision,
                    )
                }
                entry<Route.CommunityProfile> { route ->
                    CommunityProfileScreen(
                        route.id, back, { openConfig(it, null) }, { open("account") },
                        onConnections = { id, outgoing -> backStack.add(Route.CommunityConnections(id, outgoing)) },
                        onEdit = { backStack.add(Route.CommunityEditProfile) },
                        onManage = { backStack.add(Route.CommunityAdministration(it)) },
                        revision = session.communityRevision,
                    )
                }
                entry<Route.CommunityAdministration> { route ->
                    CommunityAdminScreen(route.id, back, { session.communityRevision++ }) {
                        backStack.add(Route.CommunityAdministration(it))
                    }
                }
                entry<Route.CommunityConnections> { route ->
                    CommunityConnectionsScreen(route.id, route.outgoing, back, openProfile)
                }
                entry<Route.CommunityEditProfile> {
                    CommunityProfileEditScreen(back, session::communityProfileChanged)
                }
                entry<Route.CommunityPublish> { route ->
                    CommunityPublishScreen(route.nickname, session::communitySnapshot,
                        onPublished = {
                            session.communityFilter = CatalogFilter.MINE
                            session.communityRevision++
                            back()
                        }, onBack = back)
                }
                entry<Route.CommunityInbox> {
                    CommunityNotificationsScreen(back, openProfile, openConfig, { open("account") },
                        onUnreadChanged = { session.communityUnread = it })
                }
            }
        }
    }
}
