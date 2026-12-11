package github.johron.grieg

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollIndicatorState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp

@Composable
internal actual fun PlatformScrollbar(state: LazyListState, modifier: Modifier) {
    ScrollIndicator(state.scrollIndicatorState, modifier, false)
}

@Composable
internal actual fun PlatformScrollbar(state: ScrollState, modifier: Modifier, horizontal: Boolean) {
    ScrollIndicator(state.scrollIndicatorState, modifier, horizontal)
}

@Composable
private fun ScrollIndicator(state: ScrollIndicatorState?, modifier: Modifier, horizontal: Boolean) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .65f)
    Canvas(if (horizontal) modifier.height(4.dp) else modifier.width(4.dp)) {
        val info = state ?: return@Canvas
        val total = info.contentSize.toFloat()
        val viewport = info.viewportSize.toFloat()
        if (total <= viewport || total == Int.MAX_VALUE.toFloat() || viewport <= 0) return@Canvas
        val track = if (horizontal) size.width else size.height
        val thumb = (track * viewport / total).coerceIn(24.dp.toPx().coerceAtMost(track), track)
        val offset = (track - thumb) * (info.scrollOffset / (total - viewport)).coerceIn(0f, 1f)
        drawRoundRect(color, topLeft = if (horizontal) Offset(offset, 0f) else Offset(0f, offset),
            size = if (horizontal) Size(thumb, size.height) else Size(size.width, thumb),
            cornerRadius = CornerRadius(4.dp.toPx()))
    }
}
