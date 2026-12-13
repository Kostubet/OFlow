package com.cosmod.launcherglass.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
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
        topBarStyle = CouiTopBarStyle.Small,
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
    var avatarEdit by remember { mutableStateOf<AvatarEdit?>(null) }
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
    val name = nickname.text.trim()
    val validName = CommunityApi.NICKNAME.matches(name)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        profile?.let { current ->
            Card(Modifier.fillMaxWidth()) {
                CardListGroup {
                    item {
                        ArrowPreference(
                            title = stringResource(R.string.community_avatar_change),
                            summary = stringResource(when {
                                !current.supportsAvatars -> R.string.community_avatar_unavailable
                                avatarEdit == AvatarEdit.Remove -> R.string.community_avatar_pending_removal
                                avatarEdit is AvatarEdit.Replace -> R.string.community_avatar_pending
                                !validName -> R.string.community_avatar_name_first
                                else -> R.string.community_avatar_public
                            }),
                            startAction = {
                                val change = avatarEdit
                                if (change is AvatarEdit.Replace) {
                                    Icon(remember(change) { BitmapPainter(change.preview.asImageBitmap()) }, null,
                                        Modifier.size(44.dp).clip(CircleShape), tint = Color.Unspecified)
                                } else {
                                    val key = current.avatarKey.takeUnless { change == AvatarEdit.Remove }
                                    CommunityAuthorAvatar(key, Modifier.size(44.dp))
                                }
                            },
                            endActions = { Icon(COUIIcons.Photos, null, Modifier.size(20.dp)) },
                            enabled = !request.busy && current.supportsAvatars && validName,
                            onClick = { picker.launch("image/*") },
                        )
                    }
                    if (avatarEdit != null) item {
                        BasicComponent(title = stringResource(R.string.community_avatar_reset),
                            enabled = !request.busy, onClick = { avatarEdit = null })
                    }
                    if (current.avatarKey != null && avatarEdit != AvatarEdit.Remove) item {
                        BasicComponent(title = stringResource(R.string.community_avatar_remove),
                            enabled = !request.busy, onClick = { avatarEdit = AvatarEdit.Remove })
                    }
                }
            }
            CatalogField(nickname, { nickname = it }, R.string.community_name, 24, enabled = !request.busy)
            Text(stringResource(R.string.community_name_hint), color = COUITheme.colorScheme.labelSecondary,
                style = COUITheme.textStyles.bodyS)
            CatalogField(bio, { bio = it }, R.string.community_social_bio, 280, multiline = true, enabled = !request.busy)
            val description = bio.text.trim()
            val changed = name != current.name || description != current.bio.orEmpty() || avatarEdit != null
            CatalogActionButton(
                stringResource(R.string.community_profile_save),
                enabled = !request.busy && validName && changed,
            ) {
                focus.clearFocus()
                val change = avatarEdit
                request.run({ saveProfile(name, description, change != null, (change as? AvatarEdit.Replace)?.jpeg) }) { saved ->
                    nickname = TextFieldValue(saved.name.orEmpty())
                    bio = TextFieldValue(saved.bio.orEmpty())
                    avatarEdit = null
                    updated(saved, R.string.community_profile_saved)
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
            request.run({
                val jpeg = CommunityAvatar.encode(source, crop)
                AvatarEdit.Replace(jpeg, checkNotNull(CommunityAvatar.decode(jpeg)))
            }) { edited ->
                avatarEdit = edited
                selectedAvatar = null
            }
        }
    }
}

private sealed interface AvatarEdit {
    data object Remove : AvatarEdit
    data class Replace(val jpeg: String, val preview: Bitmap) : AvatarEdit
}
