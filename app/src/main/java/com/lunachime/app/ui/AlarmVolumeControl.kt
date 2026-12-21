package com.lunachime.app.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lunachime.app.runtime.AlarmSoundPreview
import com.lunachime.core.Settings
import kotlin.math.roundToInt

@Composable
internal fun AlarmVolumeControl(
    value: String,
    useSystemVolume: Boolean,
    sound: String,
    muteUnlessNormal: Boolean,
    onChange: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val focusManager = LocalFocusManager.current
    var showEntry by rememberSaveable { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var previewError by remember { mutableStateOf<String?>(null) }
    var previewVolume by remember { mutableStateOf<Int?>(null) }
    val preview = remember(context) {
        AlarmSoundPreview(context, onPlayingChanged = { playing = it }, onError = { previewError = it })
    }
    val volume = value.toIntOrNull()?.takeIf { it in 0..100 }
    val volumeLabel = volume?.let { "$it%" } ?: "Invalid volume"
    val sliderVolume = value.toIntOrNull()?.coerceIn(0, 100) ?: Settings.default("volume").toInt()
    val effectivePreviewVolume = if (useSystemVolume) null else volume
    val canPreview = sound != "silent" && (useSystemVolume || volume != null)

    DisposableEffect(lifecycle, preview, sound, useSystemVolume, muteUnlessNormal) {
        previewError = null
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) preview.stop()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            preview.stop()
        }
    }
    LaunchedEffect(effectivePreviewVolume, playing, canPreview) {
        if (playing && (!canPreview || previewVolume != effectivePreviewVolume)) preview.stop()
    }
    LaunchedEffect(useSystemVolume) {
        if (useSystemVolume) showEntry = false
    }

    fun play(percent: Int?) {
        previewVolume = percent
        previewError = null
        preview.play(sound, percent, muteUnlessNormal)
    }

    when {
        useSystemVolume -> Text(
            "Using system alarm volume",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        showEntry -> {
            val focusRequester = remember { FocusRequester() }
            OutlinedTextField(
                value = value,
                onValueChange = {
                    preview.stop()
                    previewError = null
                    onChange(it)
                },
                modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                label = { Text("Volume") },
                suffix = { Text("%") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    if (volume != null) {
                        focusManager.clearFocus()
                        showEntry = false
                    }
                }),
                isError = volume == null,
                supportingText = if (volume == null) ({ Text("0–100") }) else null,
            )
            LaunchedEffect(focusRequester) { focusRequester.requestFocus() }
        }
        else -> TextButton(
            onClick = { showEntry = true },
            modifier = Modifier.semantics {
                contentDescription = "Edit alarm volume"
                stateDescription = volumeLabel
            },
        ) {
            Text(volumeLabel)
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Outlined.Edit, null, modifier = Modifier.size(16.dp))
        }
    }
    Slider(
        value = sliderVolume.toFloat(),
        onValueChange = {
            val percent = it.roundToInt()
            if (showEntry) {
                focusManager.clearFocus()
                showEntry = false
            }
            onChange(percent.toString())
            if (sound != "silent") play(percent)
        },
        enabled = !useSystemVolume,
        valueRange = 0f..100f,
        onValueChangeFinished = { preview.finishDrag() },
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Alarm volume slider" },
    )
    if (!useSystemVolume) {
        Text(
            "Temporarily sets system alarm volume while ringing or previewing.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    OutlinedButton(
        onClick = { if (playing) preview.stop() else play(effectivePreviewVolume) },
        enabled = canPreview || playing,
    ) {
        Icon(if (playing) Icons.Outlined.Stop else Icons.Outlined.PlayArrow, null)
        Spacer(Modifier.width(8.dp))
        Text(if (playing) "Stop preview" else "Play preview")
    }
    previewError?.let {
        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}
