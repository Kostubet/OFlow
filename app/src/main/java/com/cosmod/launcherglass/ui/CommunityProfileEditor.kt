package com.cosmod.launcherglass.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.community.CommunityApi
import com.cosmod.launcherglass.community.CommunityAvatar
import com.kostubet.cpi.design.CouiPageScaffold
import com.kostubet.cpi.design.CouiTopBarStyle
import com.kostubet.cpi.design.PageList
import io.github.suqi8.coui.kmp.basic.BasicComponent
import io.github.suqi8.coui.kmp.basic.Card
import io.github.suqi8.coui.kmp.basic.CardListGroup
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Photos
import io.github.suqi8.coui.kmp.preference.ArrowPreference
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
internal fun CommunityProfileEditScreen(onBack: () -> Unit, onChanged: () -> Unit) {
    val request = rememberCommunityRequest()
    BackHandler(enabled = request.busy) {}
    CouiPageScaffold(
        title = stringResource(R.string.community_social_edit_profile),
        onBack = { if (!request.busy) onBack() },
        topBarStyle = CouiTopBarStyle.Refreshed,
        topBarGlowEnabled = false, topBarBlurOnScroll = true,
    ) { chrome ->
        PageList(chrome, chrome.contentPadding, rememberLazyListState()) {
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    CommunityProfileEditor(request, onChanged = { onChanged() })
                }
            }
        }
    }
}

@Composable
internal fun CommunityProfileEditor(
    request: CommunityRequest = rememberCommunityRequest(),
    onChanged: (CommunityApi.Profile) -> Unit,
) {
    val focus = LocalFocusManager.current
    var profile by remember { mutableStateOf<CommunityApi.Profile?>(null) }
    var nickname by remember { mutableStateOf(TextFieldValue()) }
    var bio by remember { mutableStateOf(TextFieldValue()) }
    var selectedAvatar by remember { mutableStateOf<Uri?>(null) }
    var removeAvatar by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            request.status = 0
            selectedAvatar = uri
        }
    }

    fun load() {
        request.run({ profile() }) {
            profile = it
            nickname = TextFieldValue(it.name.orEmpty())
            bio = TextFieldValue(it.bio.orEmpty())
        }
    }
    fun updated(value: CommunityApi.Profile, message: Int) {
        profile = value
        request.status = message
        onChanged(value)
    }

    LaunchedEffect(Unit) { load() }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        profile?.let { current ->
            Card(Modifier.fillMaxWidth()) {
                CardListGroup {
                    item {
                        ArrowPreference(
                            title = stringResource(R.string.community_avatar_change),
                            summary = stringResource(when {
                                !current.supportsAvatars -> R.string.community_avatar_unavailable
                                current.name == null -> R.string.community_avatar_name_first
                                else -> R.string.community_avatar_public
                            }),
                            startAction = { CommunityAuthorAvatar(current.avatarKey, Modifier.size(48.dp)) },
                            endActions = { Icon(COUIIcons.Photos, null, Modifier.size(20.dp)) },
                            enabled = !request.busy && current.supportsAvatars && current.name != null,
                            onClick = { picker.launch("image/*") },
                        )
                    }
                    if (current.avatarKey != null) item {
                        BasicComponent(title = stringResource(R.string.community_avatar_remove),
                            enabled = !request.busy, onClick = { removeAvatar = true })
                    }
                }
            }
            CatalogField(nickname, { nickname = it }, R.string.community_name, 24, enabled = !request.busy)
            Text(stringResource(R.string.community_name_hint), color = COUITheme.colorScheme.labelSecondary)
            val name = nickname.text.trim()
            CatalogActionButton(
                stringResource(R.string.community_save_name),
                enabled = !request.busy && name != current.name && CommunityApi.NICKNAME.matches(name),
            ) {
                focus.clearFocus()
                request.run({ setName(name); profile() }) {
                    nickname = TextFieldValue(it.name.orEmpty())
                    updated(it, R.string.community_saved)
                }
            }
            CatalogField(bio, { bio = it }, R.string.community_social_bio, 280, multiline = true, enabled = !request.busy)
            CatalogActionButton(
                stringResource(R.string.community_social_save_bio),
                enabled = !request.busy && current.name != null && bio.text.trim() != current.bio.orEmpty(),
            ) {
                focus.clearFocus()
                val description = bio.text.trim()
                request.run({ setBio(description) }) { saved ->
                    bio = TextFieldValue(saved.orEmpty())
                    updated(current.copy(bio = saved), R.string.community_saved)
                }
            }
        }
        if (request.busy) CommunityLoading()
        else if (request.status != 0) {
            Card(Modifier.fillMaxWidth()) {
                BasicComponent(title = stringResource(request.status))
                if (profile == null) ArrowPreference(stringResource(R.string.community_retry), onClick = ::load)
            }
        }
    }
    selectedAvatar?.let { uri ->
        CommunityAvatarCrop(uri, request, onDismiss = { selectedAvatar = null }) { source, crop ->
            request.run({ setAvatar(CommunityAvatar.encode(source, crop)) }) { key ->
                selectedAvatar = null
                profile?.let { updated(it.copy(avatarKey = key), R.string.community_avatar_saved) }
            }
        }
    }
    if (removeAvatar) CommunityConfirm(R.string.community_avatar_remove, R.string.community_avatar_remove_hint,
        dismiss = { removeAvatar = false }) {
        removeAvatar = false
        request.run({ setAvatar(null) }) {
            profile?.let { updated(it.copy(avatarKey = null), R.string.community_saved) }
        }
    }
}
