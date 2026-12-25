package dev.lethewind.bilispace.ui

import android.app.Application
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.model.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the v2.2.0 headset showed: the keyboard stayed up after a search, and options did not read as selected. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1080dp-h680dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V23RealDeviceTest : VisualWindowTest() {
    private val events = mutableListOf<String>()
    private val actions = object : BiliSpaceActions by browseActions {
        override fun submitSearch(query: String) { events += "submit $query"; data.submitSearch(query) }
    }

    private fun screen(verify: () -> Unit) = window({
        MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = data.callbacks)
    }, verify)

    private fun clickable(node: SemanticsNode): SemanticsNode =
        generateSequence(node) { it.parent }.first { it.config.contains(SemanticsActions.OnClick) }

    private val focused get() = field().config.getOrNull(SemanticsProperties.Focused) == true

    private fun openSearch() {
        data.browse = data.browse.copy(activeTab = MainNavTab.SEARCH, searchQuery = "", searchResults = emptyList())
        data.extra = data.extra.copy(searchSuggestions = emptyList(), searchSubmitted = false)
    }

    /** Takes the caret the way a pinch on the capsule does. From here the system keyboard is up. */
    private fun takeCaret() {
        tap(field().boundsInRoot.center)
        assertTrue("A pinch on the capsule takes the caret", focused)
    }

    private fun typing(verify: () -> Unit) {
        openSearch()
        screen {
            // Type the way the keyboard does: every keystroke reaches onValueChange, so the query,
            // the suggestions and the button state all follow.
            for (c in "山海") actions.updateSearchQuery(data.browse.searchQuery + c)
            settle()
            assertTrue("Typing brings the suggestions up", texts("山海之间").isNotEmpty())
            takeCaret()
            assertTrue("The caret is in the field right before the submit", focused)
            events.clear()
            verify()
        }
    }

    /**
     * The submit released the field. The keyboard window is tied to the caret, so with no focused field
     * left the sort strip and the results below are unobstructed. Robolectric has no real IME window, so the
     * observable contract here is the caret, together with the submitted query.
     */
    private fun keyboardReleased() {
        assertFalse("The caret must leave the search field", focused)
        assertTrue("The submit reached the search", events.single().startsWith("submit "))
    }

    @Test fun pickingASuggestionReleasesTheKeyboard() = typing {
        tap(text("山海之间").boundsInRoot.center)
        settle()
        assertEquals(listOf("submit 山海之间"), events)
        keyboardReleased()
        assertEquals("The field shows the picked keyword", "山海之间", data.browse.searchQuery)
        assertTrue("The picked keyword's video is in the results", texts(data.cards.first().title).isNotEmpty())
    }

    @Test fun keyboardSearchKeyReleasesTheKeyboard() = typing {
        assertTrue(field().config[SemanticsActions.OnImeAction].action!!.invoke())
        settle()
        assertEquals(listOf("submit 山海"), events)
        keyboardReleased()
    }

    @Test fun searchButtonReleasesTheKeyboard() = typing {
        // "搜索" also names the rail tab and the top bar. The button is the one on the field's row, to its right.
        val button = texts("搜索").single {
            it.boundsInRoot.top >= field().boundsInRoot.top && it.boundsInRoot.left > field().boundsInRoot.right
        }
        tap(button.boundsInRoot.center)
        assertEquals(listOf("submit 山海"), events)
        keyboardReleased()
    }

    /** Hot search only shows while the field is idle: the caret is taken, nothing is typed. */
    @Test fun hotSearchKeywordReleasesTheKeyboard() {
        openSearch()
        screen {
            takeCaret()
            events.clear()
            tap(text("深空探测").boundsInRoot.center)
            assertEquals(listOf("submit 深空探测"), events)
            keyboardReleased()
        }
    }

    /** An empty field has nothing to search for, so the caret stays for the next keystroke. */
    @Test fun blankSubmitKeepsTheCaret() {
        openSearch()
        screen {
            takeCaret()
            assertTrue(field().config[SemanticsActions.OnImeAction].action!!.invoke())
            settle()
            assertEquals("Nothing was submitted", emptyList<String>(), events)
            assertTrue("The caret stays", focused)
        }
    }

    // ---- selected semantics -------------------------------------------------------------

    /**
     * The node a headset or a screen reader announces for [label]: taken from the tree with descendants
     * merged, which is the one the platform's accessibility service receives. The unmerged tree a test
     * usually walks can show a state on an inner node that never reaches the merged one.
     */
    private fun announced(label: String): SemanticsNode {
        val merged = (view.getChildAt(0) as RootForTest).semanticsOwner.rootSemanticsNode.walk()
        val hit = merged.filter { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
        }
        // Exactly one announcement per label: two would mean the option is split across nodes.
        assertEquals("Nodes announcing 「$label」: " + hit.size, 1, hit.size.toLong())
        return hit.single()
    }

    private fun SemanticsNode.isSelected() = config.getOrNull(SemanticsProperties.Selected) == true

    /** One option in [labels] is selected and every other one states `false`, never "unknown". */
    private fun exactlyOneSelected(labels: List<String>, chosen: String) {
        for (label in labels) {
            val node = announced(label)
            assertTrue("$label must report a selection state", node.config.contains(SemanticsProperties.Selected))
            assertEquals("$label selected", label == chosen, node.isSelected())
        }
    }

    @Test fun settingsChipsReportWhichOptionIsSelected() {
        data.browse = data.browse.copy(settingsOpen = true, user = UserProfile(44, "云海观测员", "", level = 4))
        screen {
            val density = listOf("3 列舒适", "4 列默认", "5 列极速")
            exactlyOneSelected(density, density.first { it.startsWith("${data.extra.settings.safeGridColumns} ") })
        }
    }

    @Test fun appearanceTilesReportWhichModeIsSelected() {
        data.browse = data.browse.copy(settingsOpen = true)
        screen {
            exactlyOneSelected(UiAppearanceMode.entries.map { it.label }, data.extra.settings.appearanceMode.label)
        }
    }

    /** The widest pane the spatial host gives the main window. The page keeps its cards readable there. */
    @Test @Config(qualifiers = "zh-rCN-w1920dp-h1080dp-land-mdpi") fun wideSettingsKeepOptionsReadableAndSelected() {
        data.browse = data.browse.copy(settingsOpen = true, user = UserProfile(44, "云海观测员", "", level = 4))
        screen {
            assertEquals(1920, view.width)
            val density = listOf("3 列舒适", "4 列默认", "5 列极速")
            val chosen = density.first { it.startsWith("${data.extra.settings.safeGridColumns} ") }
            exactlyOneSelected(density, chosen)
            exactlyOneSelected(UiAppearanceMode.entries.map { it.label }, data.extra.settings.appearanceMode.label)
            // Label and its chips stay on one row, with the chips inside the card's right edge.
            val label = text("列表密度").boundsInRoot
            val chips = density.map { announced(it).boundsInRoot }
            assertTrue("Chips sit beside their label: $label vs $chips",
                chips.all { it.left > label.right && it.center.y in label.top..label.bottom })
            assertTrue("Chips stay inside the centred card", chips.all { it.right <= 1584f })
            assertTrue("The column explanation is shown in full",
                text("每行最多显示的列数；窗口较窄时会自动减少，拉宽窗口即可恢复").boundsInRoot.width > 0)
            capture("v23_settings_wide", view.height, view.width)
        }
    }

    @Test fun searchSortChipsReportWhichOrderIsSelected() {
        openSearch()
        screen {
            data.submitSearch("山海")
            settle()
            val orders = UiSearchOrder.entries.map { it.label }
            exactlyOneSelected(orders, "综合排序")
        }
    }

    @Test fun popularCategoriesReportWhichOneIsSelected() {
        screen {
            data.selectMainTab(MainNavTab.POPULAR)
            settle()
            val chosen = data.extra.popularCategories.single { it.rid == data.extra.selectedPopularRid }.label
            exactlyOneSelected(data.extra.popularCategories.map { it.label }, chosen)
        }
    }
}
