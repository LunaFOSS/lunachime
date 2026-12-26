package com.lunachime.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Keep the same item keys and scroll state when a window gains or loses a column. */
@Composable
internal fun CollectionGrid(
    modifier: Modifier = Modifier,
    minCellWidth: Dp = 276.dp,
    gap: Dp = 12.dp,
    hasFab: Boolean = false,
    content: LazyGridScope.() -> Unit,
) {
    val wide = LocalWideLayout.current
    val margin = if (wide) 12.dp else 18.dp
    val cell = minCellWidth * LocalDensity.current.fontScale.coerceAtLeast(1f)
    LazyVerticalGrid(
        columns = if (wide) GridCells.Adaptive(cell) else GridCells.Fixed(1),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = margin, bottom = if (hasFab && !wide) 100.dp else margin),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(gap),
        content = content,
    )
}

internal fun LazyGridScope.fullRow(
    key: Any? = null,
    contentType: Any? = null,
    content: @Composable LazyGridItemScope.() -> Unit,
) = item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = contentType, content = content)
