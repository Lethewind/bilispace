package dev.lethewind.bilispace.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.LocalHistoryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w720dp-h580dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LocalHistoryUndoTest : VisualWindowTest() {
    private val original = List(21) { i ->
        LocalHistoryEntry("BV$i", "记录 $i", "", "作者", 120, 0, 100_000L - i)
    }
    private val deleted = mutableListOf<String>()
    private val restored = mutableListOf<LocalHistoryEntry>()
    private val actions = object : BiliSpaceActions by data {
        override fun deleteLocalHistory(bvid: String) {
            deleted += bvid
            data.browse = data.browse.copy(localHistory = data.browse.localHistory.filterNot { it.bvid == bvid })
        }

        override fun clearLocalHistory() {
            data.browse = data.browse.copy(localHistory = emptyList())
        }
    }

    private fun history(publishRestore: Boolean = true, verify: () -> Unit) {
        data.browse = data.browse.copy(localHistory = original)
        window({
            BiliSpatialTheme(UiAppearanceMode.LIGHT) {
                LocalHistorySection(data.browse, actions, onRestoreEntry = { entry ->
                    restored += entry
                    if (publishRestore) {
                        data.browse = data.browse.copy(
                            localHistory = (data.browse.localHistory + entry).sortedByDescending { it.watchedAtMs },
                        )
                    }
                })
            }
        }, verify)
    }

    private fun deleteFirst() = tap(icon("删除本机记录").boundsInRoot.center)

    private fun grid() = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }
    private fun scrollPosition() = grid().config[SemanticsProperties.VerticalScrollAxisRange].value()

    private fun scrollDown() {
        assertTrue(grid().config[SemanticsActions.ScrollToIndex].action!!(6))
        settle()
        assertTrue(scrollPosition() > 0f)
    }

    private fun assertNoNotice() {
        assertTrue(nodes.none { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.startsWith("撤回") || it.text.startsWith("已删除《")
            }
        })
    }

    @Test fun sameFrameDoubleDeleteOnlyPushesOnce() = history {
        // Reuse the same callback without advancing a frame or rebinding the first card.
        val button = generateSequence(icon("删除本机记录")) { it.parent }
            .first { it.config.contains(SemanticsActions.OnClick) }
        val click = button.config[SemanticsActions.OnClick].action!!
        repeat(2) { assertTrue(click()) }
        settle()
        assertEquals(listOf(original.first().bvid), deleted)
        assertTrue(texts("撤回 (2)").isEmpty())
        tap("撤回")
        assertEquals(listOf(original.first()), restored)
        assertEquals(original, data.browse.localHistory)
        assertNoNotice()
    }

    @Test fun replayWithinUndoWindowCanBeDeletedAndRestored() = history {
        val first = original.first()
        deleteFirst()
        val replay = first.copy(watchedAtMs = first.watchedAtMs + 1_000)
        data.browse = data.browse.copy(localHistory = listOf(replay) + original.drop(1))
        settle()
        // The keyed grid keeps the next card anchored when the replay is inserted above it.
        assertTrue(grid().config[SemanticsActions.ScrollToIndex].action!!(0))
        settle()
        text(replay.title)
        text("撤回")
        deleteFirst()
        assertEquals(listOf(first.bvid, first.bvid), deleted)
        assertEquals(original.drop(1), data.browse.localHistory)
        tap("撤回")
        assertEquals(listOf(replay), restored)
        assertEquals(replay, data.browse.localHistory.first())
        assertNoNotice()
    }

    @Test fun cancelPausesUndoAndConfirmDiscardsIt() = history {
        deleteFirst()
        tap("清空本机历史")
        text("清空本机历史？")
        advanceUptime(5_000)
        tap("取消")
        assertEquals(original.drop(1), data.browse.localHistory)
        tap("撤回删除")
        assertEquals(original, data.browse.localHistory)
        assertNoNotice()

        repeat(2) { deleteFirst() }
        text("撤回 (2)")
        tap("清空本机历史")
        tap("确认清空")
        text("暂无本机历史")
        assertTrue(data.browse.localHistory.isEmpty())
        assertNoNotice()
    }

    @Test fun backResumesOnlyTheRemainingUndoTime() = history {
        deleteFirst()
        advanceUptime(1_400)
        tap("清空本机历史")
        advanceUptime(5_000)
        (view.context as ComponentActivity).onBackPressedDispatcher.onBackPressed()
        settle()
        assertTrue(texts("清空本机历史？").isEmpty())
        text("撤回删除")
        advanceUptime(2_800)
        assertNoNotice()
        assertEquals(original.drop(1), data.browse.localHistory)
    }

    @Test fun refillingAfterOverflowShowsExactCount() = history {
        repeat(20) { deleteFirst() }
        text("撤回 (20)")
        deleteFirst()
        tap("撤回 (20+)")
        text("撤回 (19)")
        deleteFirst()
        text("撤回 (20)")
        assertTrue(texts("撤回 (20+)").isEmpty())
    }

    @Test fun overflowDropsOnlyTheOldestAndResetsAfterDraining() = history {
        repeat(20) { deleteFirst() }
        text("撤回 (20)")
        deleteFirst()
        text("暂无本机历史")
        tap("撤回 (20+)")
        for (count in 19 downTo 2) tap("撤回 ($count)")
        tap("撤回")
        assertEquals(original.drop(1).asReversed(), restored)
        assertEquals(original.drop(1), data.browse.localHistory)
        assertNoNotice()

        deleteFirst()
        text("撤回")
        repeat(19) { deleteFirst() }
        text("撤回 (20)")
        assertTrue(texts("撤回 (20+)").isEmpty())
    }

    @Test fun confirmedClearCancelsPendingScrollForDelayedRestore() = history(publishRestore = false) {
        deleteFirst()
        tap("撤回")
        assertEquals(listOf(original.first()), restored)
        tap("清空本机历史")
        tap("确认清空")
        text("暂无本机历史")

        // A later history refresh containing the old bvid must not steal the scroll position.
        data.browse = data.browse.copy(localHistory = original.drop(1))
        settle()
        scrollDown()
        data.browse = data.browse.copy(localHistory = original)
        settle()
        assertTrue(scrollPosition() > 0f)
        assertNoNotice()
    }

    @Test fun undoFirstCardScrollsBackToTop() = history {
        val top = text("记录 0").boundsInRoot.top
        deleteFirst()
        scrollDown()
        tap("撤回")
        assertEquals(original, data.browse.localHistory)
        assertEquals(0f, scrollPosition(), 0f)
        assertEquals(top, text("记录 0").boundsInRoot.top, 1f)
    }
}
