package com.ys.sidebar.ui.sidebar

import android.content.Intent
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
        showSettings = intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)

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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The sidebar's gear opens this activity again while it is already running; land directly
        // on the settings page instead of leaving the user on the pinned-app list.
        if (intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) {
            showSettings = true
        }
    }

    companion object {
        /** Open straight to the window/gesture settings instead of the pinned-app list. */
        const val EXTRA_OPEN_SETTINGS = "com.ys.sidebar.extra.OPEN_SETTINGS"
    }
}
