package com.comicanything.reader.ui.reader

import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

fun spreadPagesFor(currentPage: Int, totalPages: Int): Pair<Int, Int?> {
    if (currentPage <= 1) return 1 to null
    val left = if (currentPage % 2 == 0) currentPage else currentPage - 1
    val right = (left + 1).takeIf { it <= totalPages }
    return left to right
}

@Composable
fun DualPageSpreadReader(state: ReaderUiState, viewModel: ReaderViewModel) {
    val (leftPage, rightPage) = spreadPagesFor(state.currentPage, state.totalPages)

    val zoom = rememberPageZoom(state.currentPage)

    Row(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(zoom) {
                detectPageTaps(
                    onLeftTap = { viewModel.turnPage(forward = false) },
                    onRightTap = { viewModel.turnPage(forward = true) },
                    onMiddleTap = { viewModel.toggleControls() },
                    onDoubleTap = { zoom.toggle(it, size) }
                )
            }
            .pointerInput(zoom) {
                detectTransformGestures { _, pan, gestureZoom, _ -> zoom.transform(pan, gestureZoom, size) }
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = zoom.scale,
                    scaleY = zoom.scale,
                    translationX = zoom.offset.x,
                    translationY = zoom.offset.y
                )
        ) {
            SpreadPageSlot(page = leftPage, state = state, viewModel = viewModel, modifier = Modifier.weight(1f).fillMaxHeight())
            if (rightPage != null) {
                SpreadPageSlot(page = rightPage, state = state, viewModel = viewModel, modifier = Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}

@Composable
fun SpreadPageSlot(page: Int, state: ReaderUiState, viewModel: ReaderViewModel, modifier: Modifier = Modifier) {
    val pageState by produceState<PageLoadState>(initialValue = PageLoadState.Loading, key1 = page, key2 = state.pageSourceGeneration, key3 = state.autoCropMargins) {
        value = viewModel.loadPageBitmap(page)
    }
    when (val s = pageState) {
        is PageLoadState.Loaded -> ComicPageImage(
            page = s.bitmap,
            contentDescription = "Page $page",
            state = state,
            modifier = modifier
        )
        PageLoadState.Failed -> Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Default.ErrorOutline,
                contentDescription = null,
                tint = Color.Gray,
                modifier = Modifier.size(48.dp)
            )
        }
        PageLoadState.Loading -> Box(modifier = modifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
    }
}
