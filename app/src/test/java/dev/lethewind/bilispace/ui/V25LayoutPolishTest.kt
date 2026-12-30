package dev.lethewind.bilispace.ui

import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.ui.geometry.Offset
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.CommentItem
import dev.lethewind.bilispace.model.CompanionTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w720dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V25LayoutPolishTest : VisualWindowTest() {
    private val density get() = view.resources.displayMetrics.density

    private fun longPress(at: Offset, holdMs: Long = 650L) {
        val down = SystemClock.uptimeMillis()
        touch(down, MotionEvent.ACTION_DOWN, at)
        settle(holdMs)
        touch(down, MotionEvent.ACTION_UP, at)
        settle(200)
    }

    @Test fun narrowControlBarKeepsQualityChipProportional() {
        data.player = data.player.copy(
            isOpen = true, isPlaying = false, inMainWindow = true, companionOpen = true, selectedQn = 80,
        )
        window({
            MainBrowseWindow(
                data.browse.copy(player = data.player), browseActions,
                v2 = data.extra, v2Callbacks = data.callbacks, embeddedVideoSurface = {},
            )
        }) {
            val qualityChip = text("1080P").parent!!
            val widthDp = qualityChip.boundsInRoot.width / density
            assertTrue("Narrow 1080P pill should stay <= 104dp wide, got ${widthDp}dp", widthDp <= 104f)
            assertTrue("Narrow 1080P pill should stay >= 52dp wide, got ${widthDp}dp", widthDp >= 52f)
            capture("v25_narrow_player_details", view.height, view.width)
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w480dp-h850dp-port-hdpi")
    fun portraitEmbeddedPlayerKeepsDetailsOutsideVideo() {
        data.player = data.player.copy(
            isOpen = true, isPlaying = false, inMainWindow = true, companionOpen = true,
            companionTab = CompanionTab.COMMENTS,
        )
        window({
            PlayerCinemaWindow(
                data.player, data, videoSurface = {},
                v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED),
            )
        }) {
            val backButton = icon("返回列表").boundsInRoot
            useCompanion()
            assertTrue(icon("关闭详情").boundsInRoot.width > 0f)
            val platformWidth = if (dev.lethewind.bilispace.BuildConfig.FLAVOR == "spatial") 360f else 460f
            assertEquals(platformWidth, targetView.width / density, 1f)
            usePlayer()
            // Video controls remain full-width across the portrait viewport.
            val more = icon("更多功能").boundsInRoot
            assertTrue("Controls should span near right edge: moreRight=${more.right}, viewWidth=${view.width}",
                more.right >= view.width * 0.80f)
            // Subtitle must not collide with the top info bar.
            val subtitle = text(data.cinema.subtitleText).boundsInRoot
            assertTrue(
                "Subtitle should sit cleanly below the top bar: subTop=${subtitle.top}, backBottom=${backButton.bottom}",
                subtitle.top >= backButton.bottom,
            )
            capture("v25_portrait_player_details", view.height, view.width)
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
    fun regularDetailsUnifiesSixActionsAndSupportsLongPressFavoritePicker() {
        var picked = 0
        val actions = object : BiliSpaceActions by data {
            override fun openFavoritePicker() { picked++ }
        }
        data.player = data.player.copy(
            isOpen = true, isPlaying = false, inMainWindow = true, companionOpen = true,
            companionTab = CompanionTab.COMMENTS,
            comments = listOf(
                CommentItem(
                    rpid = 1L, authorName = "云端旅人", authorFaceUrl = "", authorLevel = 5,
                    message = "这个排布清爽多了！", likeCount = 128, ctimeSec = 1_700_000_000L,
                ),
            ),
        )
        window({
            PlayerCinemaWindow(
                data.player, actions, videoSurface = {},
                v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED),
            )
        }) {
            useCompanion()
            // Single unified 6-action row: 收藏夹 sits inline with 稍后 on the same row.
            val favFolder = text("收藏夹").boundsInRoot
            val watchLater = text("稍后").boundsInRoot
            assertEquals("收藏夹 should be on the same row as 稍后", watchLater.center.y, favFolder.center.y, 2f)

            // Switch to comments tab and verify LV5 badge sits inline with the author name.
            tap("热评")
            val author = text("云端旅人").boundsInRoot
            val badge = text("LV5").boundsInRoot
            assertTrue(
                "LV5 badge should align inline with author: authorY=${author.center.y}, badgeY=${badge.center.y}",
                abs(author.center.y - badge.center.y) <= 8f * density,
            )

            // Long-pressing 收藏 opens the favorite folder picker.
            longPress(icon("收藏").boundsInRoot.center)
            assertEquals(1, picked)
            capture("v25_regular_details_comments", view.height, view.width)
        }
    }
}
