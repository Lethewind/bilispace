package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.lethewind.bilispace.model.CompanionTab
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.TextLayoutResult
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.FavoriteFolder
import dev.lethewind.bilispace.model.LibrarySubTab
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.model.SubtitleCue
import dev.lethewind.bilispace.model.UserProfile
import dev.lethewind.bilispace.model.VideoCard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val SHORT = "zh-rCN-w698dp-h393dp-land-220dpi"
private const val NARROW = "zh-rCN-w600dp-h500dp-land-hdpi"
private const val SPLIT = "zh-rCN-w960dp-h540dp-land-hdpi"
private const val DESK = "zh-rCN-w1080dp-h680dp-land-hdpi"
private const val SPLIT_1180 = "zh-rCN-w1180dp-h720dp-land-mdpi"
private const val DEFAULT_1320 = "zh-rCN-w1320dp-h800dp-land-mdpi"
// The floor set by windowConstraints in BiliSpaceApp.
private const val SPATIAL_MIN = "zh-rCN-w720dp-h480dp-land-hdpi"

/** The window can be dragged to any of these sizes. Every primary action has to survive it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CompactWindowTest : VisualWindowTest() {
    private val user = UserProfile(42, "云海观测员", "", level = 5)
    private val density get() = view.resources.displayMetrics.density
    private fun Float.dp() = this / density

    private fun button(node: SemanticsNode) =
        generateSequence(node) { it.parent }.first { it.config.contains(SemanticsActions.OnClick) }

    /** Placement-only relayouts run while drawing, as on a device. A scroll animation needs both every frame. */
    private fun playFrames(count: Int = 60) {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        repeat(count) {
            settle(16)
            view.draw(canvas)
        }
        bitmap.recycle()
    }

    /** boundsInRoot is clipped by parents and the window. A target is reachable only at its full size. */
    private fun assertWhole(node: SemanticsNode, what: String) {
        assertEquals("$what is cut off horizontally", node.size.width.toFloat(), node.boundsInRoot.width, 1f)
        assertEquals("$what is cut off vertically", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
    }

    private fun assertReadable(label: String) {
        val node = text(label)
        assertWhole(node, label)
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
        val layout = layouts.single()
        assertTrue("$label overflows", node.boundsInRoot.height >= layout.size.height - 1)
        assertFalse("$label is ellipsized", layout.isLineEllipsized(layout.lineCount - 1))
    }

    private fun login() {
        browse {
            for (mode in listOf(UiAppearanceMode.LIGHT, UiAppearanceMode.DARK)) {
                data.extra = data.extra.copy(
                    settings = data.extra.settings.copy(appearanceMode = mode), loginMethod = UiLoginMethod.LAN_COMPANION,
                )
                data.openQrLogin()
                settle()
                assertReadable(data.extra.lanCompanionUrl)
                assertReadable("刷新地址")
                UiLoginMethod.entries.forEach { assertReadable(it.label) }
                tap("头显二维码")
                // The code is encoded on a background thread.
                val deadline = System.nanoTime() + 10_000_000_000L
                while (nodes.none { it.describes("登录二维码") && !it.boundsInRoot.isEmpty } && System.nanoTime() < deadline) {
                    Thread.sleep(10)
                    settle(32)
                }
                val code = icon("登录二维码")
                assertWhole(code, "QR code")
                val area = code.boundsInRoot
                assertEquals("QR code must stay square", area.width, area.height, 1f)
                assertTrue("QR code is too small to scan: ${area.width.dp()}dp", area.width.dp() >= 200f)
                assertReadable("打开哔哩哔哩 App → 右上角「扫一扫」")
                assertWhole(button(icon("关闭登录")), "Close button")
            }
        }
    }

    @Test @Config(qualifiers = SHORT) fun loginInShortWindow() = login()
    @Test @Config(qualifiers = NARROW) fun loginInNarrowWindow() = login()
    @Test @Config(qualifiers = SPLIT) fun loginInSplitWindow() = login()
    @Test @Config(qualifiers = SPATIAL_MIN) fun loginAtSpatialMinimum() = login()
    @Test @Config(qualifiers = DESK) fun loginInDeskWindow() = login()

    private fun library() {
        var cleaned = 0
        val actions = object : BiliSpaceActions by browseActions {
            override fun selectLibrarySubTab(tab: LibrarySubTab) { data.browse = data.browse.copy(librarySubTab = tab) }
            override fun clearWatchedFromWatchLater() { cleaned++ }
        }
        data.browse = data.browse.copy(
            user = user, activeTab = MainNavTab.LIBRARY,
            historyItems = data.cards, watchLaterItems = data.cards,
        )
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = data.callbacks) }) {
            for (tab in listOf(LibrarySubTab.HISTORY, LibrarySubTab.WATCH_LATER, LibrarySubTab.FAVORITES)) {
                actions.selectLibrarySubTab(tab)
                playFrames()
                assertWhole(button(text(tab.label)), "Active tab ${tab.label}")
                assertTrue("Filter is unusable: ${field().boundsInRoot.width.dp()}dp", field().boundsInRoot.width.dp() >= 96f)
                if (tab == LibrarySubTab.WATCH_LATER) {
                    val clean = texts("清理").ifEmpty { texts("清理已看完") }.single()
                    assertWhole(button(clean), "Cleanup button")
                    tap(clean.boundsInRoot.center)
                    assertEquals(1, cleaned)
                }
            }
            // The empty state keeps its action on screen too.
            assertReadable("刷新")
            capture("compact_${view.width}x${view.height}_library", view.height, view.width)
        }
    }

    @Test @Config(qualifiers = SHORT) fun libraryInShortWindow() = library()
    @Test @Config(qualifiers = NARROW) fun libraryInNarrowWindow() = library()
    @Test @Config(qualifiers = SPLIT) fun libraryInSplitWindow() = library()
    @Test @Config(qualifiers = SPATIAL_MIN) fun libraryAtSpatialMinimum() = library()

    private fun uploaderSpace(minGridShare: Float) {
        data.extra = data.extra.copy(
            uploaderSpace = UiUploaderSpace(7, "光影手记 Studio", "", "用镜头记录山川湖海，每周更新。", 1_280_000, 236, data.cards),
        )
        browse {
            assertReadable("光影手记 Studio")
            assertReadable("+ 关注")
            assertReadable("投稿 236")
            assertTrue("Search is unusable: ${field().boundsInRoot.width.dp()}dp", field().boundsInRoot.width.dp() >= 96f)
            val grid = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }.boundsInRoot
            assertTrue("Header leaves ${grid.height / view.height} for videos", grid.height / view.height >= minGridShare)
            capture("compact_${view.width}x${view.height}_space", view.height, view.width)
        }
    }

    @Test @Config(qualifiers = SHORT) fun uploaderSpaceInShortWindow() = uploaderSpace(.55f)
    @Test @Config(qualifiers = NARROW) fun uploaderSpaceInNarrowWindow() = uploaderSpace(.6f)
    @Test @Config(qualifiers = SPATIAL_MIN) fun uploaderSpaceAtSpatialMinimum() = uploaderSpace(.55f)

    @Test @Config(qualifiers = SPATIAL_MIN) fun browseAndPlayAtSpatialMinimum() {
        browse {
            for (card in data.cards.take(2)) assertReadable(card.title)
            capture("compact_${view.width}x${view.height}_browse", view.height, view.width)
        }
        data.player = data.player.copy(isOpen = true, isPlaying = false, inMainWindow = true, companionOpen = false)
        window({
            MainBrowseWindow(data.browse.copy(player = data.player), browseActions, v2 = data.extra,
                v2Callbacks = data.callbacks, embeddedVideoSurface = {})
        }) {
            for (label in listOf("返回列表", "更多功能")) assertWhole(button(icon(label)), label)
            capture("compact_${view.width}x${view.height}_player", view.height, view.width)
            data.player = data.player.copy(companionOpen = true)
            settle()
            for (label in listOf("返回列表", "更多功能")) assertWhole(button(icon(label)), label)
            capture("compact_${view.width}x${view.height}_player_details", view.height, view.width)
        }
    }

    private fun covers(cards: List<VideoCard>): List<Rect> =
        nodes.filter { node -> cards.any { node.describes(it.title) } }.map { it.boundsInRoot }.filterNot { it.isEmpty }

    @Test @Config(qualifiers = NARROW) fun narrowGridKeepsTwoColumns() = browse {
        val first = covers(data.cards).groupBy { it.top }.toSortedMap().values.first()
        assertEquals(2, first.size)
        for (card in data.cards.take(2)) assertReadable(card.title)
    }

    @Test @Config(qualifiers = SHORT) fun signedOutDynamicKeepsItsLoginButton() {
        data.browse = data.browse.copy(activeTab = MainNavTab.DYNAMIC)
        browse {
            assertReadable("登录后查看关注动态")
            assertWhole(button(text("登录哔哩哔哩")), "Login button")
            tap("登录哔哩哔哩")
            assertTrue(data.browse.qrLogin.visible)
        }
    }

    /** true where a horizontal line across the grid shows window background between two rows. */
    private fun rowGaps(x: Int, gutter: Int): List<Boolean> {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xff566478.toInt())
        view.draw(Canvas(bitmap))
        return List(view.height) { y -> bitmap.getPixel(x, y) == bitmap.getPixel(gutter, y) }.also { bitmap.recycle() }
    }

    private fun skeletonMatchesLoadedTiles() {
        browse {
            val first = covers(data.cards).minWith(compareBy({ it.top }, { it.left }))
            // The left card padding: never crossed by text, and past the rounded corner.
            val x = (first.left + 9 * density).toInt()
            val gutter = (first.right + 6 * density).toInt()
            val loaded = rowGaps(x, gutter).drop(first.top.toInt())
            data.browse = data.browse.copy(recommendItems = emptyList(), recommendLoading = true)
            settle()
            val skeleton = rowGaps(x, gutter).drop(first.top.toInt())
            assertTrue("No row boundary in view", loaded.drop(1).any { it })
            val moved = loaded.indices.count { loaded[it] != skeleton[it] }
            assertTrue("Tiles jump by $moved px when content arrives", moved <= 4)
        }
    }

    @Test @Config(qualifiers = SPATIAL_MIN) fun skeletonMatchesAtSpatialMinimum() = skeletonMatchesLoadedTiles()
    @Test @Config(qualifiers = DESK) fun skeletonMatchesInDeskWindow() = skeletonMatchesLoadedTiles()
    @Test @Config(qualifiers = SPLIT) fun skeletonMatchesInSplitWindow() = skeletonMatchesLoadedTiles()

    @Test @Config(qualifiers = SPATIAL_MIN)
    fun commentsAndTabsInASeparateWindowLeaveTheVideoSurfaceUnchanged() {
        val likes = mutableListOf<Long>()
        val actions = object : BiliSpaceActions by data {
            override fun toggleCompanion(tab: CompanionTab?) {
                data.player = data.player.copy(
                    companionOpen = tab != null || !data.player.companionOpen,
                    companionTab = tab ?: data.player.companionTab,
                )
            }
            override fun closeCompanion() = toggleCompanion(null)
            override fun toggleCommentLike(rpid: Long) { likes += rpid }
        }
        data.player = data.player.copy(isPlaying = false, inMainWindow = true, companionOpen = false)
        window({
            MainBrowseWindow(
                data.browse.copy(player = data.player), actions, v2 = data.extra, v2Callbacks = data.callbacks,
                embeddedVideoSurface = { Box(it.semantics { contentDescription = "视频表面" }) },
            )
        }) {
            val before = icon("视频表面").boundsInRoot
            assertEquals(Rect(0f, 0f, view.width.toFloat(), view.height.toFloat()), before)
            tap("详情 / 评论")
            assertTrue(texts("热评").isEmpty())
            for (label in listOf("热评", "选集", "相关推荐")) {
                useCompanion()
                assertTrue(targetView.rootView !== view.rootView)
                tap(label)
                if (label == "热评") {
                    val comment = data.player.comments.single()
                    assertReadable(comment.message)
                    val like = button(icon("点赞评论"))
                    assertWhole(like, "点赞评论")
                    assertTrue(like.boundsInRoot.width.dp() >= 72f)
                    tap(like.boundsInRoot.center)
                    assertEquals(listOf(comment.rpid), likes)
                    assertTrue(button(text("发送")).boundsInRoot.width.dp() >= 88f)
                }
                usePlayer()
                val open = icon("视频表面").boundsInRoot
                assertEquals(label, before.width, open.width, 0f)
                assertEquals(label, before.height, open.height, 0f)
                assertEquals(label, before, open)
            }
            tap("收起详情")
            assertFalse(data.player.companionOpen)
            assertEquals(before, icon("视频表面").boundsInRoot)
        }
    }

    private fun assertSplitControlBarHasNoOverflow() {
        data.player = data.player.copy(
            isOpen = true,
            isPlaying = false,
            inMainWindow = true,
            companionOpen = true,
        )
        window({
            MainBrowseWindow(
                data.browse.copy(player = data.player),
                browseActions,
                v2 = data.extra,
                v2Callbacks = data.callbacks,
                embeddedVideoSurface = {},
            )
        }) {
            val moreBtn = button(icon("更多功能"))
            assertWhole(moreBtn, "更多功能")
            assertTrue(
                "更多功能 width must be >= 48dp, actual=${moreBtn.boundsInRoot.width.dp()}dp",
                moreBtn.boundsInRoot.width.dp() >= 48f,
            )
            assertTrue(
                "更多功能 height must be >= 48dp, actual=${moreBtn.boundsInRoot.height.dp()}dp",
                moreBtn.boundsInRoot.height.dp() >= 48f,
            )
            assertWhole(button(icon("返回列表")), "返回列表")
            // Verify every button in the same control row stays non-overlapping and within window bounds.
            val rowY = moreBtn.boundsInRoot.center.y
            val rowButtons = nodes.filter {
                it.config.contains(SemanticsActions.OnClick) && it.boundsInRoot.let { b ->
                    !b.isEmpty && rowY in b.top..b.bottom && b.right <= moreBtn.boundsInRoot.right + 2f
                }
            }.map { it.boundsInRoot }.distinct().sortedBy { it.left }
            assertTrue(rowButtons.isNotEmpty())
            assertTrue(rowButtons.zipWithNext().all { (a, b) -> a.right <= b.left + 1f })
        }
    }

    @Test @Config(qualifiers = DESK) fun splitPlayerControlBarDoesNotSqueezeMoreAt1080dp() =
        assertSplitControlBarHasNoOverflow()

    @Test @Config(qualifiers = SPLIT_1180) fun splitPlayerControlBarDoesNotSqueezeMoreAt1180dp() =
        assertSplitControlBarHasNoOverflow()

    @Test @Config(qualifiers = DEFAULT_1320) fun splitPlayerControlBarDoesNotSqueezeMoreAt1320dp() =
        assertSplitControlBarHasNoOverflow()

    @Test @Config(qualifiers = SPATIAL_MIN) fun ambientAudioAndVinylShelfSurviveSpatialMinimum720x480() {
        // 1. Ambient audio stage at 720x480 with details closed AND details open (narrow icon top bar).
        data.player = data.player.copy(
            isOpen = true,
            isPlaying = false,
            inMainWindow = true,
            audioOnlyMode = true,
            companionOpen = false,
            subtitleCues = listOf(SubtitleCue(0L, 10_000L, "最小窗口护眼字幕")),
        )
        window({
            MainBrowseWindow(
                data.browse.copy(player = data.player),
                browseActions,
                v2 = data.extra,
                v2Callbacks = data.callbacks,
                embeddedVideoSurface = {},
            )
        }) {
            assertWhole(button(icon("返回列表")), "Ambient back (full 720)")
            assertWhole(button(icon("恢复看画面")), "Ambient restore (full 720)")

            // Opening the companion leaves the ambient canvas at the full 720dp.
            data.player = data.player.copy(companionOpen = true)
            settle()
            for (desc in listOf("返回列表", "打开画面墙", "笔记", "恢复看画面")) {
                val btn = button(if (desc == "笔记") text(desc) else icon(desc))
                assertWhole(btn, "Ambient $desc")
                assertTrue(
                    "Ambient $desc width >= 48dp, got ${btn.boundsInRoot.width.dp()}dp",
                    btn.boundsInRoot.width.dp() >= 48f,
                )
            }
        }

        // 2. Vinyl Record Shelf in Favorites at 720x480.
        data.browse = data.browse.copy(
            user = user,
            activeTab = MainNavTab.LIBRARY,
            librarySubTab = LibrarySubTab.FAVORITES,
            favFolders = listOf(FavoriteFolder(101L, "默认收藏夹", 2)),
            selectedFavFolderId = 101L,
            favItems = data.cards.take(3),
            player = data.player.copy(isOpen = false, audioOnlyMode = false),
        )
        window({
            MainBrowseWindow(data.browse, browseActions, v2 = data.extra, v2Callbacks = data.callbacks)
        }) {
            tap("黑胶架")
            settle(200)
            assertWhole(button(text("直接观看")), "Vinyl watch button at 720x480")
            assertWhole(button(text("躺平听播")), "Vinyl ambient button at 720x480")
        }
    }
}
