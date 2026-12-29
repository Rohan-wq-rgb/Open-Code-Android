package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

const val BOTTOM_SCROLL_ANCHOR_KEY = "auto_scroll_bottom_anchor"

/**
 * Lightweight 1.dp sentinel placed at the very end of a LazyColumn so programmatic
 * bottom-following never aligns the viewport to the top of a tall item (e.g. a user prompt).
 */
fun LazyListScope.bottomScrollAnchor(key: Any = BOTTOM_SCROLL_ANCHOR_KEY) {
    item(key = key) {
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp),
        )
    }
}

/**
 * Coordinates smooth, throttled auto-scrolling to the bottom of a [LazyListState].
 *
 * Unlike `animateScrollToItem(lastContentIndex)` (which snaps the viewport to the TOP of a tall
 * turn/message), this tracks actual bottom pixel growth via [LazyListState.layoutInfo] and
 * scrolls forward by only the newly appended height using a conflated flow so rapid streaming
 * updates never cancel or fight each other.
 */
@Composable
fun rememberFollowBottomConnection(
    listState: LazyListState,
    resetKey: Any?,
    active: Boolean,
): NestedScrollConnection {
    var shouldAutoFollow by remember { mutableStateOf(true) }
    var isProgrammaticScroll by remember { mutableStateOf(false) }

    // Always re-enable auto-follow when a new prompt/turn or session starts.
    LaunchedEffect(resetKey) {
        shouldAutoFollow = true
    }

    val nestedScrollConnection = remember(listState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // Positive Y means the user is dragging downward to read older content above.
                if (source == NestedScrollSource.UserInput && available.y > 4f && listState.canScrollBackward) {
                    shouldAutoFollow = false
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (!isProgrammaticScroll && !listState.canScrollForward && consumed.y <= 0f) {
                    shouldAutoFollow = true
                }
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(listState, active) {
        if (!active) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            ScrollSnapshot(
                totalItems = info.totalItemsCount,
                canScrollForward = listState.canScrollForward,
                lastIndex = last?.index ?: -1,
                lastOffset = last?.offset ?: 0,
                lastSize = last?.size ?: 0,
                viewportStart = info.viewportStartOffset,
                viewportEnd = info.viewportEndOffset,
                afterPadding = info.afterContentPadding,
                itemSpacing = info.mainAxisItemSpacing,
                autoFollow = shouldAutoFollow,
            )
        }
            .distinctUntilChanged()
            .conflate()
            .collect { snap ->
                if (!snap.autoFollow || snap.totalItems <= 0 || !snap.canScrollForward) {
                    return@collect
                }
                val bottomIndex = snap.totalItems - 1
                val viewportHeight = (snap.viewportEnd - snap.viewportStart).coerceAtLeast(1)
                isProgrammaticScroll = true
                try {
                    if (snap.lastIndex >= bottomIndex - 1) {
                        val trailingExtra = if (snap.lastIndex == bottomIndex) 0 else snap.itemSpacing + 2
                        val itemBottom = snap.lastOffset + snap.lastSize + snap.afterPadding + trailingExtra
                        val delta = (itemBottom - snap.viewportEnd).toFloat()
                        if (delta > 1f && delta <= viewportHeight * 2f) {
                            listState.animateScrollBy(
                                value = delta,
                                animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing),
                            )
                        } else if (delta > viewportHeight * 2f) {
                            listState.animateScrollToItem(bottomIndex)
                        }
                    } else {
                        // Multiple items sit below the viewport; scroll smoothly to the bottom anchor,
                        // never to the start of a tall content item.
                        listState.animateScrollToItem(bottomIndex)
                    }
                } catch (e: CancellationException) {
                    throw e
                } finally {
                    isProgrammaticScroll = false
                }
            }
    }

    return nestedScrollConnection
}

private data class ScrollSnapshot(
    val totalItems: Int,
    val canScrollForward: Boolean,
    val lastIndex: Int,
    val lastOffset: Int,
    val lastSize: Int,
    val viewportStart: Int,
    val viewportEnd: Int,
    val afterPadding: Int,
    val itemSpacing: Int,
    val autoFollow: Boolean,
)
