package dev.lethewind.bilispace.ui

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.AnnotatedString
import dev.lethewind.bilispace.model.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1360dp-h910dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LocalHistorySectionTest : VisualWindowTest() {
    @Test fun offlineSearchPlaybackDeleteAndConfirmedClearInBothThemes() {
        val entries = data.cards.take(3).mapIndexed { i, card ->
            LocalHistoryEntry(card.bvid, card.title, card.coverUrl, "作者 $i", 120,
                30_000L * i, System.currentTimeMillis(), i + 10L)
        }
        var state by mutableStateOf(MainBrowseUiState(localHistory = entries))
        var mode by mutableStateOf(UiAppearanceMode.LIGHT)
        val opened = mutableListOf<VideoCard>()
        val actions = object : BiliSpaceActions by data {
            override fun openVideo(card: VideoCard) { opened += card }
            override fun deleteLocalHistory(bvid: String) {
                state = state.copy(localHistory = state.localHistory.filterNot { it.bvid == bvid })
            }
            override fun clearLocalHistory() { state = state.copy(localHistory = emptyList()) }
        }
        window({
            BiliSpatialTheme(mode) {
                LocalHistorySection(state, actions, Modifier.background(LocalBiliPalette.current.windowTint)
                    .padding(BiliTokens.GapSection))
            }
        }) {
            text("仅存于本机 · 登录后可同步云端")
            capture("local_history_light")
            assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("作者 1")))
            settle()
            assertTrue(texts(entries.first().title).isEmpty())
            tap(entries[1].title)
            assertEquals(listOf(entries[1].toVideoCard()), opened)
            tap(icon("删除本机记录").boundsInRoot.center)
            assertEquals(1, opened.size)
            assertEquals(entries - entries[1], state.localHistory)
            text("没有匹配的视频")
            tap("清空筛选")
            mode = UiAppearanceMode.DARK
            settle()
            tap("清空本机历史")
            capture("local_history_dark_confirm")
            tap("取消")
            assertEquals(2, state.localHistory.size)
            tap("清空本机历史")
            tap("确认清空")
            text("暂无本机历史")
            assertTrue(state.localHistory.isEmpty())
        }
    }

    @Test fun guestLibraryTabRendersLocalHistoryInMainBrowseWindow() {
        val sample = data.cards.first()
        val entry = LocalHistoryEntry(
            sample.bvid, sample.title, sample.coverUrl, "本机测试UP", 180,
            45_000L, System.currentTimeMillis(), 101L,
        )
        val browse = MainBrowseUiState(activeTab = MainNavTab.LIBRARY, user = null, localHistory = listOf(entry))
        window({ MainBrowseWindow(browse, data) }) {
            text("本机历史")
            text("仅存于本机 · 登录后可同步云端")
            text(sample.title)
        }
    }
}
