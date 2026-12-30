package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.BuildConfig
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.AppSettings
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.model.SpatialDanmakuMode
import dev.lethewind.bilispace.model.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

private const val WIDE = "zh-rCN-w1920dp-h1080dp-land-mdpi"
private const val DEFAULT = "zh-rCN-w1360dp-h765dp-land-mdpi"
private const val MEDIUM = "zh-rCN-w960dp-h540dp-land-mdpi"
private const val PORTRAIT_760 = "zh-rCN-w760dp-h1000dp-port-mdpi"

private const val APPEARANCE = "外观与显示"
private const val ACCOUNT = "账号与存储"
private const val PLAYBACK = "播放与窗口"
private const val DANMAKU = "弹幕与字幕"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = DEFAULT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V26BrowseAndSettingsTest : VisualWindowTest() {
    private val events = mutableListOf<String>()
    private val modes = listOf(UiAppearanceMode.LIGHT, UiAppearanceMode.DARK)
    private val user = UserProfile(42, "云海观测员", "", level = 6, isVip = true)

    private fun screen(verify: () -> Unit) {
        val actions = object : BiliSpaceActions by browseActions {
            override fun selectMainTab(tab: MainNavTab) {
                events += "tab $tab"
                data.selectMainTab(tab)
            }
        }
        val callbacks = data.callbacks.copy(onCloseUploaderSpace = {
            events += "close space"
            data.extra = data.extra.copy(uploaderSpace = null)
        })
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = callbacks) }, verify)
    }

    private fun use(mode: UiAppearanceMode) {
        data.extra = data.extra.copy(settings = data.extra.settings.copy(appearanceMode = mode))
    }

    private fun shot(name: String, mode: UiAppearanceMode) =
        capture("v26_${name}_${mode.name.lowercase()}", view.height, view.width)

    // ---- Window classes

    @Test fun windowClassStepsSitExactlyOnTheirBoundaries() {
        assertEquals(BiliWindowWidthClass.Compact, BiliWindowWidthClass.of(759.dp))
        assertEquals(BiliWindowWidthClass.Medium, BiliWindowWidthClass.of(760.dp))
        assertEquals(BiliWindowWidthClass.Medium, BiliWindowWidthClass.of(1359.dp))
        assertEquals(BiliWindowWidthClass.Expanded, BiliWindowWidthClass.of(1360.dp))
        assertEquals(BiliWindowHeightClass.Short, BiliWindowHeightClass.of(539.dp))
        assertEquals(BiliWindowHeightClass.Standard, BiliWindowHeightClass.of(540.dp))
        assertTrue(BiliWindowClass.of(899.dp, 439.dp).run { foldsAccount && dropsPageHeader })
        assertTrue(BiliWindowClass.of(900.dp, 440.dp).run { !foldsAccount && !dropsPageHeader })
    }

    // ---- Settings

    private fun lists() = nodes.filter { it.config.contains(SemanticsActions.ScrollToIndex) }.sortedBy { it.boundsInRoot.left }

    private fun SemanticsNode.scrollTo(index: Int) {
        assertTrue(config[SemanticsActions.ScrollToIndex].action!!(index))
        settle()
    }

    private fun SemanticsNode.scrollBy(dy: Float) {
        assertTrue(config[SemanticsActions.ScrollBy].action!!(0f, dy))
        settle(1_200)
    }

    private fun SemanticsNode.inside(root: SemanticsNode) = generateSequence(this) { it.parent }.any { it.id == root.id }

    /** Texts of [list] neither leave it sideways nor touch each other. Returns how many were checked. */
    private fun assertTidy(list: SemanticsNode): Int {
        val frame = list.boundsInRoot
        val visible = nodes.filter {
            // The list keeps prefetched and recycled items that are not on screen.
            it.inside(list) && it.layoutInfo.isPlaced && it.config.contains(SemanticsProperties.Text) && !it.boundsInRoot.isEmpty
        }
        for (node in visible) {
            val label = node.config[SemanticsProperties.Text].joinToString { it.text }
            val box = node.boundsInRoot
            assertTrue("$label leaves its column: $box in $frame", box.left >= frame.left && box.right <= frame.right)
            assertEquals("$label is cut off sideways", node.size.width.toFloat(), box.width, 1f)
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
            val layout = layouts.single()
            assertTrue("$label is shortened", !layout.isLineEllipsized(layout.lineCount - 1))
        }
        val boxes = visible.map { it.boundsInRoot.deflate(.5f) }
        for ((i, a) in boxes.withIndex()) for ((j, b) in boxes.withIndex()) {
            if (i < j) assertTrue("Texts overlap at $a and $b", !a.overlaps(b))
        }
        return visible.size
    }

    /** Pages through the whole list and checks every stop. */
    private fun assertTidyThroughout(find: () -> SemanticsNode) {
        find().scrollTo(0)
        var checked = 0
        while (true) {
            checked += assertTidy(find())
            val range = find().config[SemanticsProperties.VerticalScrollAxisRange]
            val before = range.value()
            if (before >= range.maxValue()) break
            find().scrollBy(find().boundsInRoot.height * .8f)
            if (find().config[SemanticsProperties.VerticalScrollAxisRange].value() == before) break
        }
        assertTrue("Nothing was checked", checked > 5)
        find().scrollTo(0)
    }

    @Test fun spatialModeChipsDriveTheSettingsModelOnlyOnSpatialHosts() {
        data.browse = data.browse.copy(settingsOpen = true, user = user)
        screen {
            lists()[1].scrollTo(1)
            text(DANMAKU)
            if (BuildConfig.FLAVOR == "compat3d") {
                assertTrue(texts("空间弹幕").isEmpty())
                return@screen
            }
            for ((label, expected) in listOf(
                "同心曲面" to SpatialDanmakuMode.CONCENTRIC,
                "关闭（平面）" to SpatialDanmakuMode.FLAT,
                "分区景深" to SpatialDanmakuMode.RIBBONS,
            )) {
                tap(text(label).boundsInRoot.center)
                settle()
                assertEquals(expected, data.browse.settings.danmakuSettings.spatialMode)
            }
        }
    }

    private fun twoColumnSettings(name: String) {
        data.browse = data.browse.copy(settingsOpen = true, user = user)
        for (mode in modes) {
            use(mode)
            screen {
                assertEquals("Two independent columns", 2, lists().size)
                val (left, right) = lists().map { it.boundsInRoot }
                assertTrue("Columns overlap: $left $right", left.right < right.left)
                assertEquals("Columns are balanced", left.width, right.width, 1f)
                assertEquals(left.top, right.top, 0f)
                assertTrue("The page uses its width", right.right - left.left > (view.width - 160f) * .98f)
                shot("settings_$name", mode)

                fun column(label: String) = lists().indexOfFirst { text(label).inside(it) }
                assertEquals(0, column(APPEARANCE))
                assertEquals(1, column(PLAYBACK))
                lists()[0].scrollTo(1)
                lists()[1].scrollTo(1)
                assertEquals(0, column(ACCOUNT))
                assertEquals(1, column(DANMAKU))
                text("关于哔哩空间 v${data.extra.appVersionName}")
                shot("settings_${name}_end", mode)

                assertTidyThroughout { lists()[0] }
                assertTidyThroughout { lists()[1] }

                // Tapping the rail entry again returns both columns to the top.
                lists()[0].scrollTo(1)
                lists()[1].scrollTo(1)
                tap(railItem("设置").boundsInRoot.center)
                settle(1_500)
                text(APPEARANCE)
                text(PLAYBACK)
            }
        }
    }

    @Test @Config(qualifiers = WIDE) fun settingsUseTwoColumnsInTheWidestWindow() = twoColumnSettings("1920x1080")

    @Test fun settingsUseTwoColumnsInTheDefaultWindow() = twoColumnSettings("1360x765")

    /** Tall enough to hold every group at once, so all four are seen together without scrolling. */
    @Test @Config(qualifiers = "zh-rCN-w1360dp-h2050dp-port-mdpi") fun allFourGroupsFitTogetherInATallWindow() {
        data.browse = data.browse.copy(settingsOpen = true, user = user)
        for (mode in modes) {
            use(mode)
            screen {
                val (appearance, account, playback, danmaku) =
                    listOf(APPEARANCE, ACCOUNT, PLAYBACK, DANMAKU).map { text(it).boundsInRoot }
                assertTrue(appearance.bottom < account.top && playback.bottom < danmaku.top)
                assertTrue(maxOf(appearance.right, account.right) < minOf(playback.left, danmaku.left))
                val sound = text("声音").boundsInRoot
                val audioSwitch = text("空间声").boundsInRoot
                assertTrue(appearance.bottom < sound.top && sound.bottom < audioSwitch.top)
                assertTrue(audioSwitch.bottom < account.top && audioSwitch.right < playback.left)
                val original = data.browse.settings
                tap("空间声")
                settle()
                assertEquals(original.copy(spatialAudio = true), data.browse.settings)
                tap("空间声")
                settle()
                assertEquals(original, data.browse.settings)
                // The last line of each column is inside the page, clear of its lower margin.
                for (last in listOf("视频带有字幕时自动显示在画面底部", "关于哔哩空间 v${data.extra.appVersionName}")) {
                    assertTrue(text(last).boundsInRoot.bottom < lists().first().boundsInRoot.bottom - 20f)
                }
                lists().forEach { assertTidy(it) }
                shot("settings_1360x2050", mode)
            }
        }
    }

    @Test @Config(qualifiers = MEDIUM) fun settingsStayInOneColumnInAMediumWindow() {
        data.browse = data.browse.copy(settingsOpen = true, user = user)
        for (mode in modes) {
            use(mode)
            screen {
                for ((index, label) in listOf(APPEARANCE, PLAYBACK, DANMAKU, ACCOUNT).withIndex()) {
                    lists().single().scrollTo(index)
                    text(label)
                }
                assertTidyThroughout { lists().single() }
                shot("settings_960x540", mode)
            }
        }
    }

    // ---- Uploader space

    private fun railItem(label: String): SemanticsNode =
        generateSequence(texts(label).minBy { it.boundsInRoot.left }) { it.parent }
            .first { it.config.contains(SemanticsActions.OnClick) }

    private fun railSelection() = MainNavTab.entries.map { it.label }.plus("设置")
        .filter { railItem(it).config.getOrNull(SemanticsProperties.Selected) == true }

    private fun Bitmap.near(a: Offset, b: Offset): Boolean {
        val p = getPixel(a.x.toInt(), a.y.toInt())
        val q = getPixel(b.x.toInt(), b.y.toInt())
        return listOf(16, 8, 0).all { abs((p shr it and 0xff) - (q shr it and 0xff)) <= 5 }
    }

    /** Left middle of an item: inside its rounded fill, clear of icon and label. */
    private fun Rect.fillPoint() = Offset(left + 6f, center.y)

    @Test fun uploaderSpaceLeavesTheRailUnlitAndEveryTabLeavesItInOneTap() {
        data.browse = data.browse.copy(popularItems = data.cards)
        val space = UiUploaderSpace(7, "光影手记 Studio", "", "用镜头记录山川湖海，每周更新。", 1_280_000, 236, data.cards)
        for (mode in modes) {
            use(mode)
            data.browse = data.browse.copy(activeTab = MainNavTab.POPULAR)
            screen {
                assertEquals(listOf("热门"), railSelection())
                val origin = railItem("热门").boundsInRoot.fillPoint()
                val other = railItem("动态").boundsInRoot.fillPoint()
                capture("v26_popular_${mode.name.lowercase()}", view.height, view.width) {
                    assertTrue("The current tab is lit", !it.near(origin, other))
                }

                data.extra = data.extra.copy(uploaderSpace = space)
                settle(1_000)
                assertEquals(emptyList<String>(), railSelection())
                capture("v26_uploader_space_${mode.name.lowercase()}", view.height, view.width) {
                    assertTrue("The origin looks like any other tab", it.near(origin, other))
                }

                events.clear()
                tap(railItem("热门").boundsInRoot.center)
                assertEquals("Back to the origin, without reloading it", listOf("close space"), events)
                assertEquals(listOf("热门"), railSelection())
                assertTrue(texts("光影手记 Studio").isEmpty())

                for (tab in listOf(MainNavTab.RECOMMEND, MainNavTab.DYNAMIC, MainNavTab.SEARCH, MainNavTab.LIBRARY)) {
                    data.extra = data.extra.copy(uploaderSpace = space)
                    settle()
                    events.clear()
                    tap(railItem(tab.label).boundsInRoot.center)
                    assertEquals(listOf("close space", "tab $tab"), events)
                    assertEquals(listOf(tab.label), railSelection())
                }
            }
        }
    }

    // ---- Icons

    @Test fun loopAndChapterTilesHaveIconsOfTheirOwn() {
        val state = data.player.copy(chapters = chapters)
        // The medium bar lists the 10 second seeks next to the chapter jumps.
        val items = (commonMenu(state, data.cinema, ControlLayout.Medium) +
            toolsMenu(state, data.cinema, AppSettings(), ControlLayout.Medium)).flatMap { it.items }
        val icons = items.associate { it.action to it.icon }
        val expected = mapOf(
            MoreMenuAction.Loop to R.drawable.ic_bili_repeat,
            MoreMenuAction.AbLoop to R.drawable.ic_bili_ab_loop,
            MoreMenuAction.PreviousChapter to R.drawable.ic_bili_prev_chapter,
            MoreMenuAction.NextChapter to R.drawable.ic_bili_next_chapter,
            MoreMenuAction.Rewind to R.drawable.ic_bili_rewind,
            MoreMenuAction.Forward to R.drawable.ic_bili_forward,
        )
        for ((action, icon) in expected) {
            assertEquals("$action", icon, icons[action])
            assertEquals("$action shares its icon", 1, items.count { it.icon == icon })
        }
        // Different files could still hold the same drawing.
        val drawings = (expected.values + R.drawable.ic_bili_refresh + R.drawable.ic_bili_skip).map { id ->
            val drawable = RuntimeEnvironment.getApplication().getDrawable(id)
            assertNotNull(drawable)
            val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
            drawable!!.setBounds(0, 0, 48, 48)
            drawable.draw(Canvas(bitmap))
            IntArray(48 * 48).also { bitmap.getPixels(it, 0, 48, 0, 0, 48, 48) }.toList()
        }
        assertTrue(drawings.all { pixels -> pixels.count { it != 0 } > 100 })
        assertEquals(drawings.size, drawings.toSet().size)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w1360dp-h2050dp-land-mdpi")
    fun settingsPreservesKeywordDraftAndResetConfirmationAcross1360dpResize() {
        var windowClass by mutableStateOf(BiliWindowClass.of(1080.dp, 2050.dp))
        window({
            BiliSpatialTheme(UiAppearanceMode.LIGHT) {
                CompositionLocalProvider(LocalBiliWindowClass provides windowClass) {
                    SettingsView(
                        appSettings = data.browse.settings,
                        actions = browseActions,
                        settings = data.extra.settings,
                        user = user,
                        onSettingsChange = {},
                        onLogin = {},
                        onSwitchAccount = {},
                        onLogout = {},
                        imageCacheBytes = 1024L,
                        onClearImageCache = {},
                    )
                }
            }
        }) {
            fun keywordDraftText(): String? = nodes
                .first { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("弹幕屏蔽关键词") }
                .config.getOrNull(SemanticsProperties.EditableText)?.text

            lists().single().scrollTo(2)
            val field = nodes.first { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("弹幕屏蔽关键词") }
            assertTrue(field.config[SemanticsActions.SetText].action!!(AnnotatedString("剧透")))
            settle()
            assertEquals("剧透", keywordDraftText())
            lists().single().scrollTo(3)
            tap(texts("恢复默认").first().boundsInRoot.center)
            assertTrue("Expected reset confirmation before resize", texts("确认恢复").isNotEmpty())

            // Cross the 1360 dp threshold from single column into two columns.
            windowClass = BiliWindowClass.of(1360.dp, 2050.dp)
            settle()
            assertEquals(2, lists().size)
            lists()[0].scrollTo(1)
            assertTrue("Reset confirmation must survive single->two column resize", texts("确认恢复").isNotEmpty())
            lists()[1].scrollTo(1)
            assertEquals("Keyword draft must survive single->two column resize", "剧透", keywordDraftText())

            // Cross back below 1360 dp into single column.
            windowClass = BiliWindowClass.of(1080.dp, 2050.dp)
            settle()
            assertEquals(1, lists().size)
            lists().single().scrollTo(2)
            assertEquals("Keyword draft must survive two->single column resize", "剧透", keywordDraftText())
            lists().single().scrollTo(3)
            assertTrue("Reset confirmation must survive two->single column resize", texts("确认恢复").isNotEmpty())
        }
    }

    @Test
    @Config(qualifiers = PORTRAIT_760)
    fun uploaderSpace760dpPortraitKeepsSearchFieldUsable() {
        val space = UiUploaderSpace(7, "光影手记 Studio", "", "用镜头记录山川湖海，每周更新。", 1_280_000, 236, data.cards)
        data.extra = data.extra.copy(uploaderSpace = space)
        screen {
            val searchNode = nodes.first { it.config.contains(SemanticsActions.SetText) }
            assertTrue(searchNode.config[SemanticsActions.SetText].action!!(AnnotatedString("山海")))
            settle()
            val afterInput = nodes.first { it.config.contains(SemanticsActions.SetText) }
            assertTrue(
                "760dp portrait uploader search input must stay comfortable after typing (width=${afterInput.boundsInRoot.width})",
                afterInput.boundsInRoot.width >= 100f,
            )
        }
    }
}
