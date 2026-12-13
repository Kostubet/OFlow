package com.cosmod.launcherglass.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.community.CommunitySocialApi
import io.github.suqi8.coui.kmp.basic.Icon
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.icon.COUIIcons
import io.github.suqi8.coui.kmp.icon.basic.Check
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ProfilePrefixTag(prefix: CommunitySocialApi.ProfilePrefix, modifier: Modifier = Modifier) {
    val color = Color(prefix.rgb or 0xff000000.toInt())
    Text(
        text = prefix.text,
        modifier = modifier.background(color, RoundedCornerShape(6.dp)).padding(horizontal = 5.dp, vertical = 2.dp),
        color = if (color.luminance() > 0.18f) Color.Black else Color.White,
        style = COUITheme.textStyles.bodyS, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun CommunityProfileBadge(isDev: Boolean, kind: String?, pictureKey: String?) {
    when {
        isDev -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            VerifiedIcon(R.string.community_social_developer)
            Text(stringResource(R.string.community_social_dev_label), color = COUITheme.colorScheme.labelTheme, style = COUITheme.textStyles.bodyS)
        }
        kind == "standard" -> VerifiedIcon(R.string.community_social_verified)
        kind == "custom" && pictureKey != null -> {
            val context = LocalContext.current.applicationContext
            val bitmap by produceState<Bitmap?>(null, pictureKey) {
                value = null
                try {
                    value = withContext(Dispatchers.IO) { CommunitySocialApi.badge(context, pictureKey)?.let(::badgeBitmap) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // A badge image does not block the rest of the profile.
                }
            }
            bitmap?.let { image ->
                val painter = remember(image) { BitmapPainter(image.asImageBitmap()) }
                Icon(painter, stringResource(R.string.community_social_verified), Modifier.size(20.dp), tint = Color.Unspecified)
            }
        }
    }
}

@Composable
private fun VerifiedIcon(description: Int) {
    val color = COUITheme.colorScheme.labelTheme
    Icon(COUIIcons.Basic.Check, stringResource(description),
        Modifier.size(17.dp).background(color, CircleShape).padding(2.dp),
        tint = if (color.luminance() > 0.18f) Color.Black else Color.White)
}

private fun badgeBitmap(encoded: String): Bitmap? {
    if (encoded.length > 43692) return null
    val data = Base64.decode(encoded, Base64.NO_WRAP)
    if (data.size > 32768) return null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
    if (options.outMimeType != "image/png" || options.outWidth !in 1..72 || options.outHeight !in 1..72) return null
    return BitmapFactory.decodeByteArray(data, 0, data.size)
}

@Composable
internal fun rememberProfilePrefixes(
    ids: List<String>,
    revision: Int = 0,
): State<Map<String, CommunitySocialApi.ProfilePrefix>> {
    val context = LocalContext.current.applicationContext
    val known = remember(revision) { mutableMapOf<String, CommunitySocialApi.ProfilePrefix?>() }
    return produceState<Map<String, CommunitySocialApi.ProfilePrefix>>(emptyMap(), ids, revision) {
        val missing = ids.filterNot(known::containsKey)
        try {
            if (missing.isNotEmpty()) {
                val labels = withContext(Dispatchers.IO) { CommunitySocialApi.prefixes(context, missing) }
                for (id in missing) known[id] = labels[id]
            }
            value = ids.mapNotNull { id -> known[id]?.let { id to it } }.toMap()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Profile names remain available when the optional label lookup fails.
        }
    }
}
