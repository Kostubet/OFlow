package com.cosmod.launcherglass.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.community.CommunitySocialApi
import com.cosmod.launcherglass.community.CommunitySocialApi.ProfileAdmin
import com.cosmod.launcherglass.community.CommunitySocialApi.ProfilePrefix
import com.kostubet.cpi.design.CouiPageScaffold
import com.kostubet.cpi.design.PageList
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.IconButton
import io.github.suqi8.coui.kmp.basic.RadioButton
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.basic.Check
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.preference.SwitchPreference
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun CommunityAdminScreen(
    profileId: String?,
    onBack: () -> Unit,
    onChanged: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val request = rememberCommunityRequest()
    BackHandler(enabled = request.busy) {}
    CouiPageScaffold(
        title = stringResource(R.string.community_admin_title),
        onBack = { if (!request.busy) onBack() },
        topBarGlowEnabled = false, topBarBlurOnScroll = true,
    ) { chrome ->
        PageList(chrome, chrome.contentPadding, rememberLazyListState()) {
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (profileId == null) AdminSearch(onSelect)
                    else AdminEditor(profileId, request, onChanged)
                }
            }
        }
    }
}

@Composable
private fun AdminSearch(onSelect: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    val nickname = query.text.trim().removePrefix("@")
    var people by remember(nickname) { mutableStateOf(emptyList<CommunitySocialApi.Author>()) }
    var status by remember(nickname) { mutableStateOf(R.string.community_admin_search_hint) }
    var searching by remember(nickname) { mutableStateOf(false) }
    LaunchedEffect(nickname) {
        if (!nickname.matches(Regex("[A-Za-z0-9_]{1,24}"))) return@LaunchedEffect
        searching = true
        delay(300)
        try {
            people = withContext(Dispatchers.IO) { CommunitySocialApi.mentionProfiles(context, nickname) }
            status = R.string.community_admin_no_profiles
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            status = R.string.community_error
        } finally {
            searching = false
        }
    }
    CatalogField(query, { query = it }, R.string.community_admin_search, 25)
    if (searching) CommunityLoading()
    else if (people.isEmpty()) Text(stringResource(status), color = COUITheme.colorScheme.labelSecondary)
    else Card(Modifier.fillMaxWidth()) {
        CardListGroup {
            people.forEach { person ->
                item(key = person.id) {
                    ArrowPreference(title = stringResource(R.string.community_handle, person.nickname),
                        startAction = { CommunityAuthorAvatar(person.avatarKey) },
                        onClick = { onSelect(person.id) })
                }
            }
        }
    }
}

@Composable
private fun AdminEditor(id: String, request: CommunityRequest, onChanged: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var profile by remember(id) { mutableStateOf<CommunitySocialApi.Profile?>(null) }
    var saved by remember(id) { mutableStateOf<ProfileAdmin?>(null) }
    fun load() {
        request.run({
            val user = CommunitySocialApi.profile(context, id)
            user to if (user?.viewerIsDev == true) CommunitySocialApi.administration(context, id) else null
        }) { (user, permissions) ->
            profile = user
            saved = permissions
            if (user == null) request.status = R.string.community_social_profile_missing
            else if (!user.viewerIsDev) request.status = R.string.community_admin_access
        }
    }
    LaunchedEffect(id) { load() }
    val user = profile
    val current = saved
    if (user != null && current != null) {
        fun save(change: () -> Unit) {
            request.run({
                change()
                CommunitySocialApi.administration(context, id)
            }) {
                saved = it
                request.status = R.string.community_saved
                onChanged()
            }
        }
        Card(Modifier.fillMaxWidth()) {
            BasicComponent(title = stringResource(R.string.community_handle, user.author.nickname),
                startAction = { CommunityAuthorAvatar(user.author.avatarKey, Modifier.size(44.dp)) },
                endActions = { CommunityProfileBadge(user.isDev, current.badgeKind, current.badgeKey) })
        }
        if (user.isDev) {
            Text(stringResource(R.string.community_admin_owner_fixed), color = COUITheme.colorScheme.labelSecondary)
        } else {
            var configs by remember(current.moderateConfigs) { mutableStateOf(current.moderateConfigs) }
            var comments by remember(current.moderateComments) { mutableStateOf(current.moderateComments) }
            SocialHeading(R.string.community_admin_permissions)
            Card(Modifier.fillMaxWidth()) {
                CardListGroup {
                    item {
                        SwitchPreference(checked = configs, onCheckedChange = { configs = it },
                            title = stringResource(R.string.community_admin_configs), enabled = !request.busy)
                    }
                    item {
                        SwitchPreference(checked = comments, onCheckedChange = { comments = it },
                            title = stringResource(R.string.community_admin_comments), enabled = !request.busy)
                    }
                }
            }
            CatalogActionButton(stringResource(R.string.community_admin_save_permissions),
                !request.busy && (configs != current.moderateConfigs || comments != current.moderateComments)) {
                val allowConfigs = configs
                val allowComments = comments
                save { CommunitySocialApi.setAdminPermissions(context, id, allowConfigs, allowComments) }
            }
            BadgeEditor(current, request) { kind, png ->
                save { CommunitySocialApi.setVerification(context, id, kind, png) }
            }
        }
        PrefixEditor(current.prefix, !request.busy) { text, rgb ->
            save { CommunitySocialApi.setPrefix(context, id, text, rgb) }
        }
    }
    if (request.busy) CommunityLoading()
    else if (request.status != 0) {
        Text(stringResource(request.status), color = COUITheme.colorScheme.labelSecondary)
        if (current == null && request.status != R.string.community_admin_access) {
            CatalogActionButton(stringResource(R.string.community_retry), true, onClick = ::load)
        }
    }
}

