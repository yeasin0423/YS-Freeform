package com.ys.sidebar.ui.sidebar

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import com.ys.sidebar.ui.theme.SidebarTheme

/**
 * @author KindBrave
 * @since 2023/10/21
 */
class SidebarSettingsActivity : ComponentActivity() {
    /** The main page lists pinned apps; the settings page holds the window/gesture options. */
    private var showSettings by mutableStateOf(false)

    private val viewModel: SidebarSettingsViewModel by viewModels { SidebarSettingsViewModel.Factory }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        setContent {
            SidebarTheme {
                BackHandler(enabled = showSettings) { showSettings = false }
                if (showSettings) {
                    SidebarSettingsPage(
                        viewModel = viewModel,
                        onBack = { showSettings = false }
                    )
                } else {
                    SidebarHomePage(
                        viewModel = viewModel,
                        onOpenSettings = { showSettings = true }
                    )
                }
            }
        }
    }
}
