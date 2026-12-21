package com.lunachime.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EventBusy
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*

internal enum class AlarmAction { MANAGE_RINGS, SKIP_NEXT, PIN, UNPIN, EDIT, TEST, DUPLICATE, DELETE }

@Composable
internal fun AlarmActionsMenu(locked: Boolean, hasNextRing: Boolean, pinned: Boolean, onAction: (AlarmAction) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    fun select(action: AlarmAction) {
        expanded = false
        onAction(action)
    }

    Box {
        IconButton(onClick = { expanded = true }) { Icon(Icons.Outlined.MoreVert, "Alarm actions") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("Manage rings") },
                leadingIcon = { Icon(Icons.Outlined.Schedule, null) },
                onClick = { select(AlarmAction.MANAGE_RINGS) },
            )
            DropdownMenuItem(
                text = { Text("Skip next") },
                leadingIcon = { Icon(Icons.Outlined.EventBusy, null) },
                enabled = hasNextRing,
                onClick = { select(AlarmAction.SKIP_NEXT) },
            )
            DropdownMenuItem(
                text = { Text(if (pinned) "Unpin alarm" else "Pin alarm") },
                leadingIcon = { Icon(Icons.Outlined.PushPin, null) },
                onClick = { select(if (pinned) AlarmAction.UNPIN else AlarmAction.PIN) },
            )
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Edit") }, leadingIcon = { Icon(Icons.Outlined.Edit, null) }, onClick = { select(AlarmAction.EDIT) })
            DropdownMenuItem(text = { Text("Test alarm") }, leadingIcon = { Icon(Icons.Outlined.PlayArrow, null) }, onClick = { select(AlarmAction.TEST) })
            DropdownMenuItem(text = { Text("Duplicate") }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) }, onClick = { select(AlarmAction.DUPLICATE) })
            DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null) }, enabled = !locked,
                onClick = { select(AlarmAction.DELETE) })
        }
    }
}
