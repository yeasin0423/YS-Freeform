package com.ys.sidebar.ui.sidebar

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import com.ys.sidebar.R
import com.ys.sidebar.bean.SidebarAppInfo
import com.ys.sidebar.utils.toKey

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SidebarSettingsPage(
    viewModel: SidebarSettingsViewModel
) {
    val mainChecked = rememberSaveable { mutableStateOf(viewModel.getSidebarEnabled()) }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.sidebar_label)) })
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            SidebarSettingSwitch(
                title = stringResource(R.string.enable_sideline),
                summary = null,
                isChecked = mainChecked.value,
                enabled = viewModel.isEnabled,
                onCheckedChange = {
                    mainChecked.value = it
                    viewModel.setSidebarEnabled(it)
                }
            )
            if (mainChecked.value) {
                SidebarSettingSwitch(
                    title = stringResource(R.string.sidebar_predicted_apps),
                    summary = stringResource(R.string.sidebar_predicted_apps_summary),
                    isChecked = viewModel.isPredictedAppsEnabled(),
                    onCheckedChange = { viewModel.setPredictedAppsEnabled(it) }
                )
                SidebarAppList(viewModel)
            }
        }
    }
}

@Composable
fun SidebarAppList(
    viewModel: SidebarSettingsViewModel
) {
    val sidebarApps by viewModel.appListFlow.collectAsState()
    Text(
        text = stringResource(R.string.sidebar_app_setting_label),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp)
    )
    LazyColumn {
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
    val myChecked = rememberSaveable { mutableStateOf(isChecked) }
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = summary?.let { { Text(it) } },
        trailingContent = {
            Switch(
                checked = myChecked.value,
                enabled = enabled,
                onCheckedChange = {
                    myChecked.value = it
                    onCheckedChange(it)
                }
            )
        }
    )
    HorizontalDivider()
}
