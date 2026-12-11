package github.johron.grieg

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun ScrollList(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    content: LazyListScope.() -> Unit,
) {
    Box(modifier) {
        LazyColumn(Modifier.fillMaxWidth().padding(end = 12.dp), state = state,
            contentPadding = contentPadding, content = content)
        Box(Modifier.matchParentSize()) {
            PlatformScrollbar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
    }
}

@Composable
internal fun ScrollColumn(
    modifier: Modifier = Modifier,
    state: ScrollState = rememberScrollState(),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(modifier) {
        Column(Modifier.fillMaxWidth().padding(end = 12.dp).verticalScroll(state),
            verticalArrangement = verticalArrangement, content = content)
        Box(Modifier.matchParentSize()) {
            PlatformScrollbar(state, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
    }
}

@Composable
internal fun ScrollRow(
    modifier: Modifier = Modifier,
    state: ScrollState = rememberScrollState(),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    content: @Composable RowScope.() -> Unit,
) {
    Box(modifier) {
        Row(Modifier.padding(bottom = 10.dp).horizontalScroll(state),
            horizontalArrangement = horizontalArrangement, content = content)
        Box(Modifier.matchParentSize()) {
            PlatformScrollbar(state, Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontal = true)
        }
    }
}

@Composable
internal expect fun PlatformScrollbar(state: LazyListState, modifier: Modifier)

@Composable
internal expect fun PlatformScrollbar(state: ScrollState, modifier: Modifier, horizontal: Boolean = false)
