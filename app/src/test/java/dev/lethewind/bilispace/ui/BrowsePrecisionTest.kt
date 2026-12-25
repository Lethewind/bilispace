package dev.lethewind.bilispace.ui

import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.LibrarySubTab
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.model.UserProfile
import dev.lethewind.bilispace.model.VideoCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val SHORT_WINDOW = "zh-rCN-w698dp-h393dp-land-220dpi"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1080dp-h680dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrowsePrecisionTest : VisualWindowTest() {
    private val events = mutableListOf<String>()
    private val density get() = view.resources.displayMetrics.density
    private val actions = object : BiliSpaceActions by browseActions {
        override fun openVideo(card: VideoCard) { events += "video ${card.bvid}" }
        override fun removeHistoryItem(aid: Long, bvid: String) { events += "remove $bvid" }
        override fun selectMainTab(tab: MainNavTab) {
            events += "tab $tab"
            data.selectMainTab(tab)
        }
    }
    private val callbacks = data.callbacks.copy(
        onOpenUploaderSpace = { mid, _ -> events += "up $mid" },
        onCloseUploaderSpace = {
            events += "close space"
            data.extra = data.extra.copy(uploaderSpace = null)
        },
    )

    private fun screen(verify: () -> Unit) = window({
        MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = callbacks)
    }, verify)

    private fun button(node: SemanticsNode) =
        generateSequence(node) { it.parent }.first { it.config.contains(SemanticsActions.OnClick) }

    private fun authorTarget(name: String): Rect = button(text(name)).boundsInRoot

    private fun expect(event: String, point: Offset) {
        events.clear()
        tap(point)
        assertEquals("Tap at $point", listOf(event), events)
    }

    private fun authorStrip() {
        val cards = data.cards.mapIndexed { i, card -> card.copy(authorMid = 100L + i) }
        data.browse = data.browse.copy(recommendItems = cards)
        screen {
            val card = cards.first()
            val target = authorTarget(card.authorName)
            assertTrue("Author target is ${target.height / density}dp", target.height / density >= 44f)
            val name = text(card.authorName).boundsInRoot
            val tile = button(text(card.title)).boundsInRoot
            assertEquals("No strip of the tile is left below the author", tile.bottom, target.bottom, 1f)
            assertEquals(tile.left, target.left, 1f)
            assertEquals(tile.right, target.right, 1f)
            assertTrue(target.top >= text(card.title).boundsInRoot.bottom - 1f)
            // Drift: below the name, beside it, in the tile's corners.
            expect("up 100", name.center)
            expect("up 100", Offset(name.center.x, tile.bottom - 2 * density))
            expect("up 100", Offset(tile.right - 3 * density, name.center.y))
            expect("up 100", Offset(tile.left + 3 * density, name.center.y))
            events.clear()
            tap(Offset(tile.left + 2 * density, target.top + 2 * density))
            assertTrue("The strip's rounded corner opened $events", events.none { it.startsWith("video") })
            // The rest of the tile still opens the video.
            expect("video demo0", text(card.title).boundsInRoot.center)
            capture("author_strip_${view.width}x${view.height}", view.height, view.width)
        }
    }

    @Test fun authorStripAtSpatialMinimum() = authorStrip()
    @Test @Config(qualifiers = SHORT_WINDOW) fun authorStripInShortWindow() = authorStrip()

    @Test fun compactAndRegularTilesReserveAtLeast44dpForTheAuthor() {
        for (height in listOf(240, 319, 320, 700)) for (width in listOf(420, 700, 960, 1300)) for (columns in 3..5) {
            val grid = VideoGridLayout(width.dp, height.dp, columns)
            assertTrue("$width x $height: ${grid.authorHeight}", grid.authorHeight >= 44.dp)
        }
    }

    @Test fun cardsWithoutAnAuthorPageStillOpenTheVideo() = screen {
        expect("video demo0", text(data.cards.first().authorName).boundsInRoot.center)
    }

    @Test fun removeButtonKeepsItsDistanceFromTheAuthor() {
        val cards = data.cards.mapIndexed { i, card -> card.copy(authorMid = 100L + i, aid = 700L + i) }
        data.browse = data.browse.copy(
            user = UserProfile(42, "云海观测员", "", level = 5), activeTab = MainNavTab.LIBRARY,
            librarySubTab = LibrarySubTab.HISTORY, historyItems = cards,
        )
        screen {
            val author = authorTarget(cards.first().authorName)
            val remove = nodes.filter { node ->
                node.config.contains(SemanticsActions.OnClick) && node.boundsInRoot.top in author.top..author.bottom &&
                    node.boundsInRoot.left >= author.right
            }.minBy { it.boundsInRoot.left }.boundsInRoot
            assertTrue("$author touches $remove", remove.left - author.right >= 7.9f * density)
            events.clear()
            tap(Offset((author.right + remove.left) / 2, remove.center.y))
            assertTrue("The gap must stay silent: $events", events.isEmpty())
            expect("up 100", author.center)
            expect("remove demo0", remove.center)
        }
    }

    private fun railItem(label: String) = button(nodes.filter {
        it.config.getOrNull(SemanticsProperties.Text)?.any { value -> value.text == label } == true
    }.minBy { it.boundsInRoot.left })

    private fun railSelection() = MainNavTab.entries.map { it.label }.plus("设置")
        .filter { railItem(it).config.getOrNull(SemanticsProperties.Selected) == true }

    @Test fun uploaderSpaceDemotesTheOriginTabAndReturnsToIt() {
        data.browse = data.browse.copy(activeTab = MainNavTab.POPULAR)
        for (mode in listOf(UiAppearanceMode.LIGHT, UiAppearanceMode.DARK)) {
            data.extra = data.extra.copy(settings = data.extra.settings.copy(appearanceMode = mode), uploaderSpace = null)
            screen {
                assertEquals(listOf("热门"), railSelection())
                data.extra = data.extra.copy(
                    uploaderSpace = UiUploaderSpace(7, "光影手记 Studio", videoCount = 236, videos = data.cards),
                )
                settle()
                assertEquals(emptyList<String>(), railSelection())
                assertTrue(railItem("热门").config[SemanticsProperties.StateDescription].contains("UP 主空间"))
                assertTrue(railItem("推荐").config.getOrNull(SemanticsProperties.StateDescription) == null)
                capture("rail_in_space_${mode.name.lowercase()}", view.height, view.width)
                events.clear()
                tap(railItem("热门").boundsInRoot.center)
                assertEquals("Back to the origin, without reloading it", listOf("close space"), events)
                assertEquals(listOf("热门"), railSelection())
                assertTrue(railItem("热门").config.getOrNull(SemanticsProperties.StateDescription) == null)
            }
        }
    }

    @Test fun settingsExplainTheColumnLimitAndShowReadableLevels() {
        for (mode in listOf(UiAppearanceMode.LIGHT, UiAppearanceMode.DARK)) {
            data.extra = data.extra.copy(settings = data.extra.settings.copy(appearanceMode = mode))
            data.browse = data.browse.copy(settingsOpen = true, user = UserProfile(42, "云海观测员", "", level = 4))
            screen {
                text("每行最多显示的列数；窗口较窄时会自动减少，拉宽窗口即可恢复")
                text("LV4")
                assertEquals(listOf("设置"), railSelection())
                capture("settings_columns_${mode.name.lowercase()}", view.height, view.width)
            }
        }
    }
}
