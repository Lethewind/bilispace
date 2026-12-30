package dev.lethewind.bilispace.ui

import android.app.Application
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.model.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Controls must not move, change meaning or lose input while the viewer is using them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerInteractionStabilityTest : VisualWindowTest() {
    private val seeks = mutableListOf<Long>()
    private val steps = mutableListOf<Long>()
    private val sent = mutableListOf<String>()
    private val actions: BiliSpaceActions = object : BiliSpaceActions by data {
        override fun seekTo(positionMs: Long) { seeks += positionMs }
        override fun seekRelative(deltaMs: Long) { steps += deltaMs }
        override fun sendDanmaku(message: String, mode: DanmakuMode, colorRgb: Int) { sent += message }
        override fun postComment(message: String, rootRpid: Long?) { sent += message }
        override fun toggleCompanion(tab: CompanionTab?) {
            data.player = data.player.copy(companionOpen = tab != null, companionTab = tab ?: data.player.companionTab)
        }
    }

    private fun player(embedded: Boolean = false, verify: () -> Unit) {
        val mode = if (embedded) UiPlayerHostMode.EMBEDDED else UiPlayerHostMode.STANDALONE
        window({ PlayerCinemaWindow(data.player, actions, videoSurface = {}, v2 = data.cinema.copy(hostMode = mode)) }, verify)
    }

    private fun barVisible() = nodes.any { it.describes("更多功能") && !it.boundsInRoot.isEmpty }
    private fun has(label: String) = nodes.any { it.describes(label) && !it.boundsInRoot.isEmpty }

    @Test fun rebufferingKeepsTheQuickJumpPanelAndThePauseButton() {
        data.player = data.player.copy(isPlaying = true, playWhenReady = true)
        player {
            tap("03:00")
            text("精准空降")
            tap("+15s")
            assertEquals(listOf(15_000L), steps)
            data.player = data.player.copy(isPlaying = false, isBuffering = true)
            settle()
            assertTrue("Still means pause", has("暂停"))
            assertFalse(has("播放"))
            data.player = data.player.copy(isPlaying = true, isBuffering = false)
            settle()
            text("精准空降")
            // Pausing and resuming is still the way to leave it.
            data.player = data.player.copy(isPlaying = false, playWhenReady = false)
            settle()
            assertTrue(has("播放"))
            data.player = data.player.copy(isPlaying = true, playWhenReady = true)
            settle()
            assertTrue(texts("精准空降").isEmpty())
        }
    }

    @Test fun rebufferingDoesNotBringTheControlsBack() {
        data.player = data.player.copy(isPlaying = true, playWhenReady = true)
        player {
            settle(4_500)
            assertFalse(barVisible())
            data.player = data.player.copy(isPlaying = false, isBuffering = true)
            settle()
            assertFalse(barVisible())
            data.player = data.player.copy(isBuffering = false, playWhenReady = false)
            settle()
            assertTrue("A real pause shows them", barVisible())
        }
    }

    @Test fun theDetailsPanelHasNoHotEdgeForTheControls() {
        data.player = data.player.copy(isPlaying = true, inMainWindow = true, companionOpen = true)
        player(embedded = true) {
            settle(4_500)
            assertFalse(barVisible())
            useCompanion()
            hover(MotionEvent.ACTION_HOVER_ENTER, Offset(targetView.width - 100f, targetView.height - 20f))
            usePlayer()
            assertFalse("Reading the end of the details", barVisible())
            hover(MotionEvent.ACTION_HOVER_ENTER, Offset(view.width - 100f, view.height - 20f))
            assertTrue("The picture keeps its hot edge", barVisible())
        }
    }

    @Test fun aTargetedPillWaitsBeforeMovingAway() {
        data.player = data.player.copy(isPlaying = true, resumedFromMs = 60_000)
        player {
            val aimed = text("重头看").boundsInRoot
            hover(MotionEvent.ACTION_HOVER_ENTER, aimed.center)
            settle(5_000)
            assertEquals(aimed, text("重头看").boundsInRoot)
            hover(MotionEvent.ACTION_HOVER_MOVE, Offset(aimed.center.x, 200f))
            settle(1_000)
            assertFalse("Hiding resumes as soon as the ray leaves", barVisible())
            // Aiming at a pill that already moved down does not bring the controls back under it.
            val lowered = text("重头看").boundsInRoot
            assertTrue(lowered.top > aimed.top)
            hover(MotionEvent.ACTION_HOVER_MOVE, lowered.center)
            settle(1_000)
            assertEquals(lowered, text("重头看").boundsInRoot)
        }
    }

    private fun drag(from: Offset, to: Offset, middle: () -> Unit) {
        val start = SystemClock.uptimeMillis()
        touch(start, MotionEvent.ACTION_DOWN, from)
        touch(start, MotionEvent.ACTION_MOVE, Offset((from.x + to.x) / 2, from.y))
        touch(start, MotionEvent.ACTION_MOVE, to)
        middle()
        touch(start, MotionEvent.ACTION_UP, to)
        settle()
    }

    private fun progress() = icon("播放进度条").config[SemanticsProperties.ProgressBarRangeInfo].current

    @Test fun theThumbStaysPutWhileTheVideoCannotSeek() {
        data.player = data.player.copy(isPlaying = false, canSeek = false, durationMs = 0, positionMs = 0)
        player {
            val bar = icon("播放进度条").boundsInRoot
            drag(Offset(bar.left + 30, bar.center.y), bar.center) { assertEquals(0f, progress(), 0f) }
            assertTrue(seeks.isEmpty())
            data.player = data.player.copy(canSeek = true, durationMs = 600_000)
            settle()
            drag(Offset(bar.left + 30, bar.center.y), bar.center) { assertEquals(.5f, progress(), .01f) }
            assertEquals(300_000f, seeks.single().toFloat(), 5_000f)
        }
    }

    @Test fun aDragEndsWithItsVideo() {
        data.player = data.player.copy(isPlaying = true)
        player {
            val bar = icon("播放进度条").boundsInRoot
            drag(Offset(bar.left + 30, bar.center.y), Offset(bar.right - 40, bar.center.y)) {
                assertTrue(progress() > .9f)
                data.player = data.player.copy(currentPartIndex = 1, positionMs = 0)
                settle()
                assertEquals(0f, progress(), 0f)
            }
            assertTrue("The next part must not jump to the old drag: $seeks", seeks.isEmpty())
        }
    }

    @Test fun everySleepTimerLabelIsReadableInSplitWindows() {
        data.player = data.player.copy(isPlaying = false, inMainWindow = true)
        for ((width, height) in listOf(418 to 393, 440 to 480, 440 to 700, 560 to 480, 700 to 480)) {
            window({
                Box(Modifier.wrapContentSize(Alignment.TopStart).size(width.dp, height.dp)) {
                    PlayerCinemaWindow(data.player, actions, videoSurface = {}, v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED))
                }
            }) {
                tap(icon("更多功能").boundsInRoot.center)
                tap("画面与工具")
                val tile = nodes.first { it.describes("睡前定时关闭") }
                generateSequence(tile) { it.parent }.firstNotNullOf { it.config.getOrNull(SemanticsActions.OnClick)?.action }()
                settle()
                val rail = icon("播放进度条").boundsInRoot
                for (option in SleepTimerOption.entries) {
                    val node = text(option.label)
                    val layouts = mutableListOf<TextLayoutResult>()
                    node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
                    assertEquals("${option.label} is cut at ${width}x$height", option.label.length, layouts.single().getLineEnd(0, visibleEnd = true))
                    assertEquals("${option.label} is clipped at ${width}x$height", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
                    assertTrue(node.boundsInRoot.bottom < rail.top)
                }
            }
        }
    }

    private fun type(value: String) {
        assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString(value)))
        settle()
    }
    private fun typed() = field().config[SemanticsProperties.EditableText].text
    private fun composer() {
        tap(icon("更多功能").boundsInRoot.center)
        tap("发弹幕")
    }

    @Test fun episodeWithNoUploaderHidesSpaceAndFollowUntilValid() {
        val author = "真实投稿人"
        data.player = data.player.copy(isPlaying = false, inMainWindow = true, companionOpen = true,
            detail = data.player.detail!!.copy(authorMid = 0, authorName = author))
        player(embedded = true) {
            useCompanion()
            assertTrue(texts("关注").isEmpty())
            assertTrue(texts(author).isEmpty())
            data.player = data.player.copy(detail = data.player.detail!!.copy(authorMid = 7),
                relationStatus = RelationStatus.RETRY)
            settle()
            text(author)
            assertTrue(texts("关注").isEmpty())
            data.player = data.player.copy(relationStatus = RelationStatus.READY)
            settle()
            text("关注")
            text(author)
        }
    }

    @Test fun countdownPreventsQuickJumpUntilCancelled() {
        data.player = data.player.copy(isPlaying = false, upNextVideo = data.cards.first(), upNextCountdownSec = 4)
        player {
            tap("03:00")
            assertTrue(texts("精准空降").isEmpty())
            data.player = data.player.copy(upNextVideo = null, upNextCountdownSec = null)
            settle()
            tap("03:00")
            text("精准空降")
        }
    }

    @Test fun changingViewerDropsCommentAndDanmakuDraftsOnTheSameVideo() {
        data.player = data.player.copy(isPlaying = false, inMainWindow = true, companionOpen = true,
            companionTab = CompanionTab.COMMENTS, accountMid = 7)
        player(embedded = true) {
            useCompanion()
            tap("热评")
            type("只属于第一个账号")
            data.player = data.player.copy(accountMid = 8)
            settle()
            assertEquals("", typed())
            tap(icon("关闭详情").boundsInRoot.center)
            usePlayer()
            settle(600)
            composer()
            type("只属于第二个账号")
            data.player = data.player.copy(accountMid = 9)
            settle()
            composer()
            assertEquals("", typed())
        }
    }

    @Test fun duplicateCidPartRowsStayDistinctAndSelectOriginalIndex() {
        val selections = mutableListOf<Int>()
        data.player = data.player.copy(companionOpen = true, companionTab = CompanionTab.PARTS,
            detail = data.player.detail!!.copy(season = null, parts = listOf(
                VideoPart(23, 1, "第一条", 120),
                VideoPart(23, 2, "重复标识", 120),
                VideoPart(24, 3, "第三条", 120),
            )))
        val partActions = object : BiliSpaceActions by actions {
            override fun selectPart(index: Int) { selections += index }
        }
        window({
            BiliSpatialTheme(UiAppearanceMode.DARK) {
                Box(Modifier.size(460.dp, 760.dp)) { CompanionPanel(data.player, partActions, data.callbacks) }
            }
        }) {
            tap("第一条")
            assertTrue(selections.isEmpty())
            tap("重复标识")
            tap("第三条")
            assertEquals(listOf(1, 2), selections)
            data.player = data.player.copy(error = "重试")
            settle()
            tap("第一条")
            assertEquals(0, selections.last())
        }
    }

    @Test fun menusRespectMissingDetailCoinQuotaAndSeekLimits() {
        fun common(action: MoreMenuAction) = commonMenu(data.player, data.cinema, ControlLayout.Wide)
            .flatMap { it.items }.single { it.action == action }
        data.player = data.player.copy(detail = data.player.detail!!.copy(coinsGiven = 1, coinLimit = 2, isCoined = true))
        assertEquals("再投 1 枚", common(MoreMenuAction.Coin).label)
        data.player = data.player.copy(detail = data.player.detail!!.copy(coinsGiven = 2))
        assertFalse(common(MoreMenuAction.Coin).enabled)
        data.player = data.player.copy(detail = null, canSeek = false)
        for (action in listOf(MoreMenuAction.Compose, MoreMenuAction.QuickNote, MoreMenuAction.Storyboard)) {
            assertFalse(common(action).enabled)
        }
        data.player = data.player.copy(canSeek = true, durationMs = 1_000L)
        assertFalse(toolsMenu(data.player, data.cinema, AppSettings(), ControlLayout.Wide)
            .flatMap { it.items }.single { it.action == MoreMenuAction.AbLoop }.enabled)
    }

    @Test fun failedDetailOffersRetryAndOnlyAResolvedPartOffersQualitySwitching() {
        val video = data.player.detail!!
        data.player = data.player.copy(detail = null, error = "视频加载失败", isPlaying = false)
        player {
            text("重试")
            assertTrue(texts("切换清晰度").isEmpty())
            data.player = data.player.copy(detail = video.copy(parts = emptyList()))
            settle()
            assertTrue(texts("切换清晰度").isEmpty())
            data.player = data.player.copy(detail = video)
            settle()
            text("切换清晰度")
        }
    }

    @Test fun aRejectedDanmakuIsStillThereWhenTheComposerReopens() {
        data.player = data.player.copy(isPlaying = false)
        player {
            composer()
            tap("顶部")
            type("好不容易打完的一句话")
            tap("发送")
            assertEquals(listOf("好不容易打完的一句话"), sent)
            assertTrue(texts("发送").isEmpty())
            composer()
            assertEquals("好不容易打完的一句话", typed())
            assertTrue("The chosen position is kept too", nodes.any { it.config.getOrNull(SemanticsProperties.Selected) == true &&
                it.boundsInRoot.contains(text("顶部").boundsInRoot.center) })
            tap("发送")
            assertEquals(2, sent.size)
            data.player = data.player.copy(danmakuSent = 1)
            settle()
            composer()
            assertEquals("Accepted, so it is gone", "", typed())
            type("只属于这一集")
            data.player = data.player.copy(currentPartIndex = 1)
            settle()
            composer()
            assertEquals("Never carried into the next part", "", typed())
        }
    }

    @Test fun aRejectedCommentKeepsItsText() {
        data.player = data.player.copy(isPlaying = false, inMainWindow = true, companionOpen = true, companionTab = CompanionTab.COMMENTS)
        player(embedded = true) {
            useCompanion()
            tap("热评")
            tap(field().boundsInRoot.center)
            assertTrue(field().config[SemanticsProperties.Focused])
            type("很长的一段评论")
            tap("发送")
            assertEquals(listOf("很长的一段评论"), sent)
            assertFalse("The caret would keep the system keyboard up", field().config[SemanticsProperties.Focused])
            data.player = data.player.copy(commentSending = true)
            settle()
            data.player = data.player.copy(commentSending = false)
            settle()
            assertEquals("很长的一段评论", typed())
            tap("发送")
            data.player = data.player.copy(commentsSent = 1)
            settle()
            assertEquals("", typed())
        }
    }

    @Test fun listsStillLoadingAreNotCalledEmpty() {
        data.player = data.player.copy(isPlaying = false, inMainWindow = true, companionOpen = true,
            relatedVideos = emptyList(), relatedLoading = true, danmakuList = emptyList(), danmakuLoading = true)
        player(embedded = true) {
            useCompanion()
            tap("相关推荐")
            text("正在加载相关推荐…")
            assertTrue(texts("暂无相关推荐").isEmpty())
            data.player = data.player.copy(relatedLoading = false)
            settle()
            text("暂无相关推荐")
            tap("弹幕")
            text("正在加载弹幕…")
            data.player = data.player.copy(danmakuLoading = false)
            settle()
            text("暂无弹幕")
            assertTrue(generateSequence(text("定位当前")) { it.parent }.any {
                it.config.contains(SemanticsProperties.Disabled)
            })
            data.player = data.player.copy(danmakuFilteredEmpty = true)
            settle()
            text("弹幕已被过滤，请调整弹幕设置")
            assertTrue(texts("重试").isEmpty())
            data.player = data.player.copy(comments = emptyList(), detail = null)
            tap("热评")
            assertTrue(texts("还没有评论，快来抢沙发").isEmpty())
        }
    }

    @Test fun aLongEpisodeListOpensOnTheCurrentEpisodeAndStaysOpenForTheNext() {
        val episodes = List(40) { VideoSeasonEpisode(bvid = "ep$it", title = "第 $it 集") }
        val detail = data.player.detail!!.copy(bvid = "ep30", parts = data.player.detail!!.parts.take(1), season = VideoSeason(1, title = "合集", episodes = episodes))
        data.player = data.player.copy(isPlaying = false, inMainWindow = true, companionOpen = true, detail = detail)
        player(embedded = true) {
            useCompanion()
            tap("选集")
            text("第 30 集")
            text("第 29 集")
            // The next video first drops the old detail.
            data.player = data.player.copy(detail = null)
            settle()
            data.player = data.player.copy(detail = detail.copy(bvid = "ep5"))
            settle()
            text("第 5 集")
        }
    }

    @Test fun theSponsorTileShowsWhichWayAutoSkipIsSwitched() {
        data.player = data.player.copy(isPlaying = false)
        val auto = mutableStateOf(true)
        window({
            val menuActions = object : BiliSpaceActions by actions {
                override fun toggleSponsorBlock() { auto.value = !auto.value }
            }
            PlayerCinemaWindow(data.player, menuActions, videoSurface = {}, v2 = data.cinema.copy(sponsorBlockAutoSkip = auto.value),
                v2Callbacks = UiV2Callbacks(onSkipSponsorSegment = { error("菜单不应跳转片段") }))
        }) {
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            fun selected() = nodes.first { it.describes("关闭自动跳过恰饭") || it.describes("开启自动跳过恰饭") }
                .config[SemanticsProperties.Selected]
            assertTrue(selected())
            tap("跳过恰饭")
            assertFalse(selected())
        }
    }
}
