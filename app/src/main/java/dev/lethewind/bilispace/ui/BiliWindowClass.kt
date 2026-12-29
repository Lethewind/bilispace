package dev.lethewind.bilispace.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Compact < 760 dp, Medium 760..1359 dp, Expanded >= 1360 dp. */
enum class BiliWindowWidthClass {
    Compact, Medium, Expanded;

    companion object {
        fun of(width: Dp): BiliWindowWidthClass = when {
            width < 760.dp -> Compact
            width < 1360.dp -> Medium
            else -> Expanded
        }
    }
}

/** Short < 540 dp, Standard >= 540 dp. */
enum class BiliWindowHeightClass {
    Short, Standard;

    companion object {
        fun of(height: Dp): BiliWindowHeightClass = if (height < 540.dp) Short else Standard
    }
}

/**
 * Size of the whole browse window, computed once at its root. Holds no raw size, so dragging the window
 * recomposes its readers only when a step is crossed.
 *
 * Parts that depend on the room they are given, not on the window, measure themselves and compare
 * against [BiliBreakpoints].
 */
@Immutable
data class BiliWindowClass(
    val width: BiliWindowWidthClass,
    val height: BiliWindowHeightClass,
    /** Below 900 dp the opened account capsule shrinks to its avatar, or "退出登录" would not fit. */
    val foldsAccount: Boolean = width == BiliWindowWidthClass.Compact,
    /** Below 440 dp margins tighten and pages that identify themselves drop their title bar. */
    val dropsPageHeader: Boolean = false,
) {
    companion object {
        fun of(width: Dp, height: Dp) = BiliWindowClass(
            width = BiliWindowWidthClass.of(width),
            height = BiliWindowHeightClass.of(height),
            foldsAccount = width < 900.dp,
            dropsPageHeader = height < 440.dp,
        )
    }
}

val LocalBiliWindowClass = compositionLocalOf {
    BiliWindowClass(BiliWindowWidthClass.Medium, BiliWindowHeightClass.Standard)
}

/** Steps for a part's own available space. */
internal object BiliBreakpoints {
    /** A settings label and its chips share a row, with the description on two lines. */
    val SettingChipsInline = 590.dp
    /** Side by side switches and the account buttons fit as well. */
    val SettingRowInline = 760.dp
    /** The page title or a regular search field fits beside its tabs. */
    val LibraryBarInline = 720.dp
    /** Library title, tabs, filter, view switch, refresh and account share one bar. */
    val LibraryHeaderInline = 960.dp
    /** The search filters leave room for the "相关视频" label. */
    val SearchResultLabel = 920.dp
    /** Below this the navigation rail compacts its items and scrolls. */
    val RailRegular = 620.dp
    /** Below this the navigation rail drops the brand mark and the account. */
    val RailBrand = 410.dp
}
