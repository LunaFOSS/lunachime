package com.lunachime.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun EmptyCollectionState(
    title: String,
    icon: ImageVector,
    actionLabel: String,
    onAction: () -> Unit,
    minHeight: Dp = 420.dp,
) {
    val wide = LocalWideLayout.current
    Surface(
        modifier = Modifier.fillMaxWidth().heightIn(min = if (wide) LocalWideCardHeight.current else minHeight),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        val action = @Composable {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Spacer(Modifier.height(if (wide) 10.dp else 20.dp))
                FilledTonalButton(
                    onClick = onAction,
                    modifier = Modifier.widthIn(max = 260.dp).fillMaxWidth().heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    Text(actionLabel, textAlign = TextAlign.Center)
                }
            }
        }
        if (wide) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    if (this@BoxWithConstraints.maxWidth >= 332.dp) {
                        CollectionIcon(icon, if (LocalWideCardHeight.current >= 200.dp) 128.dp else 96.dp)
                    }
                    action()
                }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                CollectionIcon(icon, 128.dp)
                Spacer(Modifier.height(24.dp))
                action()
            }
        }
    }
}

@Composable
private fun CollectionIcon(icon: ImageVector, size: Dp) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier.size(size).border(1.dp, colors.outlineVariant.copy(alpha = .55f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.size(size * .8125f).border(1.dp, colors.primary.copy(alpha = .18f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Surface(shape = CircleShape, color = colors.primaryContainer, modifier = Modifier.size(size * .625f)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(size * .3f), tint = colors.primary)
                }
            }
        }
    }
}
