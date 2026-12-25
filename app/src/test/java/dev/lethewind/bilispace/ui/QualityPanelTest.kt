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
}
