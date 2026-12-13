package com.cosmod.launcherglass.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.cosmod.launcherglass.community.CommunityAccount
import com.cosmod.launcherglass.community.CommunityAvatar
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.extended.Contacts
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun CommunityAuthorAvatar(avatarKey: String?, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val bitmap by produceState<Pair<String, Bitmap>?>(null, avatarKey, context) {
        value = null
        if (avatarKey != null && CommunityAccount.configured) {
            try {
                value = withContext(Dispatchers.IO) {
                    CommunityAvatar.load(CommunityAccount.get(context), avatarKey)?.let { avatarKey to it }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failed thumbnail request never blocks the catalog row.
            }
        }
    }
    val image = bitmap?.takeIf { it.first == avatarKey }?.second
    if (image != null) {
        Icon(BitmapPainter(image.asImageBitmap()), null, modifier.size(34.dp).clip(CircleShape),
            tint = Color.Unspecified)
    } else {
        Icon(COUIIcons.Contacts, null, modifier.size(34.dp), tint = COUITheme.colorScheme.labelTheme)
    }
}
