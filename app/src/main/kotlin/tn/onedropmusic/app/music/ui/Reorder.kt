package tn.onedropmusic.app.music.ui

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.foundation.layout.padding
import tn.onedropmusic.app.R
import tn.onedropmusic.app.ui.AppIcons

/**
 * Dragging rows of the same height by a handle (a playlist's songs, the queue): the row follows
 * the finger and changes place with its neighbour each time it passes half of it ([onMove]).
 */
@Stable
class Reorder(onMove: (from: Int, to: Int) -> Unit) {
    internal var move = onMove
    var dragging by mutableStateOf<Any?>(null)
        internal set
    var offset by mutableFloatStateOf(0f)
        internal set
    internal var rowHeight by mutableIntStateOf(0)

    /** On the row: lifted and moved while it's the one dragged; measures the rows. */
    fun row(key: Any): Modifier = Modifier
        .onSizeChanged { if (it.height > 0) rowHeight = it.height }
        .then(
            if (dragging == key) Modifier.zIndex(1f).graphicsLayer { translationY = offset; shadowElevation = 12f } else Modifier,
        )
}

@Composable
fun rememberReorder(onMove: (from: Int, to: Int) -> Unit): Reorder {
    val current by rememberUpdatedState(onMove)
    return remember { Reorder { a, b -> current(a, b) } }
}

/** The handle that drags the row [key], now at [index] of [count]. */
@Composable
fun DragHandle(reorder: Reorder, key: Any, index: Int, count: Int) {
    val position by rememberUpdatedState(index)
    val size by rememberUpdatedState(count)
    Icon(
        AppIcons.DragHandle,
        contentDescription = stringResource(R.string.drag_to_move),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(12.dp).pointerInput(key) {
            var at = 0
            detectDragGestures(
                onDragStart = {
                    at = position
                    reorder.dragging = key
                    reorder.offset = 0f
                },
                onDragEnd = { reorder.dragging = null; reorder.offset = 0f },
                onDragCancel = { reorder.dragging = null; reorder.offset = 0f },
                onDrag = { change, amount ->
                    change.consume()
                    reorder.offset += amount.y
                    val h = reorder.rowHeight.toFloat().takeIf { it > 0 } ?: return@detectDragGestures
                    while (reorder.offset > h / 2 && at < size - 1) {
                        reorder.move(at, at + 1)
                        at++
                        reorder.offset -= h
                    }
                    while (reorder.offset < -h / 2 && at > 0) {
                        reorder.move(at, at - 1)
                        at--
                        reorder.offset += h
                    }
                },
            )
        },
    )
}
