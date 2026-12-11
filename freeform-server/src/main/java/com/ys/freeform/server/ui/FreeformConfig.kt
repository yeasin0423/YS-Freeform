package com.ys.freeform.server.ui

/**
 * Sentinel for [FreeformConfig.inHangUpX]/[FreeformConfig.inHangUpY] while the window has not
 * been minimized yet, meaning "dock the miniature in the default corner".
 */
const val NO_HANG_UP_POSITION = Int.MIN_VALUE

/**
 * A remembered window position. The freeform window is addressed by its center, so the values are
 * screen-center-relative. The sentinel means "no position saved for this orientation yet".
 */
data class SavedPosition(
    var x: Int = NO_HANG_UP_POSITION,
    var y: Int = NO_HANG_UP_POSITION
) {
    val isSet: Boolean
        get() = x != NO_HANG_UP_POSITION && y != NO_HANG_UP_POSITION
}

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
    // 记录挂起前的位置，以便恢复；按屏幕方向分别保存，旋转后不会把窗口恢复到屏幕外
    var portraitWindowPosition: SavedPosition = SavedPosition(),
    var landscapeWindowPosition: SavedPosition = SavedPosition(),
    // 记录挂起后的位置，以便再次挂起时恢复
    var inHangUpX: Int = NO_HANG_UP_POSITION,
    var inHangUpY: Int = NO_HANG_UP_POSITION,
    // 最小化到图标的状态与位置；窗口位置也按屏幕方向分别保存
    var isIconified: Boolean = false,
    var portraitIconPosition: SavedPosition = SavedPosition(),
    var landscapeIconPosition: SavedPosition = SavedPosition(),
    var inIconX: Int = NO_HANG_UP_POSITION,
    var inIconY: Int = NO_HANG_UP_POSITION,
    //小窗屏幕宽高，与view的比例
    var freeformWidth: Int = 1080,
    var freeformHeight: Int = 1920,
    //小窗屏幕尺寸/小窗界面尺寸
    var scale: Float = 1.0f
)
