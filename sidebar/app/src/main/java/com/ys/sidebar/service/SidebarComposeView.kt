package com.ys.sidebar.service

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import com.ys.sidebar.bean.AppInfo

internal const val SIDEBAR_PANEL_PADDING_DP = 12

private const val ICON_GAP_FRACTION = 0.14f

@Composable
fun SidebarComposeView(
    viewModel: ServiceViewModel,
    launchApp: (AppInfo) -> Unit,
    dockRight: Boolean,
    panelWidthDp: Int,
    panelIconSizeDp: Int,
    modifier: Modifier = Modifier
) {
    val sidebarAppList by viewModel.sidebarAppListFlow.collectAsState()
    // The setting is the visible glyph size. Keep a proportional touch gap around it, but never
    // let an oversized icon overflow the panel: both the glyph and its slot shrink to fit.
    val requestedSlotDp = panelIconSizeDp * (1f + 2f * ICON_GAP_FRACTION)
    val iconSlotDp = minOf(requestedSlotDp, panelWidthDp.toFloat()).coerceAtLeast(1f)
    val iconGlyphDp = iconSlotDp / (1f + 2f * ICON_GAP_FRACTION)
    val iconGapDp = iconGlyphDp * ICON_GAP_FRACTION
    val iconSlot = iconSlotDp.dp
    val iconGlyph = iconGlyphDp.dp
    val iconGap = iconGapDp.dp
    val panelShape = RoundedCornerShape(
        topStart = if (dockRight) 16.dp else 0.dp,
        topEnd = if (dockRight) 0.dp else 16.dp,
        bottomEnd = if (dockRight) 0.dp else 16.dp,
        bottomStart = if (dockRight) 16.dp else 0.dp
    )
    ElevatedCard(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        elevation = CardDefaults.cardElevation(
            defaultElevation = 6.dp
        ),
        shape = panelShape,
        // No outer padding on the docked edge: the panel sits flush against the screen edge
        // with square outer corners and rounded inner corners.
        modifier = modifier.absolutePadding(
            left = if (dockRight) SIDEBAR_PANEL_PADDING_DP.dp else 0.dp,
            top = SIDEBAR_PANEL_PADDING_DP.dp,
            right = if (dockRight) 0.dp else SIDEBAR_PANEL_PADDING_DP.dp,
            bottom = SIDEBAR_PANEL_PADDING_DP.dp
        )
    ) {
        LazyColumn(horizontalAlignment = Alignment.CenterHorizontally) {
            item {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(iconSlot)
                        .clickable {
                            launchApp(viewModel.allAppActivity)
                        }
                ) {
                    Icon(
                        painter = rememberDrawablePainter(
                            drawable = viewModel.allAppActivity.icon
                        ),
                        contentDescription = viewModel.allAppActivity.label,
                        modifier = Modifier.size(iconGlyph)
                    )
                }
            }
            itemsIndexed(sidebarAppList) { index, appInfo ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // separate the pinned apps from the suggested ones
                    if (!appInfo.isPinned && index > 0 && sidebarAppList[index - 1].isPinned) {
                        HorizontalDivider(
                            modifier = Modifier
                                .width(iconGlyph)
                                .padding(vertical = iconGap)
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(iconSlot)
                            .clickable {
                                launchApp(appInfo)
                            }
                    ) {
                        Image(
                            painter = rememberDrawablePainter(
                                drawable = appInfo.icon
                            ),
                            contentDescription = appInfo.label,
                            modifier = Modifier.size(iconGlyph)
                        )
                    }
                }
            }
        }
    }
}
