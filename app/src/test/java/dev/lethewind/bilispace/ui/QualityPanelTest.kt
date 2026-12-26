package dev.lethewind.bilispace.ui

import android.app.Application
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.lethewind.bilispace.model.PlayStreamInfo
import dev.lethewind.bilispace.model.QualityOption
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QualityPanelTest : VisualWindowTest() {
    private fun clickable(node: SemanticsNode) =
        generateSequence(node) { it.parent }.first { it.config.contains(SemanticsActions.OnClick) }

    @Test fun qualityHintReflectsAccountTierAndAvailableStreams() {
        val withVip = listOf(
            QualityOption(120, "4K", needsLogin = true, needsVip = true),
            QualityOption(80, "1080P", needsLogin = true),
            QualityOption(64, "720P"),
        )
        assertEquals("大会员画质需登录", qualityPanelHint(withVip, userLoggedIn = false, userIsVip = false))
        assertEquals("高码率画质需大会员", qualityPanelHint(withVip, userLoggedIn = true, userIsVip = false))
        assertEquals("大会员画质已解锁", qualityPanelHint(withVip, userLoggedIn = true, userIsVip = true))

        // VIP accounts often receive 4K without need_vip=true from Bilibili's playurl payload.
        val vipUnlockedPayload = listOf(
            QualityOption(120, "4K", needsLogin = false, needsVip = false),
            QualityOption(80, "1080P"),
        )
        assertEquals("大会员画质已解锁", qualityPanelHint(vipUnlockedPayload, userLoggedIn = true, userIsVip = true))

        val loginOnly = listOf(
            QualityOption(80, "1080P", needsLogin = true),
            QualityOption(64, "720P"),
        )
        assertEquals("高画质需登录", qualityPanelHint(loginOnly, userLoggedIn = false, userIsVip = false))
        assertNull(qualityPanelHint(loginOnly, userLoggedIn = true, userIsVip = false))
        assertNull(qualityPanelHint(loginOnly, userLoggedIn = true, userIsVip = true))

        val publicOnly = listOf(QualityOption(64, "720P"), QualityOption(32, "480P"))
        assertNull(qualityPanelHint(publicOnly, userLoggedIn = false, userIsVip = false))
        assertNull(qualityPanelHint(publicOnly, userLoggedIn = true, userIsVip = false))
        assertNull(qualityPanelHint(publicOnly, userLoggedIn = true, userIsVip = true))
    }

    @Test fun qualityPanelShowsDynamicSubtitleAndSelectedSemanticsForAllAccountStates() {
        val qualities = listOf(
            QualityOption(120, "4K", needsLogin = true, needsVip = true),
            QualityOption(116, "1080P60", needsLogin = true, needsVip = true),
            QualityOption(80, "1080P", needsLogin = true),
            QualityOption(64, "720P"),
        )
        val cases = listOf(
            Triple(false, false, "大会员画质需登录"),
            Triple(true, false, "高码率画质需大会员"),
            Triple(true, true, "大会员画质已解锁"),
        )
        for ((loggedIn, isVip, expectedHint) in cases) {
            val picked = mutableListOf<Int>()
            data.player = data.player.copy(
                isPlaying = false,
                selectedQn = 120,
                streamInfo = PlayStreamInfo("BV1test", 2L, 120, qualities, emptyList(), emptyList()),
            )
            window({
                BiliSpatialTheme(UiAppearanceMode.DARK) {
                    QualityPanel(
                        state = data.player,
                        onSelect = { picked += it },
                        userLoggedIn = loggedIn,
                        userIsVip = isVip,
                    )
                }
            }) {
                text("清晰度")
                text(expectedHint)
                if (isVip) {
                    assertTrue("VIP must never see login prompt", texts("大会员画质需登录").isEmpty())
                }
                for (option in qualities) {
                    val row = clickable(text(option.label))
                    val selected = row.config.getOrNull(SemanticsProperties.Selected)
                    assertEquals("${option.label} selected state", option.qn == 120, selected)
                }
                tap("1080P")
                assertEquals(listOf(80), picked)
            }
        }
    }

    @Test fun playerCinemaWindowPassesV2VipStateIntoQualityPanel() {
        val qualities = listOf(
            QualityOption(120, "4K", needsLogin = false, needsVip = false),
            QualityOption(80, "1080P"),
        )
        data.player = data.player.copy(
            isPlaying = false,
            selectedQn = 120,
            streamInfo = PlayStreamInfo("BV1test", 2L, 120, qualities, emptyList(), emptyList()),
        )
        window({
            PlayerCinemaWindow(
                state = data.player,
                actions = data,
                videoSurface = {},
                v2 = data.cinema.copy(userLoggedIn = true, userIsVip = true),
            )
        }) {
            val qualityButton = texts("4K").first { node ->
                generateSequence(node) { it.parent }.any { it.config.contains(SemanticsActions.OnClick) }
            }
            tap(clickable(qualityButton).boundsInRoot.center)
            text("清晰度")
            text("大会员画质已解锁")
            assertTrue(texts("大会员画质需登录").isEmpty())
            val selectedRow = texts("4K").mapNotNull { node ->
                generateSequence(node) { it.parent }
                    .firstOrNull { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton }
            }.single()
            assertEquals(true, selectedRow.config.getOrNull(SemanticsProperties.Selected))
            assertEquals(false, clickable(text("1080P")).config.getOrNull(SemanticsProperties.Selected))
        }
    }

    @Test fun qualityButtonAndVideoCardExposeStableAccessibilityDescriptions() {
        val qualities = listOf(
            QualityOption(120, "4K", needsLogin = false, needsVip = false),
            QualityOption(80, "1080P"),
        )
        data.player = data.player.copy(
            isPlaying = false,
            selectedQn = 120,
            streamInfo = PlayStreamInfo("BV1test", 2L, 120, qualities, emptyList(), emptyList()),
        )
        window({
            PlayerCinemaWindow(
                state = data.player,
                actions = data,
                videoSurface = {},
                v2 = data.cinema.copy(userLoggedIn = true, userIsVip = true),
            )
        }) {
            // Even on 4K (without "0P"), the quality chip is discoverable by its stable contentDescription.
            val qualitySwitch = icon("切换清晰度")
            assertTrue(qualitySwitch.config.contains(SemanticsActions.OnClick))
            tap(qualitySwitch.boundsInRoot.center)
            text("清晰度")
        }

        // Video cards remain discoverable by "打开视频" even when duration is absent (no ":"), while keeping cover title semantics.
        val opened = mutableListOf<String>()
        val cardsWithoutDuration = data.cards.take(2).map { it.copy(durationSec = 0) }
        val actions = object : dev.lethewind.bilispace.model.BiliSpaceActions by data {
            override fun openVideo(card: dev.lethewind.bilispace.model.VideoCard) { opened += card.bvid }
        }
        window({
            BiliSpatialTheme(UiAppearanceMode.LIGHT) {
                VideoGrid(
                    items = cardsWithoutDuration,
                    columns = 2,
                    loadingMore = false,
                    showProgress = false,
                    gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState(),
                    watchLaterItems = emptyList(),
                    actions = actions,
                    onOpenUploader = { _, _ -> },
                    onLoadMore = {},
                )
            }
        }) {
            val firstCard = icon("打开视频")
            assertTrue(firstCard.config.contains(SemanticsActions.OnClick))
            // Existing cover title semantics stay intact.
            assertTrue(nodes.any { it.describes(cardsWithoutDuration.first().title) })
            assertTrue(firstCard.config[SemanticsActions.OnClick].action?.invoke() == true)
            assertEquals(listOf(cardsWithoutDuration.first().bvid), opened)
        }
    }

    @Test fun controlBarQualityLabelMapsVerboseBilibiliTiersWithoutFallingBackToGenericText() {
        assertEquals("1080P+", formatControlBarQualityLabel("1080P 高码率", qn = 112))
        assertEquals("1080P+", formatControlBarQualityLabel("1080P 高码率", qn = 112, compact = true))
        assertEquals("1080P60", formatControlBarQualityLabel("1080P 60帧", qn = 116))
        assertEquals("1080P60", formatControlBarQualityLabel("1080P60 高帧率", qn = 116))
        assertEquals("4K", formatControlBarQualityLabel("4K 超清", qn = 120))
        assertEquals("4K", formatControlBarQualityLabel("4K 超高清", qn = 120))
        assertEquals("8K", formatControlBarQualityLabel("8K 超高清", qn = 127))
        assertEquals("HDR", formatControlBarQualityLabel("HDR 真彩色", qn = 125))
        assertEquals("杜比视界", formatControlBarQualityLabel("杜比视界", qn = 126))
        assertEquals("杜比", formatControlBarQualityLabel("杜比视界", qn = 126, compact = true))
        assertEquals("1080P", formatControlBarQualityLabel("1080P 高清", qn = 80))
        assertEquals("720P60", formatControlBarQualityLabel("720P 60帧", qn = 74))
        assertEquals("720P", formatControlBarQualityLabel("720P 高清", qn = 64))
        assertEquals("480P", formatControlBarQualityLabel("480P 清晰", qn = 32))
        assertEquals("360P", formatControlBarQualityLabel("360P 流畅", qn = 16))
        assertEquals("自动", formatControlBarQualityLabel("自动"))
        assertEquals("清晰度", formatControlBarQualityLabel("超长自定义未知清晰度名称"))
    }

    @Test fun controlBarShows1080PPlusWhenHighBitrate1080PSelected() {
        val qualities = listOf(
            QualityOption(112, "1080P 高码率", needsLogin = true, needsVip = true),
            QualityOption(80, "1080P 高清", needsLogin = true),
            QualityOption(64, "720P 高清"),
        )
        data.player = data.player.copy(
            isPlaying = false,
            selectedQn = 112,
            streamInfo = PlayStreamInfo("BV1hi", 9L, 112, qualities, emptyList(), emptyList()),
        )
        window({
            PlayerCinemaWindow(
                state = data.player,
                actions = data,
                videoSurface = {},
                v2 = data.cinema.copy(userLoggedIn = true, userIsVip = true),
            )
        }) {
            val chip = icon("切换清晰度")
            assertTrue(chip.config.contains(SemanticsActions.OnClick))
            text("1080P+")
            assertTrue("Control bar must not fall back to generic 清晰度", texts("清晰度").isEmpty())
        }
    }
}
