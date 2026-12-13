package com.cosmod.launcherglass.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.community.AvatarCrop
import com.cosmod.launcherglass.community.AvatarCropRenderer
import com.cosmod.launcherglass.community.CommunityAvatar
import io.github.suqi8.coui.kmp.basic.Slider
import io.github.suqi8.coui.kmp.basic.Text
import io.github.suqi8.coui.kmp.layout.DialogButtonBar
import io.github.suqi8.coui.kmp.layout.DialogButtonBarAction
import io.github.suqi8.coui.kmp.overlay.OverlayBottomSheet
import io.github.suqi8.coui.kmp.theme.COUITheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun CommunityAvatarCrop(
    uri: Uri,
    request: CommunityRequest,
    onDismiss: () -> Unit,
    onSelect: (Bitmap, AvatarCrop) -> Unit,
) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    // Release the displayed bitmap with the sheet. The graphics renderer may still hold its
    // pixels after disposal, so only the unshared JPEG buffer is explicitly recycled.
    var image by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var loadFailed by remember(uri) { mutableStateOf(false) }
    LaunchedEffect(uri, resolver) {
        try {
            image = withContext(Dispatchers.IO) { CommunityAvatar.openCrop(resolver, uri) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadFailed = true
        }
    }

    val dismiss = { if (!request.busy) onDismiss() }
    val source = image
    var crop by remember(source) { mutableStateOf(source?.let { AvatarCrop.centered(it) }) }
    OverlayBottomSheet(
        show = true,
        title = stringResource(R.string.community_avatar_crop_title),
        onDismissRequest = dismiss,
        renderInRootScaffold = false,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val selection = crop
            if (source != null && selection != null) {
                val gestures = stringResource(R.string.community_avatar_crop_gestures)
                AvatarCropPreview(
                    source = source,
                    crop = selection,
                    enabled = !request.busy,
                    onTransform = { anchor, pan, zoom ->
                        val current = crop
                        if (current != null) {
                            crop = current.transform(source, current.zoom * zoom, anchor.x, anchor.y, pan.x, pan.y)
                        }
                    },
                    modifier = Modifier.widthIn(max = 224.dp).fillMaxWidth().aspectRatio(1f)
                        .semantics { contentDescription = gestures },
                )
                Text(gestures, color = COUITheme.colorScheme.labelSecondary, style = COUITheme.textStyles.bodyM)
                val zoomLabel = stringResource(R.string.community_avatar_crop_zoom)
                Slider(
                    value = selection.zoom,
                    onValueChange = { zoom -> crop = crop?.transform(source, zoom) },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = zoomLabel },
                    valueRange = AvatarCrop.MIN_ZOOM..AvatarCrop.MAX_ZOOM,
                    enabled = !request.busy,
                )
                Text(stringResource(R.string.community_avatar_public), color = COUITheme.colorScheme.labelSecondary,
                    style = COUITheme.textStyles.bodyM)
            } else if (loadFailed) {
                Text(stringResource(R.string.community_avatar_crop_error), style = COUITheme.textStyles.bodyM)
            }

            when {
                request.busy || source == null && !loadFailed -> CommunityLoading()
                request.status != 0 -> Text(stringResource(request.status), style = COUITheme.textStyles.bodyM)
            }
            DialogButtonBar(
                negative = DialogButtonBarAction(stringResource(android.R.string.cancel), enabled = !request.busy,
                    onClick = dismiss),
                positive = DialogButtonBarAction(
                    text = stringResource(R.string.community_avatar_crop_select),
                    enabled = source != null && selection != null && !request.busy,
                    recommended = true,
                    onClick = {
                        // Read the latest state even if the last gesture has not recomposed yet.
                        if (source != null && !request.busy) crop?.let { onSelect(source, it) }
                    },
                ),
            )
        }
    }
}

@Composable
private fun AvatarCropPreview(
    source: Bitmap,
    crop: AvatarCrop,
    enabled: Boolean,
    onTransform: (anchor: Offset, pan: Offset, zoom: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val renderer = remember { AvatarCropRenderer() }
    val transform by rememberUpdatedState(onTransform)
    val selected by rememberUpdatedState(crop)
    Canvas(
        modifier = modifier.clipToBounds()
            .pointerInput(source, enabled) {
                if (!enabled) return@pointerInput
                detectTransformGestures(panZoomLock = true) { center, pan, zoom, _ ->
                    val edge = size.width.toFloat()
                    if (edge > 0f) transform(center / edge, pan / edge, zoom)
                }
            }
            .drawWithCache {
                val frame = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(Rect(0f, 0f, size.width, size.height))
                    addOval(Rect(0f, 0f, size.width, size.height))
                }
                val stroke = Stroke(width = 1.dp.toPx())
                onDrawWithContent {
                    drawContent()
                    drawPath(frame, Color.Black.copy(alpha = 0.52f))
                    drawCircle(Color.White, radius = (size.minDimension - stroke.width) * 0.5f,
                        style = stroke)
                }
            },
    ) {
        renderer.draw(drawContext.canvas.nativeCanvas, size.width, source, selected)
    }
}
