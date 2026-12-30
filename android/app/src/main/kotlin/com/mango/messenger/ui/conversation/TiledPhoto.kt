package com.mango.messenger.ui.conversation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.github.panpf.zoomimage.CoilZoomAsyncImage
import com.github.panpf.zoomimage.rememberCoilZoomState
import com.github.panpf.zoomimage.util.Logger

/** Use the authorized original for region decoding. No second download or shared tile cache. */
@Composable
internal fun TiledPhoto(
    original: java.io.File,
    title: String,
    active: Boolean,
    onZoom: (Boolean) -> Unit,
    onError: () -> Unit,
) = key(original) {
    val context = LocalContext.current
    val request = remember(original, context) {
        ImageRequest.Builder(context)
            .data(original)
            .networkCachePolicy(CachePolicy.DISABLED)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .build()
    }
    val state = rememberCoilZoomState(logLevel = Logger.Level.Assert)
    val magnified by remember(state) { derivedStateOf { state.zoomable.userTransform.scaleX > 1.01f } }
    val zoomChanged by rememberUpdatedState(onZoom)
    LaunchedEffect(active, magnified) {
        if (active) zoomChanged(magnified) else state.zoomable.reset()
    }
    state.subsampling.setDisabledTileImageCache(true)
    Box(Modifier.fillMaxSize()) {
        CoilZoomAsyncImage(
            model = request,
            contentDescription = title,
            modifier = Modifier.fillMaxSize(),
            zoomState = state,
            onError = { onError() },
        )
        if (magnified) {
            TextButton(onClick = { state.zoomable.reset() }, modifier = Modifier.align(Alignment.TopEnd)) {
                Text("Сбросить масштаб")
            }
        }
    }
}