@Composable
private fun BadgeEditor(current: ProfileAdmin, request: CommunityRequest, onSave: (String?, String?) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    var kind by remember(current.badgeKind) { mutableStateOf(current.badgeKind) }
    var custom by remember(current.badgeKey) { mutableStateOf<CommunityAdminBadge?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) request.run({
            try {
                CommunityAdminBadge.read(resolver, uri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }) { result ->
            if (result == null) request.status = R.string.community_admin_badge_invalid
            else {
                custom = result
                kind = "custom"
            }
        }
    }
    SocialHeading(R.string.community_admin_badge)
    Card(Modifier.fillMaxWidth()) {
        CardListGroup {
            listOf(null to R.string.community_admin_badge_none, "standard" to R.string.community_admin_badge_standard,
                "custom" to R.string.community_admin_badge_custom).forEach { (value, label) ->
                item {
                    val choose = { kind = value }
                    BasicComponent(title = stringResource(label), enabled = !request.busy, onClick = choose,
                        startAction = { RadioButton(kind == value, choose, enabled = !request.busy) },
                        endActions = {
                            val image = custom
                            if (value == "custom" && image != null) {
                                Icon(remember(image) { BitmapPainter(image.bitmap.asImageBitmap()) },
                                    stringResource(R.string.community_admin_badge_selected),
                                    Modifier.size(28.dp), tint = Color.Unspecified)
                            } else CommunityProfileBadge(false, value, current.badgeKey)
                        })
                }
            }
            if (kind == "custom") item {
                ArrowPreference(title = stringResource(R.string.community_admin_badge_select),
                    enabled = !request.busy, onClick = { picker.launch("image/png") })
            }
        }
    }
    val changed = if (kind == "custom") custom != null else kind != current.badgeKind
    CatalogActionButton(stringResource(R.string.community_admin_badge_save), !request.busy && changed) {
        onSave(kind, custom?.base64.takeIf { kind == "custom" })
    }
}

private val tagPalette = listOf("2672E5", "7154D9", "C24486", "D63A40", "EA891C", "198561")

@Composable
private fun PrefixEditor(saved: ProfilePrefix?, enabled: Boolean, onSave: (String, Int?) -> Unit) {
    var tag by remember(saved) { mutableStateOf(TextFieldValue(saved?.text.orEmpty())) }
    var hex by remember(saved) {
        mutableStateOf(TextFieldValue(saved?.rgb?.let { "%06X".format(it) } ?: tagPalette.first()))
    }
    val rgb = hex.text.removePrefix("#").takeIf { it.matches(Regex("[a-fA-F0-9]{6}")) }?.toInt(16)
    val text = tag.text.trim()
    val preview = if (text.isEmpty() || rgb == null) null else ProfilePrefix(text, rgb)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SocialHeading(R.string.community_admin_tag)
        preview?.let { ProfilePrefixTag(it) }
    }
    CatalogField(tag, { tag = it }, R.string.community_admin_tag_text, 20, enabled = enabled)
    Text(stringResource(R.string.community_admin_tag_hint), color = COUITheme.colorScheme.labelSecondary,
        style = COUITheme.textStyles.bodyS)
    val label = stringResource(R.string.community_admin_tag_color)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        tagPalette.forEach { code ->
            val color = code.toInt(16)
            IconButton(onClick = { hex = TextFieldValue(code) }, enabled = enabled,
                modifier = Modifier.semantics { contentDescription = "$label #$code"; selected = rgb == color },
                material = false, backgroundColor = Color(color or 0xff000000.toInt())) {
                if (rgb == color) Icon(COUIIcons.Basic.Check, null, Modifier.size(19.dp), tint = Color.White)
            }
        }
    }
    CatalogField(hex, { hex = it }, R.string.community_admin_tag_hex, 7, enabled = enabled)
    CatalogActionButton(stringResource(R.string.community_admin_tag_save),
        enabled && (text.isEmpty() || rgb != null) && preview != saved) {
        onSave(text, preview?.rgb)
    }
}
