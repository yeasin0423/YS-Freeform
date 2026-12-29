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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import com.ys.sidebar.R
import com.ys.sidebar.bean.SidebarAppInfo
import com.ys.sidebar.utils.toKey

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
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            item {
                SettingsSectionHeader(stringResource(R.string.freeform_window_size))
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_window_width),
                    valueText = stringResource(
                        R.string.freeform_percent_value, settings.windowWidthPercent
                    ),
                    value = settings.windowWidthPercent.toFloat(),
                    valueRange = FreeformSettings.WIDTH_RANGE.toFloatRange(5f),
                    steps = FreeformSettings.WIDTH_RANGE.stepCount(5f),
                    enabled = canEdit,
                    onValueChange = { width ->
                        viewModel.updateFreeformSettings {
                            it.copy(windowWidthPercent = width)
                        }
                    }
                )
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_window_height),
                    valueText = stringResource(
                        R.string.freeform_percent_value, settings.windowHeightPercent
                    ),
                    value = settings.windowHeightPercent.toFloat(),
                    valueRange = FreeformSettings.HEIGHT_RANGE.toFloatRange(5f),
                    steps = FreeformSettings.HEIGHT_RANGE.stepCount(5f),
                    enabled = canEdit,
                    onValueChange = { height ->
                        viewModel.updateFreeformSettings {
                            it.copy(windowHeightPercent = height)
                        }
                    }
                )
            }

            item {
                SettingsSectionHeader(stringResource(R.string.freeform_panel))
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_panel_width),
                    valueText = stringResource(
                        R.string.freeform_dp_value, settings.panelWidthDp
                    ),
                    value = settings.panelWidthDp.toFloat(),
                    valueRange = FreeformSettings.PANEL_WIDTH_RANGE.toFloatRange(5f),
                    steps = FreeformSettings.PANEL_WIDTH_RANGE.stepCount(5f),
                    enabled = canEdit,
                    onValueChange = { width ->
                        viewModel.updateFreeformSettings {
                            it.copy(panelWidthDp = width)
                        }
                    }
                )
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_panel_height),
                    valueText = stringResource(
                        R.string.freeform_dp_value, settings.panelHeightDp
                    ),
                    value = settings.panelHeightDp.toFloat(),
                    valueRange = FreeformSettings.PANEL_HEIGHT_RANGE.toFloatRange(10f),
                    steps = FreeformSettings.PANEL_HEIGHT_RANGE.stepCount(10f),
                    enabled = canEdit,
                    onValueChange = { height ->
                        viewModel.updateFreeformSettings {
                            it.copy(panelHeightDp = height)
                        }
                    }
                )
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_panel_icon_size),
                    valueText = stringResource(
                        R.string.freeform_dp_value, settings.panelIconSizeDp
                    ),
                    value = settings.panelIconSizeDp.toFloat(),
                    valueRange = FreeformSettings.PANEL_ICON_SIZE_RANGE.toFloatRange(1f),
                    steps = FreeformSettings.PANEL_ICON_SIZE_RANGE.stepCount(1f),
                    enabled = canEdit,
                    onValueChange = { size ->
                        viewModel.updateFreeformSettings {
                            it.copy(panelIconSizeDp = size)
                        }
                    }
                )
            }

            item {
                SettingsSectionHeader(stringResource(R.string.freeform_pill))
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_pill_height),
                    valueText = stringResource(
                        R.string.freeform_dp_value, settings.pillHeightDp
                    ),
                    value = settings.pillHeightDp.toFloat(),
                    valueRange = FreeformSettings.PILL_HEIGHT_RANGE.toFloatRange(5f),
                    steps = FreeformSettings.PILL_HEIGHT_RANGE.stepCount(5f),
                    enabled = canEdit,
                    onValueChange = { height ->
                        viewModel.updateFreeformSettings {
                            it.copy(pillHeightDp = height)
                        }
                    }
                )
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_pill_thickness),
                    valueText = stringResource(
                        R.string.freeform_dp_value, settings.pillThicknessDp
                    ),
                    value = settings.pillThicknessDp.toFloat(),
                    valueRange = FreeformSettings.PILL_THICKNESS_RANGE.toFloatRange(1f),
                    steps = FreeformSettings.PILL_THICKNESS_RANGE.stepCount(1f),
                    enabled = canEdit,
                    onValueChange = { thickness ->
                        viewModel.updateFreeformSettings {
                            it.copy(pillThicknessDp = thickness)
                        }
                    }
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
                    valueText = stringResource(
                        R.string.freeform_dp_value, settings.gestureDistanceDp
                    ),
                    value = settings.gestureDistanceDp.toFloat(),
                    valueRange = FreeformSettings.DISTANCE_RANGE.toFloatRange(20f),
                    steps = FreeformSettings.DISTANCE_RANGE.stepCount(20f),
                    enabled = canEdit && settings.gestureEnabled,
                    onValueChange = { distance ->
                        viewModel.updateFreeformSettings {
                            it.copy(gestureDistanceDp = distance)
                        }
                    }
                )
            }
            item {
                SettingSlider(
                    title = stringResource(R.string.freeform_gesture_duration),
                    valueText = stringResource(
                        R.string.freeform_ms_value, settings.gestureDurationMs
                    ),
                    value = settings.gestureDurationMs.toFloat(),
                    valueRange = FreeformSettings.DURATION_RANGE.toFloatRange(100f),
                    steps = FreeformSettings.DURATION_RANGE.stepCount(100f),
                    enabled = canEdit && settings.gestureEnabled,
                    onValueChange = { duration ->
                        viewModel.updateFreeformSettings {
                            it.copy(gestureDurationMs = duration)
                        }
                    }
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
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PointerCountSetting(
    pointers: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit
) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.freeform_gesture_pointers),
            style = MaterialTheme.typography.bodyLarge
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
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
            modifier = Modifier.padding(top = 4.dp)
        )
    }
    HorizontalDivider()
}

/**
 * A labeled slider that keeps its drag position locally and only writes the (snapped) value when
 * the user releases it, so dragging does not issue one Settings.Global write per pixel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingSlider(
    title: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean,
    onValueChange: (Int) -> Unit
) {
    var sliderValue by remember(value) { mutableStateOf(value) }
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = valueText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Slider(
            value = sliderValue,
            onValueChange = { sliderValue = it },
            onValueChangeFinished = { onValueChange(sliderValue.toInt()) },
            valueRange = valueRange,
            steps = steps,
            enabled = enabled
        )
    }
    HorizontalDivider()
}

/** Number of interior stops for a discrete range with [step] between values. */
private fun IntRange.stepCount(step: Float): Int {
    val intervals = ((last - first) / step).toInt()
    return (intervals - 1).coerceAtLeast(0)
}

private fun IntRange.toFloatRange(step: Float): ClosedFloatingPointRange<Float> {
    val snappedFirst = (first / step).toInt() * step
    val snappedLast = (last / step).toInt() * step
    return snappedFirst..snappedLast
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
