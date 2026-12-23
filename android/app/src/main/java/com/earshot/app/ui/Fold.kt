package com.earshot.app.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker

/** Fold layouts: how the window is shaped right now. */
object Fold {
    /** The smallest width and height (dp) that get two panes: an unfolded Fold or a tablet, not a phone on its side. */
    const val WIDE_MIN_WIDTH = 600
    const val WIDE_MIN_HEIGHT = 480

    fun isWide(widthDp: Int, heightDp: Int) = widthDp >= WIDE_MIN_WIDTH && heightDp >= WIDE_MIN_HEIGHT
}

/** True when the window has room for the library and a page side by side. */
@Composable
fun isWideWindow(): Boolean {
    val c = LocalConfiguration.current
    return Fold.isWide(c.screenWidthDp, c.screenHeightDp)
}

/**
 * Half folded like a small laptop (Samsung's Flex mode): how far down the window the fold is.
 * Null when flat, closed, or half folded like a book.
 */
@Composable
fun tabletopFold(): Dp? {
    val activity = LocalActivity.current
    val foldPx by produceState<Int?>(null, activity) {
        if (activity == null) return@produceState
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).collect { info ->
            value = info.displayFeatures.filterIsInstance<FoldingFeature>()
                .firstOrNull { it.state == FoldingFeature.State.HALF_OPENED && it.orientation == FoldingFeature.Orientation.HORIZONTAL }
                ?.bounds?.top?.takeIf { it > 0 }
        }
    }
    return foldPx?.let { with(LocalDensity.current) { it.toDp() } }
}
