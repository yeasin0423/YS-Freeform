package com.ys.freeform.server.ui

/**
 * Sentinel for [FreeformConfig.inHangUpX]/[FreeformConfig.inHangUpY] while the window has not
 * been minimized yet, meaning "dock the miniature in the default corner".
 */
const val NO_HANG_UP_POSITION = Int.MIN_VALUE

data class FreeformConfig @JvmOverloads constructor(
    var width: Int,
    var height: Int,
    var densityDpi: Int,
    var secure: Boolean = true,
    var ownContentOnly: Boolean = true,
    var shouldShowSystemDecorations: Boolean = false,
    var refreshRate: Float = 60.0f,
    var presentationDeadlineNanos: Long = 1666666L,
    var hangUpWidth: Int = 300,
    var hangUpHeight: Int = 400,
    var isHangUp: Boolean = false,
    // 记录挂起前的位置，以便恢复
    var notInHangUpX: Int = 0,
    var notInHangUpY: Int = 0,
    // 记录挂起后的位置，以便再次挂起时恢复
    var inHangUpX: Int = NO_HANG_UP_POSITION,
    var inHangUpY: Int = NO_HANG_UP_POSITION,
    // 最小化到图标的状态与位置
    var isIconified: Boolean = false,
    var notInIconX: Int = 0,
    var notInIconY: Int = 0,
    var inIconX: Int = NO_HANG_UP_POSITION,
    var inIconY: Int = NO_HANG_UP_POSITION,
    //小窗屏幕宽高，与view的比例
    var freeformWidth: Int = 1080,
    var freeformHeight: Int = 1920,
    //小窗屏幕尺寸/小窗界面尺寸
    var scale: Float = 1.0f
)
