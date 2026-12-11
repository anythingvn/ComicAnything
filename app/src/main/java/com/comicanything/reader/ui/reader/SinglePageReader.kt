package com.comicanything.reader.ui.reader

import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.comicanything.reader.data.model.ComicItem
import com.comicanything.reader.data.model.ReadingMode

@Composable
fun SinglePageReader(
    comic: ComicItem,
    state: ReaderUiState,
    viewModel: ReaderViewModel
) {
    val currentState by rememberUpdatedState(state)
    val zoom = rememberPageZoom(state.currentPage)
    val isRtl = { currentState.readingMode == ReadingMode.RTL }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(zoom) {
                detectPageTaps(
                    onLeftTap = { viewModel.turnPage(forward = isRtl()) },
                    onRightTap = { viewModel.turnPage(forward = !isRtl()) },
                    onMiddleTap = { viewModel.toggleControls() },
                    onDoubleTap = { zoom.toggle(it, size) }
                )
            }
            .pointerInput(zoom) {
                detectTransformGestures { _, pan, gestureZoom, _ -> zoom.transform(pan, gestureZoom, size) }
            },
        contentAlignment = Alignment.Center
    ) {
        when {
            state.currentPageBitmap != null -> {
                val bitmap = state.currentPageBitmap!!
                ComicPageImage(
                    page = bitmap,
                    contentDescription = "${comic.title}, page ${state.currentPage}",
                    state = state,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer(
                            scaleX = zoom.scale,
                            scaleY = zoom.scale,
                            translationX = zoom.offset.x,
                            translationY = zoom.offset.y
                        )
                )
            }
            state.pageLoadError != null -> {
                val error = state.pageLoadError!!
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = null,
                        tint = Color.Gray,
                        modifier = Modifier.size(64.dp)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = error,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }
            }
            else -> {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
