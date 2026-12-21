package com.lunachime.app.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lunachime.core.ResolvedSettings
import com.lunachime.core.SettingType
import com.lunachime.core.Settings

internal fun settingValueMatches(key: String, value: String, inherited: String): Boolean = when (Settings.spec(key)?.type) {
    SettingType.INTEGER -> value.toIntOrNull() == inherited.toIntOrNull()
    SettingType.DECIMAL -> value.toDoubleOrNull() == inherited.toDoubleOrNull()
    SettingType.COLOR -> value.equals(inherited, ignoreCase = true)
    else -> value == inherited
}

internal fun profileDeviationLabel(values: Map<String, String>, inherited: ResolvedSettings): String? {
    if (values.isEmpty()) return null
    val differences = values.count { (key, value) -> !settingValueMatches(key, value, inherited.string(key)) }
    val pinned = values.size - differences
    return buildList {
        if (differences > 0) add(if (differences == 1) "1 difference" else "$differences differences")
        if (pinned > 0) add("$pinned pinned")
    }.joinToString(" · ")
}

@Composable
internal fun ProfileDeviationBadge(text: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall)
    }
}
