package com.lunachime.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.EventNote
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal enum class MainTab(val label: String, val icon: ImageVector) {
    ALARMS("Alarms", Icons.Outlined.Alarm), AGENDA("Upcoming", Icons.AutoMirrored.Outlined.EventNote),
    TIMERS("Clocks", Icons.Outlined.Timer), PROFILES("Profiles", Icons.Outlined.Tune),
    SETTINGS("Settings", Icons.Outlined.Settings)
}

internal val LocalWideLayout = staticCompositionLocalOf { false }
internal val LocalWideCardHeight = compositionLocalOf { 160.dp }

@Composable
internal fun WindowLayout(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Measure inside the user's interface scale and before keyboard padding.
            val wide = (maxWidth >= 400.dp && maxWidth > maxHeight) || maxWidth >= 900.dp
            CompositionLocalProvider(LocalWideLayout provides wide, content = content)
        }
    }
}

internal class CreateAction(val label: String, val onClick: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MainScaffold(
    tab: MainTab,
    onTab: (MainTab) -> Unit,
    title: String,
    onBack: (() -> Unit)?,
    create: CreateAction?,
    sections: (@Composable () -> Unit)?,
    snack: SnackbarHostState,
    notices: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val wide = LocalWideLayout.current
    val insets = if (wide) Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)) else Modifier
    Row(Modifier.fillMaxSize().then(insets)) {
        if (wide) SideNavigation(tab, onTab)
        Scaffold(
            modifier = Modifier.weight(1f),
            topBar = {
                if (wide && sections != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { sections() }
                        create?.let { CreateButton(it) }
                    }
                } else {
                    Column {
                        TopAppBar(
                            title = {
                                Text(title, Modifier.testTag("screen-title"), fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            },
                            navigationIcon = {
                                if (onBack != null) IconButton(onClick = onBack) {
                                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back")
                                }
                            },
                            actions = { if (wide && create != null) CreateButton(create) },
                            expandedHeight = if (wide) 48.dp else TopAppBarDefaults.TopAppBarExpandedHeight,
                        )
                        sections?.invoke()
                    }
                }
            },
            bottomBar = {
                if (!wide && onBack == null) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                        for (destination in MainTab.entries) {
                            NavigationBarItem(
                                selected = tab == destination,
                                onClick = { onTab(destination) },
                                modifier = Modifier.destinationTag(destination),
                                icon = { Icon(destination.icon, null) },
                                label = { Text(destination.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }
            },
            snackbarHost = { SnackbarHost(snack) },
            floatingActionButton = {
                if (!wide && create != null) {
                    ExtendedFloatingActionButton(
                        onClick = create.onClick,
                        modifier = Modifier.semantics { contentDescription = create.label },
                        icon = { Icon(Icons.Outlined.Add, null) },
                        text = { Text(create.label) },
                    )
                }
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding), contentAlignment = Alignment.TopCenter) {
                BoxWithConstraints(Modifier.widthIn(max = 1360.dp).fillMaxSize()) {
                    val noticeLimit = maxHeight * .4f
                    Column {
                        Column(Modifier.heightIn(max = noticeLimit).verticalScroll(rememberScrollState())) { notices() }
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            val cardHeight = (maxHeight - 24.dp).coerceIn(96.dp, 352.dp)
                            CompositionLocalProvider(LocalWideCardHeight provides cardHeight, content = content)
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.destinationTag(tab: MainTab) = testTag("nav-${tab.name.lowercase()}")

@Composable
private fun CreateButton(action: CreateAction) {
    FilledTonalButton(
        onClick = action.onClick,
        modifier = Modifier.padding(horizontal = 12.dp).semantics { contentDescription = action.label },
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(action.label, maxLines = 1)
    }
}

@Composable
private fun SideNavigation(tab: MainTab, onTab: (MainTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surfaceContainerLow) {
        BoxWithConstraints(Modifier.fillMaxHeight()) {
            val labels = maxHeight >= 280.dp && LocalDensity.current.fontScale <= 1.15f
            val height = (maxHeight / MainTab.entries.size).coerceIn(48.dp, 80.dp)
            Column(
                Modifier.width(if (labels) 84.dp else 64.dp).fillMaxHeight()
                    .verticalScroll(rememberScrollState()).selectableGroup(),
                verticalArrangement = Arrangement.Center,
            ) {
                for (destination in MainTab.entries) {
                    val selected = tab == destination
                    Column(
                        Modifier.fillMaxWidth().height(height).destinationTag(destination)
                            .selectable(selected, role = Role.Tab) { onTab(destination) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Surface(
                            Modifier.size(52.dp, 32.dp), shape = CircleShape,
                            color = if (selected) colors.secondaryContainer else Color.Transparent,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(destination.icon, if (labels) null else destination.label,
                                    tint = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant)
                            }
                        }
                        if (labels) Text(destination.label, style = MaterialTheme.typography.labelMedium,
                            color = if (selected) colors.onSurface else colors.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> SectionTabs(items: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    val index = items.indexOf(selected)
    val tabs: @Composable () -> Unit = {
        for (item in items) {
            Tab(selected = item == selected, onClick = { onSelect(item) },
                text = { Text(label(item), maxLines = 1, overflow = TextOverflow.Ellipsis) })
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (LocalWideLayout.current && maxWidth / items.size < 112.dp * LocalDensity.current.fontScale) {
            PrimaryScrollableTabRow(index, edgePadding = 0.dp, tabs = tabs)
        } else {
            PrimaryTabRow(index, tabs = tabs)
        }
    }
}
