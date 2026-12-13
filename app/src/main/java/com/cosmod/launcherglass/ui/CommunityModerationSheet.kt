package com.cosmod.launcherglass.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.community.CommunitySocialApi
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.theme.COUITheme

@Composable
internal fun CommunityModerationSheet(
    configId: String,
    onDismiss: () -> Unit,
    onRemoved: () -> Unit,
    commentId: String? = null,
) {
    val context = LocalContext.current.applicationContext
    val request = rememberCommunityRequest()
    var reason by rememberSaveable(configId, commentId, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue())
    }
    val dismiss = { if (!request.busy) onDismiss() }
    CouiConfirmation(
        show = true,
        title = stringResource(R.string.community_social_moderate),
        summary = stringResource(R.string.community_social_moderation_hint),
        negativeText = stringResource(android.R.string.cancel),
        positiveText = stringResource(R.string.community_remove_action),
        onDismissRequest = dismiss,
        onNegative = dismiss,
        onPositive = {
            val value = reason.text.trim()
            request.run({ CommunitySocialApi.moderate(context, configId, commentId, value) }) { onRemoved() }
        },
        onDismissFinished = {},
        positiveEnabled = !request.busy && reason.text.isNotBlank(),
        negativeEnabled = !request.busy,
        useCouiWindow = true,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CatalogField(reason, { reason = it }, R.string.community_social_moderation_field, 400,
                    multiline = true, enabled = !request.busy)
                if (request.busy) CommunityLoading()
                else if (request.status != 0) Text(stringResource(request.status), color = COUITheme.colorScheme.labelTheme)
            }
        },
    )
}
