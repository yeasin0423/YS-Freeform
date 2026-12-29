package com.ys.sidebar.ui.sidebar

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import com.ys.sidebar.R
import com.ys.sidebar.bean.SidebarAppInfo
import com.ys.sidebar.utils.toKey
import kotlin.math.roundToInt

/**
 * The launcher entry: manage which apps are pinned to the sidebar. The floating window and
 * gesture options live one tap away behind the gear, so the common task is not buried under
 * sliders and switches.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SidebarHomePage(
    viewModel: SidebarSettingsViewModel,
    onOpenSettings: () -> Unit
) {
    val sidebarApps by viewModel.appListFlow.collectAsState()
    val sidebarEnabled = rememberSaveable { mutableStateOf(viewModel.getSidebarEnabled()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.sidebar_label)) },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            painter = painterResource(R.drawable.settings_24px),
                            contentDescription = stringResource(R.string.sidebar_settings_description)
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            item {
                SidebarSettingSwitch(
                    title = stringResource(R.string.enable_sideline),
                    summary = null,
                    isChecked = sidebarEnabled.value,
                    enabled = viewModel.isEnabled,
                    onCheckedChange = {
                        sidebarEnabled.value = it
                        viewModel.setSidebarEnabled(it)
                    }
                )
            }
            item {
                SidebarSettingSwitch(
                    title = stringResource(R.string.sidebar_predicted_apps),
                    summary = stringResource(R.string.sidebar_predicted_apps_summary),
                    isChecked = viewModel.isPredictedAppsEnabled(),
                    enabled = viewModel.isEnabled,
                    onCheckedChange = { viewModel.setPredictedAppsEnabled(it) }
                )
            }
            item {
                SettingsSectionHeader(stringResource(R.string.sidebar_app_setting_label))
            }
            items(
                items = sidebarApps,
                key = { it.toKey() }
            ) { appInfo ->
                SidebarAppListItem(
                    appInfo = appInfo,
                    onCheckedChange = { isChecked ->
                        if (isChecked) {
                            viewModel.addPinnedApp(appInfo)
                        } else {
                            viewModel.deletePinnedApp(appInfo)
                        }
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SidebarSettingsPage(
    viewModel: SidebarSettingsViewModel,
    onBack: () -> Unit
) {
    val settings by viewModel.freeformSettings.collectAsState()
    val canEdit = viewModel.isEnabled

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.sidebar_settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            painter = painterResource(R.drawable.arrow_back_24px),
                            contentDescription = stringResource(R.string.sidebar_back)
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(bottom = 32.dp)
        ) {
            item {
                SettingsSectionHeader(stringResource(R.string.freeform_window_size))
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_window_width),
                    value = settings.windowWidthPercent,
                    valueRange = FreeformSettings.WIDTH_RANGE,
                    valueText = { stringResource(R.string.freeform_percent_value, it) },
                    enabled = canEdit,
                    onValueChange = { width ->
                        viewModel.previewFreeformSettings {
                            it.copy(windowWidthPercent = width)
                        }
                    },
                    onCommit = { viewModel.commitFreeformSettings() }
                )
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_window_height),
                    value = settings.windowHeightPercent,
                    valueRange = FreeformSettings.HEIGHT_RANGE,
                    valueText = { stringResource(R.string.freeform_percent_value, it) },
                    enabled = canEdit,
                    onValueChange = { height ->
                        viewModel.previewFreeformSettings {
                            it.copy(windowHeightPercent = height)
                        }
                    },
                    onCommit = { viewModel.commitFreeformSettings() }
                )
            }

            item {
                SettingsSectionHeader(stringResource(R.string.freeform_panel))
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_panel_width),
                    value = settings.panelWidthDp,
                    valueRange = FreeformSettings.PANEL_WIDTH_RANGE,
                    valueText = { stringResource(R.string.freeform_dp_value, it) },
                    enabled = canEdit,
                    onValueChange = { width ->
                        viewModel.previewFreeformSettings {
                            it.copy(panelWidthDp = width)
                        }
                    },
                    onCommit = { viewModel.commitFreeformSettings() }
                )
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_panel_height),
                    value = settings.panelHeightDp,
                    valueRange = FreeformSettings.PANEL_HEIGHT_RANGE,
                    valueText = { stringResource(R.string.freeform_dp_value, it) },
                    enabled = canEdit,
                    onValueChange = { height ->
                        viewModel.previewFreeformSettings {
                            it.copy(panelHeightDp = height)
                        }
                    },
                    onCommit = { viewModel.commitFreeformSettings() }
                )
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_panel_icon_size),
                    summary = stringResource(R.string.freeform_panel_icon_size_summary),
                    value = settings.panelIconSizeDp,
                    valueRange = FreeformSettings.PANEL_ICON_SIZE_RANGE,
                    valueText = { stringResource(R.string.freeform_dp_value, it) },
                    enabled = canEdit,
                    onValueChange = { size ->
                        viewModel.previewFreeformSettings {
                            it.copy(panelIconSizeDp = size)
                        }
                    },
                    onCommit = { viewModel.commitFreeformSettings() },
                    emphasizeTitle = true
                )
            }

            item {
                SettingsSectionHeader(stringResource(R.string.freeform_pill))
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_pill_height),
                    value = settings.pillHeightDp,
                    valueRange = FreeformSettings.PILL_HEIGHT_RANGE,
                    valueText = { stringResource(R.string.freeform_dp_value, it) },
                    enabled = canEdit,
                    onValueChange = { height ->
                        viewModel.previewFreeformSettings {
                            it.copy(pillHeightDp = height)
                        }
                    },
                    onCommit = { viewModel.commitFreeformSettings() }
                )
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_pill_thickness),
                    value = settings.pillThicknessDp,
                    valueRange = FreeformSettings.PILL_THICKNESS_RANGE,
                    valueText = { stringResource(R.string.freeform_dp_value, it) },
                    enabled = canEdit,
                    onValueChange = { thickness ->
                        viewModel.previewFreeformSettings {
                            it.copy(pillThicknessDp = thickness)
                        }
                    },
                    onCommit = { viewModel.commitFreeformSettings() }
                )
            }

            item {
                SettingsSectionHeader(stringResource(R.string.freeform_gesture))
            }
            item {
                SidebarSettingSwitch(
                    title = stringResource(R.string.freeform_gesture_enabled),
                    summary = stringResource(R.string.freeform_gesture_enabled_summary),
                    isChecked = settings.gestureEnabled,
                    enabled = canEdit,
                    onCheckedChange = { enabled ->
                        viewModel.updateFreeformSettings {
                            it.copy(gestureEnabled = enabled)
                        }
                    }
                )
            }
            item {
                PointerCountSetting(
                    pointers = settings.gesturePointers,
                    enabled = canEdit && settings.gestureEnabled,
                    onSelect = { pointers ->
                        viewModel.updateFreeformSettings {
                            it.copy(gesturePointers = pointers)
                        }
                    }
                )
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_gesture_distance),
                    value = settings.gestureDistanceDp,
                    valueRange = FreeformSettings.DISTANCE_RANGE,
                    valueText = { stringResource(R.string.freeform_dp_value, it) },
                    enabled = canEdit && settings.gestureEnabled,
                    onValueChange = { distance ->
                        viewModel.previewFreeformSettings {
                            it.copy(gestureDistanceDp = distance)
                        }
                    },
                    onCommit = { viewModel.commitFreeformSettings() }
                )
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_gesture_duration),
                    value = settings.gestureDurationMs,
                    valueRange = FreeformSettings.DURATION_RANGE,
                    valueText = { stringResource(R.string.freeform_ms_value, it) },
                    enabled = canEdit && settings.gestureEnabled,
                    onValueChange = { duration ->
                        viewModel.previewFreeformSettings {
                            it.copy(gestureDurationMs = duration)
                        }
                    },
                    onCommit = { viewModel.commitFreeformSettings() }
                )
            }
            item {
                TextButton(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    enabled = canEdit,
                    onClick = { viewModel.resetFreeformSettings() }
                ) {
                    Text(stringResource(R.string.freeform_settings_reset))
                }
            }
        }
    }
}

@Composable
fun SettingsSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PointerCountSetting(
    pointers: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit
) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(
            text = stringResource(R.string.freeform_gesture_pointers),
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FreeformSettings.POINTER_RANGE.forEach { count ->
                FilterChip(
                    selected = pointers == count,
                    enabled = enabled,
                    onClick = { onSelect(count) },
                    label = { Text(count.toString()) }
                )
            }
        }
        Text(
            text = stringResource(R.string.freeform_gesture_pointers_summary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp)
        )
    }
    HorizontalDivider()
}

/**
 * A labeled continuous slider with single-unit steps. The thumb follows the finger smoothly while
 * the displayed value snaps to whole units. [onValueChange] previews each change in memory and
 * [onCommit] persists once when the drag or a +/- step finishes, so dragging does not issue one
 * Settings.Global write per frame.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingSlider(
    title: String,
    value: Int,
    valueRange: IntRange,
    valueText: @Composable (Int) -> String,
    enabled: Boolean,
    onValueChange: (Int) -> Unit,
    onCommit: () -> Unit,
    summary: String? = null,
    emphasizeTitle: Boolean = false
) {
    var sliderValue by remember { mutableStateOf(value.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    // Keep the local thumb position while dragging, but follow external changes (Reset, +/-).
    LaunchedEffect(value) {
        if (!dragging) {
            sliderValue = value.coerceIn(valueRange.first, valueRange.last).toFloat()
        }
    }
    val displayValue = sliderValue.roundToInt()
        .coerceIn(valueRange.first, valueRange.last)

    fun applyStep(delta: Int) {
        // Read the live thumb value so quick repeated taps keep advancing before recomposition.
        val current = sliderValue.roundToInt().coerceIn(valueRange.first, valueRange.last)
        val next = (current + delta).coerceIn(valueRange.first, valueRange.last)
        if (next == current) return
        sliderValue = next.toFloat()
        onValueChange(next)
        onCommit()
    }

    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = if (emphasizeTitle) {
                        MaterialTheme.typography.titleSmall
                    } else {
                        MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
                    },
                    color = if (emphasizeTitle) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        Color.Unspecified
                    }
                )
                if (summary != null) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 3.dp)
                    )
                }
            }
            IconButton(
                onClick = { applyStep(-1) },
                enabled = enabled && displayValue > valueRange.first,
                modifier = Modifier.size(40.dp)
            ) {
                Text(text = "−", fontSize = 20.sp, fontWeight = FontWeight.Medium)
            }
            Text(
                text = valueText(displayValue),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.widthIn(min = 64.dp)
            )
            IconButton(
                onClick = { applyStep(1) },
                enabled = enabled && displayValue < valueRange.last,
                modifier = Modifier.size(40.dp)
            ) {
                Text(text = "+", fontSize = 20.sp, fontWeight = FontWeight.Medium)
            }
        }
        Slider(
            value = sliderValue.coerceIn(valueRange.first.toFloat(), valueRange.last.toFloat()),
            onValueChange = { raw ->
                dragging = true
                val clamped = raw.coerceIn(
                    valueRange.first.toFloat(),
                    valueRange.last.toFloat()
                )
                sliderValue = clamped
                onValueChange(clamped.roundToInt().coerceIn(valueRange.first, valueRange.last))
            },
            onValueChangeFinished = {
                dragging = false
                val snapped = sliderValue.roundToInt()
                    .coerceIn(valueRange.first, valueRange.last)
                sliderValue = snapped.toFloat()
                onValueChange(snapped)
                onCommit()
            },
            valueRange = valueRange.first.toFloat()..valueRange.last.toFloat(),
            steps = 0,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth()
        )
    }
    HorizontalDivider()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SidebarAppListItem(
    appInfo: SidebarAppInfo,
    onCheckedChange: (Boolean) -> Unit
) {
    val predictedSummary = stringResource(R.string.sidebar_app_suggested_summary)
    ListItem(
        headlineContent = { Text(appInfo.label) },
        supportingContent = {
            if (appInfo.isPredicted) {
                Text(predictedSummary)
            }
        },
        leadingContent = {
            Image(
                painter = rememberDrawablePainter(appInfo.icon),
                contentDescription = appInfo.label,
                modifier = Modifier.size(40.dp)
            )
        },
        trailingContent = {
            Switch(
                checked = appInfo.isPinned,
                onCheckedChange = onCheckedChange
            )
        }
    )
    HorizontalDivider()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SidebarSettingSwitch(
    title: String,
    summary: String?,
    isChecked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    // Track the external value too: settings can change from the reset button while this
    // switch is on screen, and a plain remembered value would keep showing the old state.
    var myChecked by remember(isChecked) { mutableStateOf(isChecked) }
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = summary?.let { { Text(it) } },
        trailingContent = {
            Switch(
                checked = myChecked,
                enabled = enabled,
                onCheckedChange = {
                    myChecked = it
                    onCheckedChange(it)
                }
            )
        }
    )
    HorizontalDivider()
}
