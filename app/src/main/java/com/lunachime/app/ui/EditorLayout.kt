package com.lunachime.app.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorScaffold(
    title: String,
    action: String,
    onBack: () -> Unit,
    onAction: () -> Unit,
    actionEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(topBar = {
        TopAppBar(
            expandedHeight = if (LocalWideLayout.current) 48.dp else TopAppBarDefaults.TopAppBarExpandedHeight,
            title = {
                Text(title, Modifier.testTag("screen-title"), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
            actions = {
                TextButton(onClick = onAction, enabled = actionEnabled) {
                    Text(action, fontWeight = FontWeight.SemiBold)
                }
            },
        )
    }) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(Modifier.widthIn(max = 1120.dp).fillMaxSize(), content = content)
        }
    }
}

// Use the measured space after insets and UI scaling.
private fun Density.twoColumns(width: Int) = width >= (560.dp * fontScale.coerceAtLeast(1f)).roundToPx()

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditorColumns(
    modifier: Modifier,
    gap: Dp,
    narrowScroll: ScrollState? = null,
    matchHeight: Boolean = false,
    content: @Composable (cell: Modifier, wide: Boolean) -> Unit,
) {
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val wide = density.twoColumns(constraints.maxWidth)
        val cell = if (wide) {
            val width = with(density) { ((constraints.maxWidth - gap.roundToPx()) / 2).toDp() }
            Modifier.width(width)
        } else Modifier.fillMaxWidth()
        val outer = if (!wide && narrowScroll != null) {
            Modifier.verticalScroll(narrowScroll).padding(vertical = 20.dp)
        } else Modifier
        FlowRow(
            modifier = outer.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            val item = when {
                wide && matchHeight -> cell.fillMaxRowHeight()
                wide && narrowScroll == null -> cell.align(Alignment.CenterVertically)
                else -> cell
            }
            content(item, wide)
        }
    }
}

@Composable
internal fun EditorGrid(matchHeight: Boolean = false, content: @Composable (cell: Modifier) -> Unit) {
    EditorColumns(Modifier.fillMaxWidth(), 12.dp, matchHeight = matchHeight) { cell, _ -> content(cell) }
}

// Settings cards vary from one switch to an entire volume preview. Place each in the
// shorter column without reordering the controls in composition or changing their focus.
@Composable
internal fun SettingCards(content: @Composable () -> Unit) {
    Layout(content = content, modifier = Modifier.fillMaxWidth()) { children, constraints ->
        val gap = 12.dp.roundToPx()
        val wide = twoColumns(constraints.maxWidth)
        val width = if (wide) (constraints.maxWidth - gap) / 2 else constraints.maxWidth
        val cell = Constraints.fixedWidth(width)
        val cards = children.map { it.measure(cell) }
        val heights = IntArray(if (wide) 2 else 1)
        val positions = cards.map { card ->
            val column = if (wide && heights[1] < heights[0]) 1 else 0
            val y = heights[column]
            heights[column] += card.height + gap
            column * (width + gap) to y
        }
        layout(constraints.maxWidth, (heights.max() - gap).coerceAtLeast(0)) {
            cards.forEachIndexed { index, card ->
                val (x, y) = positions[index]
                card.placeRelative(x, y)
            }
        }
    }
}

// Both panes remain composed while resizing so open pickers keep their drafts.
@Composable
internal fun EditorPanes(
    first: @Composable (wide: Boolean) -> Unit,
    second: @Composable (wide: Boolean) -> Unit,
) {
    val shared = rememberScrollState()
    val left = rememberScrollState()
    val right = rememberScrollState()
    EditorColumns(Modifier.fillMaxSize().padding(horizontal = 20.dp), 20.dp, shared) { cell, wide ->
        val gap = Arrangement.spacedBy(if (wide) 12.dp else 18.dp)
        fun pane(scroll: ScrollState) = if (wide) cell.verticalScroll(scroll).padding(vertical = 12.dp) else cell
        Column(pane(left), verticalArrangement = gap) { first(wide) }
        Column(pane(right), verticalArrangement = gap) { second(wide) }
    }
}
