package com.lunachime.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.lunachime.core.CronField
import com.lunachime.core.MAX_CRON_EXPRESSION_LENGTH
import java.time.DayOfWeek
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CronFieldPicker(
    field: CronField,
    value: String,
    exact: Boolean,
    onExactChange: (Boolean) -> Unit,
    onValueChange: (String) -> Unit,
    onCancel: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val parsed = remember(field, value) {
        runCatching {
            require(value.length <= MAX_CRON_EXPRESSION_LENGTH) { "Use up to $MAX_CRON_EXPRESSION_LENGTH characters" }
            field.parseValues(value)
        }
    }
    val selected = parsed.getOrDefault(emptySet())
    val any = value == "*"
    val locale = LocalConfiguration.current.locales[0]
    val values = remember(field) {
        if (field == CronField.WEEKDAY) (1..6).toList() + 0 else (field.min..field.max).toList()
    }

    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(field.label, style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!exact, onClick = { onExactChange(false) }, label = { Text("Values") })
                FilterChip(exact, onClick = { onExactChange(true) }, label = { Text("Exact value") })
                if (!exact) FilterChip(any, onClick = { onValueChange("*") }, label = { Text("Any") })
            }
            if (exact) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { onValueChange(it.take(MAX_CRON_EXPRESSION_LENGTH + 1)) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Value") },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    singleLine = true,
                    isError = parsed.isFailure,
                    supportingText = parsed.exceptionOrNull()?.message?.let { message -> { Text(message) } },
                )
            } else {
                val cell = if (field == CronField.MONTH || field == CronField.WEEKDAY) 72.dp else 52.dp
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(cell * LocalDensity.current.fontScale.coerceAtLeast(1f)),
                    modifier = Modifier.fillMaxWidth().height(if (values.size > 20) 192.dp else 120.dp)
                        .semantics { contentDescription = "${field.label} values" },
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(values, key = { it }) { item ->
                        FilterChip(
                            selected = !any && item in selected,
                            onClick = {
                                val next = when {
                                    any -> setOf(item)
                                    item in selected -> selected - item
                                    else -> selected + item
                                }
                                onValueChange(if (next.size == values.size) "*" else next.sorted().joinToString(","))
                            },
                            label = { Text(field.optionLabel(item, locale)) },
                        )
                    }
                }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onCancel) { Text("Cancel") }
                TextButton(onClick = onClose) { Text("Close") }
            }
        }
    }
}

private fun CronField.optionLabel(value: Int, locale: Locale): String = when (this) {
    CronField.MONTH -> Month.of(value).getDisplayName(TextStyle.SHORT, locale)
    CronField.WEEKDAY -> DayOfWeek.of(if (value == 0) 7 else value).getDisplayName(TextStyle.SHORT, locale)
    CronField.MINUTE, CronField.HOUR -> value.toString().padStart(2, '0')
    CronField.DAY_OF_MONTH -> value.toString()
}
