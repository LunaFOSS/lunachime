package com.lunachime.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.lunachime.core.AlarmGroup
import com.lunachime.core.AlarmProfile
import com.lunachime.core.AppState
import com.lunachime.core.effectiveProfile
import com.lunachime.core.newId

internal enum class ProfilesSection(val title: String, val createLabel: String) {
    PROFILES("Profiles", "New profile"),
    GROUPS("Groups", "New group");

    fun isEmpty(state: AppState): Boolean = when (this) {
        PROFILES -> state.profiles.isEmpty()
        GROUPS -> state.groups.isEmpty()
    }
}

@Composable
internal fun ProfilesScreen(
    state: AppState,
    section: ProfilesSection,
    onSection: (ProfilesSection) -> Unit,
    onEdit: (AlarmProfile) -> Unit,
    onDelete: (AlarmProfile) -> Unit,
    onGroup: (AlarmGroup) -> Unit,
    onDeleteGroup: (AlarmGroup) -> Unit,
) {
    Column {
        PrimaryTabRow(selectedTabIndex = section.ordinal) {
            for (item in ProfilesSection.entries) {
                Tab(selected = section == item, onClick = { onSection(item) }, text = { Text(item.title) })
            }
        }
        key(section) {
            val empty = section.isEmpty(state)
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 18.dp, bottom = if (empty) 18.dp else 100.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (section == ProfilesSection.PROFILES) {
                    if (empty) item {
                        EmptyCollectionState("No profiles", Icons.Outlined.Tune, section.createLabel, { onEdit(AlarmProfile()) })
                    }
                    items(state.profiles, key = { it.id }) { profile ->
                        val count = state.alarms.count { state.effectiveProfile(it).profile?.id == profile.id }
                        ProfileCard(
                            name = profile.name,
                            details = "$count alarms · ${profile.settings.size} settings",
                            icon = Icons.Outlined.Tune,
                            actionsLabel = "Profile actions",
                            onEdit = { onEdit(profile) },
                            onDuplicate = { onEdit(profile.copy(id = newId(), name = "${profile.name} copy")) },
                            onDelete = { onDelete(profile) },
                        )
                    }
                } else {
                    if (empty) item {
                        EmptyCollectionState("No groups", Icons.Outlined.FolderOpen, section.createLabel, { onGroup(AlarmGroup()) })
                    }
                    items(state.groups, key = { it.id }) { group ->
                        val count = state.alarms.count { it.groupId == group.id }
                        val profile = state.profiles.find { it.id == group.profileId }?.name ?: "No profile"
                        ProfileCard(
                            name = group.name,
                            details = "$count alarms · $profile",
                            icon = Icons.Outlined.FolderOpen,
                            actionsLabel = "Group actions",
                            onEdit = { onGroup(group) },
                            onDelete = { onDeleteGroup(group) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileCard(
    name: String,
    details: String,
    icon: ImageVector,
    actionsLabel: String,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onDuplicate: (() -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    Card(
        onClick = onEdit,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                Text(details, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            Box {
                IconButton(onClick = { expanded = true }) { Icon(Icons.Outlined.MoreVert, actionsLabel) }
                DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                    DropdownMenuItem(text = { Text("Edit") }, onClick = { expanded = false; onEdit() })
                    if (onDuplicate != null) {
                        DropdownMenuItem(text = { Text("Duplicate") }, onClick = { expanded = false; onDuplicate() })
                    }
                    DropdownMenuItem(text = { Text("Delete") }, onClick = { expanded = false; onDelete() })
                }
            }
        }
    }
}

@Composable
internal fun GroupDialog(
    group: AlarmGroup,
    state: AppState,
    error: String?,
    onDismiss: () -> Unit,
    onSave: (AlarmGroup) -> Unit,
) {
    var name by rememberSaveable(group.id) { mutableStateOf(group.name) }
    var profile by rememberSaveable(group.id) { mutableStateOf(group.profileId) }
    var expanded by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (state.groups.any { it.id == group.id }) "Edit group" else "New group") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true)
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
                Box {
                    OutlinedButton(onClick = { expanded = true }) {
                        Text(state.profiles.find { it.id == profile }?.name ?: "No shared profile")
                        Icon(Icons.Outlined.ExpandMore, null)
                    }
                    DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                        DropdownMenuItem(text = { Text("No shared profile") }, onClick = { profile = null; expanded = false })
                        for (item in state.profiles) {
                            DropdownMenuItem(text = { Text(item.name) }, onClick = { profile = item.id; expanded = false })
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(group.copy(name = name, profileId = profile)) }, enabled = name.isNotBlank()) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
