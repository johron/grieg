package github.johron.grieg

import androidx.compose.foundation.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
private fun scrollStyle() = ScrollbarStyle(
    minimalHeight = 32.dp,
    thickness = 8.dp,
    shape = MaterialTheme.shapes.small,
    hoverDurationMillis = 150,
    unhoverColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .5f),
    hoverColor = MaterialTheme.colorScheme.primary,
)

@Composable
internal actual fun PlatformScrollbar(state: LazyListState, modifier: Modifier) {
    if (!state.canScrollForward && !state.canScrollBackward) return
    VerticalScrollbar(rememberScrollbarAdapter(state), modifier.semantics {
        contentDescription = "Vertical scrollbar"
    }, style = scrollStyle())
}

@Composable
internal actual fun PlatformScrollbar(state: ScrollState, modifier: Modifier, horizontal: Boolean) {
    if (!state.canScrollForward && !state.canScrollBackward) return
    val adapter = rememberScrollbarAdapter(state)
    val semantics = modifier.semantics { contentDescription = if (horizontal) "Horizontal scrollbar" else "Vertical scrollbar" }
    if (horizontal) HorizontalScrollbar(adapter, semantics, style = scrollStyle())
    else VerticalScrollbar(adapter, semantics, style = scrollStyle())
}
