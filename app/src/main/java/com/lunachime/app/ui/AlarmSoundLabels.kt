package com.lunachime.app.ui

import android.content.Context
import android.media.RingtoneManager
import android.provider.OpenableColumns
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun rememberAlarmSoundLabel(source: String): String {
    val label = soundLabelWithoutMetadata(source)
    if (source.toUri().scheme != "content") return label
    val context = LocalContext.current.applicationContext
    return key(source) {
        produceState(label, context) {
            value = withContext(Dispatchers.IO) { resolveAlarmSoundLabel(context, source) }
        }.value
    }
}

internal fun resolveAlarmSoundLabel(context: Context, source: String): String {
    val uri = source.toUri()
    if (uri.scheme == "content") {
        val displayName = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
                }
        }.getOrNull()?.trim()
        if (!displayName.isNullOrEmpty()) return displayName
    }
    return soundLabelWithoutMetadata(source)
}

private fun soundLabelWithoutMetadata(source: String): String = when (source) {
    "default", RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM).toString() -> "System alarm sound"
    "silent" -> "Silent"
    else -> {
        val uri = source.toUri()
        if (uri.scheme == "file") uri.lastPathSegment ?: "Selected audio" else "Selected audio"
    }
}
