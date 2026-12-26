package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.KeyEvent.ACTION_DOWN
import android.view.KeyEvent.ACTION_UP
import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_ESCAPE
import android.view.MotionEvent
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import dev.lethewind.bilispace.api.BiliApiClient
import dev.lethewind.bilispace.api.BiliCookieStore
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.FavoriteFolder
import dev.lethewind.bilispace.model.FavoriteFolderOption
import dev.lethewind.bilispace.model.LibrarySubTab
import dev.lethewind.bilispace.model.LocalHistoryEntry
import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.model.QrLoginState
import dev.lethewind.bilispace.model.QrLoginStatus
import dev.lethewind.bilispace.model.UserProfile
import dev.lethewind.bilispace.model.VideoCard
import dev.lethewind.bilispace.model.VideoCategory
import dev.lethewind.bilispace.state.BrowsePager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val NARROW_SHORT = "zh-rCN-w640dp-h420dp-land-mdpi"
private const val MEDIUM_SHORT = "zh-rCN-w820dp-h520dp-land-mdpi"
private const val HD_LAND = "zh-rCN-w1280dp-h720dp-land-mdpi"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = HD_LAND)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V101BrowseAndModalBugfixTest : VisualWindowTest() {

    private fun dispatchKey(action: Int, code: Int): Boolean {
        val handled = (view.context as ComponentActivity).dispatchKeyEvent(KeyEvent(0, 0, action, code, 0, 0))
        settle(64)
        return handled
    }

    private fun pressKey(code: Int) {
        dispatchKey(ACTION_DOWN, code)
        dispatchKey(ACTION_UP, code)
    }

    private fun button(node: SemanticsNode) =
        generateSequence(node) { it.parent }.first { it.config.contains(SemanticsActions.OnClick) }

    private fun assertWhole(node: SemanticsNode, what: String) {
        assertEquals("$what is cut horizontally", node.size.width.toFloat(), node.boundsInRoot.width, 1f)
        assertEquals("$what is cut vertically", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
    }

    private fun assertReadable(node: SemanticsNode, what: String) {
        assertWhole(node, what)
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
        val layout = layouts.single()
        assertFalse("$what is ellipsized", layout.isLineEllipsized(layout.lineCount - 1))
        assertTrue("$what overflows vertically", node.boundsInRoot.height >= layout.size.height - 1)
    }

    private fun awaitMainCondition(timeoutMs: Long = 3_000L, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (!condition() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun playFrames(count: Int = 24) {
        val bitmap = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        repeat(count) {
            settle(16)
            view.draw(canvas)
        }
        bitmap.recycle()
    }

    // ---- 1. GestureGuideModal focus + D-pad scroll + Escape + narrow single-column ----

    @Test
    @Config(qualifiers = NARROW_SHORT)
    fun gestureGuideModalAcquiresFocusScrollsWithDpadAndClosesOnEscape() {
        var dismissed = 0
        var show by mutableStateOf(false)
        window({
            BiliSpatialTheme(UiAppearanceMode.DARK) {
                val prepare = rememberOverlayBackHandler({ show }) {
                    show = false
                    dismissed++
                }
                Box(Modifier.fillMaxSize()) {
                    BiliTextButton("打开指南", onClick = {
                        prepare()
                        show = true
                    })
                    if (show) {
                        GestureGuideModal(onDismiss = {
                            show = false
                            dismissed++
                        })
                    }
                }
            }
        }) {
            tap("打开指南")
            text("MR 手势与操作指南")
            // Single-column layout at 640x420 keeps cards stacked cleanly instead of two narrow columns.
            val doubleTap = text("画布双击").boundsInRoot
            val longPress = text("画布长按").boundsInRoot
            assertTrue("Cards should stack in narrow window: $doubleTap vs $longPress", longPress.top >= doubleTap.bottom)

            val scrollNode = nodes.single { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
            val before = scrollNode.config[SemanticsProperties.VerticalScrollAxisRange].value()
            assertTrue("Guide should scroll in 420dp height", scrollNode.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() > 0f)

            // Focus was cleared by prepare(), so the modal must self-acquire focus for D-pad scrolling.
            pressKey(KEYCODE_DPAD_DOWN)
            playFrames()
            val after = nodes.single { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
                .config[SemanticsProperties.VerticalScrollAxisRange].value()
            assertTrue("DPAD_DOWN must scroll GestureGuideModal (before=$before, after=$after)", after > before)

            pressKey(KEYCODE_ESCAPE)
            assertEquals(1, dismissed)
            assertTrue(texts("MR 手势与操作指南").isEmpty())
        }
    }

    // ---- 2. Window-level overlay portal covers NavRail & blocks click-through ----

    @Test
    @Config(qualifiers = NARROW_SHORT)
    fun clearLocalHistoryDialogAndGestureGuideCoverNavRailAndBlockClickThrough() {
        val tabSelections = mutableListOf<MainNavTab>()
        val actions = object : BiliSpaceActions by browseActions {
            override fun selectMainTab(tab: MainNavTab) {
                tabSelections += tab
                browseActions.selectMainTab(tab)
            }
        }
        val entries = listOf(
            LocalHistoryEntry("BV1test00001", "本机记录一", "", "测试作者", 120, 30_000L, System.currentTimeMillis(), 1L),
        )
        data.browse = data.browse.copy(activeTab = MainNavTab.LIBRARY, user = null, localHistory = entries)
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = data.callbacks) }) {
            val recommendRail = texts("推荐").minBy { it.boundsInRoot.left }.boundsInRoot.center
            tap("清空本机历史")
            text("清空本机历史？")

            // Tapping over the left NavRail must hit the full-window scrim (dismissing dialog), never switch tabs.
            tabSelections.clear()
            tap(recommendRail)
            assertEquals("NavRail tap must not leak through modal scrim", emptyList<MainNavTab>(), tabSelections)
            assertTrue("Scrim tap dismisses ClearLocalHistoryDialog", texts("清空本机历史？").isEmpty())

            // Re-open and verify Escape closes ClearLocalHistoryDialog too.
            tap("清空本机历史")
            text("清空本机历史？")
            pressKey(KEYCODE_ESCAPE)
            assertTrue("Escape must dismiss ClearLocalHistoryDialog", texts("清空本机历史？").isEmpty())

            // Now open Settings -> GestureGuideModal and verify the same full-window scrim coverage.
            data.browse = data.browse.copy(settingsOpen = true)
            settle()
            val list = nodes.first { it.config.contains(SemanticsActions.ScrollToIndex) }
            assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!(3))
            settle()
            tap("MR 手势与操作指南")
            text("画布双击")
            tabSelections.clear()
            // At 640x420 the full-window GestureGuideModal card spans over NavRail (x=24..616),
            // so tapping NavRail hits the modal card and never leaks through to switch tabs.
            tap(recommendRail)
            assertEquals("NavRail tap must not leak through GestureGuideModal", emptyList<MainNavTab>(), tabSelections)
            // Tapping outside the modal card on the outer scrim dismisses GestureGuideModal.
            tap(Offset(6f, 6f))
            assertTrue("Scrim tap dismisses GestureGuideModal", texts("画布双击").isEmpty())
        }
    }

    // ---- 3. ShareVideoModal state key reset + Escape ----

    @Test
    fun shareModalResetsTimestampTogglePerVideoAndClosesOnEscape() {
        var bvid by mutableStateOf("BV1first00001")
        var posMs by mutableStateOf(0L)
        var dismissed = 0
        window({
            BiliSpatialTheme(UiAppearanceMode.LIGHT) {
                ShareVideoModal(
                    bvid = bvid,
                    title = "测试分享视频",
                    page = 1,
                    totalPages = 1,
                    snapshotPositionMs = posMs,
                    onDismiss = { dismissed++ },
                )
            }
        }) {
            text("https://www.bilibili.com/video/BV1first00001")
            // Switch video with a non-zero timestamp: includeTime must re-initialize to true.
            bvid = "BV1second0002"
            posMs = 65_000L
            settle()
            text("https://www.bilibili.com/video/BV1second0002?t=65")

            pressKey(KEYCODE_ESCAPE)
            assertEquals(1, dismissed)
        }
    }

    // ---- 4. FavoritePicker fits narrow window & closes on Escape ----

    @Test
    @Config(qualifiers = "zh-rCN-w420dp-h520dp-port-mdpi")
    fun favoritePickerFitsNarrowWindowAndClosesOnEscape() {
        var dismissed = 0
        val actions = object : BiliSpaceActions by data {
            override fun dismissFavoritePicker() { dismissed++ }
        }
        val playerState = PlayerUiState(
            favoritePickerVisible = true,
            favoritePickerFolders = listOf(FavoriteFolderOption(1L, "默认收藏夹", 12, true)),
        )
        window({
            BiliSpatialTheme(UiAppearanceMode.DARK) {
                FavoritePicker(playerState, actions)
            }
        }) {
            assertWhole(button(text("取消")), "Cancel button")
            assertWhole(button(text("保存收藏")), "Save button")
            assertWhole(text("默认收藏夹"), "Folder row")
            pressKey(KEYCODE_ESCAPE)
            assertEquals(1, dismissed)
        }
    }

    @Test
    fun playerModalsStillCloseOnSystemBackKey() {
        data.player = data.player.copy(isPlaying = false, danmakuList = emptyList())
        window({
            PlayerCinemaWindow(
                data.player,
                data,
                videoSurface = {},
                v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED, subtitleEnabled = false),
            )
        }) {
            val activity = view.context as ComponentActivity
            val dispatcher = activity.onBackPressedDispatcher
            for ((label, title) in listOf(
                null to "更多功能",
                "扫码接力" to "手机接力 / 扫码分享",
                "手势指南" to "MR 手势与操作指南",
                "弹幕设置" to "弹幕设置",
            )) {
                assertTrue(button(icon("更多功能")).config[SemanticsActions.OnClick].action!!())
                settle(48)
                if (label != null) {
                    if (texts(label).isEmpty()) {
                        assertTrue(button(text("画面与工具")).config[SemanticsActions.OnClick].action!!())
                        settle(48)
                    }
                    assertTrue(button(text(label)).config[SemanticsActions.OnClick].action!!())
                    settle(48)
                }
                text(title)
                assertTrue("Expected enabled callback for $title", dispatcher.hasEnabledCallbacks())
                for (action in listOf(ACTION_DOWN, ACTION_UP)) {
                    activity.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_BACK))
                }
                settle(32)
                assertFalse("Callback remained enabled after BACK on $title (visible=${texts(title).size})", dispatcher.hasEnabledCallbacks())
                assertTrue("Still showing $title", texts(title).isEmpty())
            }
        }
    }

    // ---- 5. SpatialTooltip Popup disappears immediately when embedded player covers browse ----

    @Test
    fun spatialTooltipPopupDismissesImmediatelyWhenEmbeddedPlayerCoversBrowse() {
        var playing by mutableStateOf(false)
        window({
            MainBrowseWindow(
                state = data.browse.copy(player = data.player.copy(isOpen = playing, inMainWindow = true)),
                actions = browseActions,
                v2 = data.extra,
                v2Callbacks = data.callbacks,
                embeddedVideoSurface = { Box(Modifier.fillMaxSize()) },
            )
        }) {
            val refresh = button(icon("刷新")).boundsInRoot.center
            val beforeWindows = WindowInspector.getGlobalWindowViews().size
            val hoverEnter = MotionEvent.obtain(0L, 1L, MotionEvent.ACTION_HOVER_ENTER, refresh.x, refresh.y, 0).apply {
                source = InputDevice.SOURCE_MOUSE
            }
            view.dispatchGenericMotionEvent(hoverEnter)
            hoverEnter.recycle()
            settle(400)
            assertTrue("Tooltip popup should appear on hover dwell", WindowInspector.getGlobalWindowViews().size > beforeWindows)

            // Entering embedded playback hides BrowseTree via layout without disposing it.
            // The floating tooltip Popup window must be dismissed immediately so it never floats over video.
            playing = true
            settle(100)
            assertEquals(
                "Tooltip popup must be removed when embedded player covers browse",
                beforeWindows,
                WindowInspector.getGlobalWindowViews().size,
            )
        }
    }

    // ---- 6. Stable unique keys in VideoGrid & FollowingGrid ----

    @Test
    fun stableUniqueKeysPreserveRemainingCardsOnDeleteAndAvoidDuplicateCrash() {
        val list = listOf(
            VideoCard("BV1A", title = "A", coverUrl = "", authorName = "U"),
            VideoCard("BV1B", title = "B", coverUrl = "", authorName = "U"),
            VideoCard("BV1C", title = "C", coverUrl = "", authorName = "U"),
            VideoCard("BV1B", title = "B2", coverUrl = "", authorName = "U"),
        )
        val keysBefore = stableUniqueKeys(list) { it.bvid }
        assertEquals(listOf("BV1A", "BV1B", "BV1C", "BV1B#1"), keysBefore)

        // Removing the first card must keep BV1B, BV1C, and BV1B#1 keys completely unchanged.
        val keysAfter = stableUniqueKeys(list.drop(1)) { it.bvid }
        assertEquals(listOf("BV1B", "BV1C", "BV1B#1"), keysAfter)

        // Also ensure VideoGrid renders duplicate bvids without throwing IllegalArgumentException.
        window({
            BiliSpatialTheme(UiAppearanceMode.LIGHT) {
                VideoGrid(
                    items = list,
                    columns = 3,
                    loadingMore = false,
                    showProgress = false,
                    gridState = LazyGridState(),
                    watchLaterItems = emptyList(),
                    actions = data,
                    onOpenUploader = { _, _ -> },
                    onLoadMore = {},
                )
            }
        }) {
            text("A")
            text("B")
            text("C")
            text("B2")
        }
    }

    // ---- 7. LoadMoreOnScroll recovers after failed load when user scrolls again ----

    @Test
    fun loadMoreOnScrollRecoversAfterFailedLoadWhenUserScrollsAgain() {
        val items = List(12) { i ->
            VideoCard("BV1load$i", title = "分页视频 $i", coverUrl = "", authorName = "UP$i")
        }
        var loading by mutableStateOf(false)
        var loadMoreCalls = 0
        val gridState = LazyGridState()
        window({
            BiliSpatialTheme(UiAppearanceMode.LIGHT) {
                VideoGrid(
                    items = items,
                    columns = 4,
                    loadingMore = loading,
                    showProgress = false,
                    gridState = gridState,
                    watchLaterItems = emptyList(),
                    actions = data,
                    onOpenUploader = { _, _ -> },
                    onLoadMore = {
                        loadMoreCalls++
                        loading = true
                    },
                )
            }
        }) {
            assertEquals("Initial near-end viewport fires loadMore once", 1, loadMoreCalls)
            // Simulate load failure: loading returns false while item count stays unchanged.
            loading = false
            settle()
            assertEquals("Failed load must not auto-loop while idle", 1, loadMoreCalls)

            // User scrolls again at the bottom -> LoadMoreOnScroll must re-arm and retry once.
            val gridNode = nodes.single { it.config.contains(SemanticsActions.ScrollBy) }
            assertTrue(gridNode.config[SemanticsActions.ScrollBy].action!!(0f, 300f))
            settle()
            assertEquals("Subsequent user scroll at end must trigger loadMore retry", 2, loadMoreCalls)
        }
    }

    // ---- 8. QrLoginModal tab switch avoids duplicate refresh & preserves EXPIRED/ERROR ----

    @Test
    fun qrLoginModalTabSwitchDoesNotDoubleRefreshOrOverwriteExpiredError() {
        var login by mutableStateOf(QrLoginState(visible = true, status = QrLoginStatus.IDLE))
        var method by mutableStateOf(UiLoginMethod.WEB_LOGIN)
        val events = mutableListOf<String>()

        window({
            BiliSpatialTheme(UiAppearanceMode.LIGHT) {
                QrLoginModal(
                    state = login,
                    onRefresh = { events += "refresh" },
                    onDismiss = {},
                    loginMethod = method,
                    onLoginMethodChange = { next ->
                        events += "method:${next.name}"
                        // Simulate asynchronous host: method/status update arrives only after tap completes.
                    },
                    webLoginUrl = "about:blank",
                    lanCompanionUrl = "",
                    onRefreshLanCompanion = { events += "refresh-lan" },
                )
            }
        }) {
            // Tap HEADSET_QR tab while host has not yet updated loginMethod/status.
            tap(UiLoginMethod.HEADSET_QR.label)
            assertEquals(listOf("method:HEADSET_QR"), events)

            // Even when host later publishes EXPIRED/ERROR with blank qrUrl, modal must NOT auto-refresh.
            events.clear()
            method = UiLoginMethod.HEADSET_QR
            login = QrLoginState(visible = true, status = QrLoginStatus.EXPIRED, qrUrl = "")
            settle()
            assertEquals(emptyList<String>(), events)
            text("二维码已过期")

            method = UiLoginMethod.LAN_COMPANION
            login = QrLoginState(visible = true, status = QrLoginStatus.ERROR, message = "端口占用")
            settle()
            assertEquals(emptyList<String>(), events)
            text("端口占用，点「刷新地址」重试")
        }
    }

    // ---- 9. SearchSection localSubmitted reset + suggestion BackHandler ----

    @Test
    fun searchSectionResetsLocalSubmittedOnExternalClearAndDismissesSuggestionsOnBack() {
        val actions = object : BiliSpaceActions by data {
            override fun updateSearchQuery(query: String) {
                data.browse = data.browse.copy(searchQuery = query, searchSubmitted = false, searchResults = emptyList())
                data.extra = data.extra.copy(
                    searchSubmitted = false,
                    searchSuggestions = if (query.isBlank()) emptyList() else listOf("${query}教程", "${query}测评"),
                )
            }

            override fun submitSearch(query: String) {
                // Host intentionally leaves searchSubmitted = false to test localSubmitted fallback cleanup.
                data.browse = data.browse.copy(searchQuery = query, searchResults = emptyList())
            }
        }
        data.browse = data.browse.copy(activeTab = MainNavTab.SEARCH, searchQuery = "", searchResults = emptyList())
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = data.callbacks) }) {
            // Type a query -> suggestions float above. Back press must dismiss suggestions first.
            assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("云海")))
            settle()
            text("云海教程")
            (view.context as ComponentActivity).onBackPressedDispatcher.onBackPressed()
            settle()
            assertTrue("Back press must collapse suggestion overlay", texts("云海教程").isEmpty())

            // Submit search -> enters localSubmitted empty state.
            tap(texts("搜索").maxBy { it.boundsInRoot.left }.boundsInRoot.center)
            text("没有找到相关视频")

            // External state clears query without tapping the field's clear button -> hot board must return.
            data.browse = data.browse.copy(searchQuery = "", searchSubmitted = false, searchResults = emptyList())
            data.extra = data.extra.copy(searchSubmitted = false, searchSuggestions = emptyList())
            settle()
            text("bilibili 热搜")
            assertTrue("Stale localSubmitted must not block hot search board", texts("没有找到相关视频").isEmpty())
        }
    }

    // ---- 10. LibraryActions removeFromWatchLater & removeHistoryItem resolve missing aid ----

    @Test
    fun libraryActionsRemoveWatchLaterAndHistoryResolveMissingAidViaFallback() = runBlocking {
        val deletedWatchLaterAids = mutableListOf<Long>()
        val deletedHistoryAids = mutableListOf<Long>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            val body = when {
                "web-interface/view" in url -> """{"code":0,"data":{"bvid":"BV1noaid0001","aid":98765,"title":"无AID卡片","pic":"","owner":{"mid":1,"name":"UP","face":""},"pages":[{"cid":11,"page":1,"part":"P1","duration":60}]}}"""
                "toview/del" in url -> {
                    val form = okio.Buffer().also { chain.request().body?.writeTo(it) }.readUtf8()
                    Regex("aid=(\\d+)").find(form)?.groupValues?.get(1)?.toLongOrNull()?.let(deletedWatchLaterAids::add)
                    """{"code":0,"data":{}}"""
                }
                "history/delete" in url -> {
                    val form = okio.Buffer().also { chain.request().body?.writeTo(it) }.readUtf8()
                    Regex("kid=archive_(\\d+)").find(form)?.groupValues?.get(1)?.toLongOrNull()?.let(deletedHistoryAids::add)
                    """{"code":0,"data":{}}"""
                }
                else -> """{"code":0,"data":{}}"""
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val cookies = BiliCookieStore(mapOf("SESSDATA" to "s", "bili_jct" to "csrf")) {}
            val api = BiliApiClient(cookies, http)
            val cardWithoutAid = VideoCard(bvid = "BV1noaid0001", aid = 0L, title = "无AID卡片", coverUrl = "", authorName = "UP")
            val state = MutableStateFlow(
                MainBrowseUiState(
                    user = UserProfile(42, "测试用户", ""),
                    watchLaterItems = listOf(cardWithoutAid),
                    watchLaterCount = 1,
                    historyItems = listOf(cardWithoutAid),
                ),
            )
            val pager = BrowsePager(scope, api, state)

            pager.libraryActions.removeFromWatchLater(0L, cardWithoutAid.bvid)
            awaitMainCondition { state.value.watchLaterItems.isEmpty() }
            assertEquals(listOf(98765L), deletedWatchLaterAids)
            assertTrue("Watch later item should be removed after aid fallback", state.value.watchLaterItems.isEmpty())

            pager.libraryActions.removeHistoryItem(0L, cardWithoutAid.bvid)
            awaitMainCondition { state.value.historyItems.isEmpty() }
            assertEquals(listOf(98765L), deletedHistoryAids)
            assertTrue("History item should be removed after aid fallback", state.value.historyItems.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    // ---- 11. BrowsePager isolates popular category exhaustion from ALL ----

    @Test
    fun browsePagerIsolatesPopularCategoryExhaustionFromAllPopular() = runBlocking {
        val popularPages = mutableListOf<Int>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            val body = when {
                url.encodedPath.contains("ranking/v2") ->
                    """{"code":0,"data":{"list":[{"bvid":"BV1tech00001","aid":1,"title":"科技榜1","pic":"","owner":{"mid":1,"name":"UP","face":""},"duration":60,"stat":{"view":100,"danmaku":1}}]}}"""
                url.encodedPath.contains("popular") -> {
                    val pn = url.queryParameter("pn")?.toIntOrNull() ?: 1
                    popularPages += pn
                    """{"code":0,"data":{"list":[{"bvid":"BV1all0000$pn","aid":$pn,"title":"热门第$pn","pic":"","owner":{"mid":1,"name":"UP","face":""},"duration":60,"stat":{"view":100,"danmaku":1}}]}}"""
                }
                else -> """{"code":0,"data":{}}"""
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val api = BiliApiClient(BiliCookieStore(emptyMap()) {}, http)
            val state = MutableStateFlow(MainBrowseUiState(activeTab = MainNavTab.POPULAR, selectedCategory = VideoCategory.ALL))
            val pager = BrowsePager(scope, api, state)

            // Load page 1 of ALL popular.
            pager.load(append = false)
            awaitMainCondition { !state.value.popularLoading && state.value.popularItems.isNotEmpty() }
            assertEquals(listOf(1), popularPages)

            // Switch to TECH ranking (marks TECH as exhausted).
            state.value = state.value.copy(selectedCategory = VideoCategory.TECH, popularItems = emptyList())
            pager.load(append = false)
            awaitMainCondition { !state.value.popularLoading && state.value.popularItems.isNotEmpty() }
            assertEquals(listOf("BV1tech00001"), state.value.popularItems.map { it.bvid })

            // Switch back to ALL with existing page-1 list: ALL must NOT inherit TECH's exhausted state.
            state.value = state.value.copy(
                selectedCategory = VideoCategory.ALL,
                popularItems = listOf(VideoCard("BV1all00001", title = "热门第1", coverUrl = "", authorName = "UP")),
            )
            pager.load(append = true)
            awaitMainCondition { !state.value.popularLoading && state.value.popularItems.size >= 2 }
            assertEquals("ALL popular must still paginate to page 2", listOf(1, 2), popularPages)
            assertEquals(listOf("BV1all00001", "BV1all00002"), state.value.popularItems.map { it.bvid })
        } finally {
            scope.cancel()
        }
    }

    // ---- 12. Library favorite folder switch clears filter query & Back clears query ----

    @Test
    fun libraryFavoriteFolderSwitchClearsFilterQueryAndSupportsBackReset() {
        val folders = listOf(FavoriteFolder(10L, "默认收藏", 2), FavoriteFolder(20L, "稍后学习", 2))
        val folderA = listOf(VideoCard("BV1a1", title = "Rust 教程", coverUrl = "", authorName = "讲师A"))
        val folderB = listOf(VideoCard("BV1b1", title = "空间计算设计", coverUrl = "", authorName = "讲师B"))
        val actions = object : BiliSpaceActions by browseActions {
            override fun selectFavoriteFolder(folderId: Long) {
                data.browse = data.browse.copy(
                    selectedFavFolderId = folderId,
                    favItems = if (folderId == 10L) folderA else folderB,
                )
            }
        }
        data.browse = data.browse.copy(
            user = UserProfile(42, "测试用户", ""),
            activeTab = MainNavTab.LIBRARY,
            librarySubTab = LibrarySubTab.FAVORITES,
            favFolders = folders,
            selectedFavFolderId = 10L,
            favItems = folderA,
        )
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = data.callbacks) }) {
            assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("Rust")))
            settle()
            text("Rust 教程")

            // Switching to folder B must reset the local filter so folder B items are immediately visible.
            tap("稍后学习")
            text("空间计算设计")
            assertEquals("", field().config[SemanticsProperties.EditableText].text)

            // Typing a filter and pressing Back must clear the filter query.
            assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("不存在")))
            settle()
            text("没有匹配的视频")
            (view.context as ComponentActivity).onBackPressedDispatcher.onBackPressed()
            settle()
            assertEquals("", field().config[SemanticsProperties.EditableText].text)
            text("空间计算设计")
        }
    }

    // ---- 13. Narrow window 640x420 top bar keeps title readable with logged-in VIP user ----

    @Test
    @Config(qualifiers = NARROW_SHORT)
    fun narrowWindowTopBarKeepsTitleReadableWithLoggedInVipAccount() {
        data.browse = data.browse.copy(
            activeTab = MainNavTab.RECOMMEND,
            user = UserProfile(42, "云海观测员的超长昵称", "", level = 6, isVip = true, vipLabel = "年度大会员"),
        )
        for (mode in listOf(UiAppearanceMode.LIGHT, UiAppearanceMode.DARK)) {
            data.extra = data.extra.copy(settings = data.extra.settings.copy(appearanceMode = mode))
            browse {
                val topBarTitle = texts("推荐").maxBy { it.boundsInRoot.left }
                assertReadable(topBarTitle, "TopBar title in $mode at 640x420")
                assertWhole(button(icon("刷新")), "Refresh button in $mode")
            }
        }
    }

    // ---- 14. UploaderSpaceView retry refreshes profile without submitting draft query ----

    @Test
    @Config(qualifiers = MEDIUM_SHORT)
    fun uploaderSpaceRetryRefreshesProfileWithoutSubmittingDraftQuery() {
        val calls = mutableListOf<String>()
        val actions = object : BiliSpaceActions by browseActions {
            override fun refreshCurrentTab() { calls += "refresh" }
        }
        val callbacks = data.callbacks.copy(onSearchUploaderSpace = { calls += "search:$it" })
        data.browse = data.browse.copy(errorBanner = "网络连接失败，请重试")
        data.extra = data.extra.copy(
            uploaderSpace = UiUploaderSpace(
                mid = 7L,
                name = "光影手记",
                videos = emptyList(),
                loading = false,
                searchQuery = "",
                profileLoaded = false,
            ),
        )
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = callbacks) }) {
            // User types an unsubmitted draft in the uploader search box, then taps Retry on error card.
            assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("未提交草稿")))
            settle()
            calls.clear()
            tap("重试")
            assertEquals("Retry should refresh uploader profile & videos, not submit draft query", listOf("refresh"), calls)
        }
    }

    // ---- 15. Settings narrow confirmation row & BiliImageCache signed query URL preservation ----

    @Test
    @Config(qualifiers = NARROW_SHORT)
    fun settingsResetConfirmationFitsNarrowWindowAndImageCachePreservesSignedQueryUrls() {
        val signedUrl = "https://i0.hdslb.com/bfs/archive/cover.jpg?auth_key=abc123"
        assertEquals(signedUrl, BiliImageCache.normalizeUrl(signedUrl, 480, 300))
        val fragmentUrl = "https://i0.hdslb.com/bfs/archive/cover.jpg#v1"
        assertEquals(fragmentUrl, BiliImageCache.normalizeUrl(fragmentUrl, 480, 300))
        assertEquals(
            "https://i0.hdslb.com/bfs/archive/cover.jpg@480w_300h_1c.webp",
            BiliImageCache.normalizeUrl("https://i0.hdslb.com/bfs/archive/cover.jpg", 480, 300),
        )

        data.browse = data.browse.copy(settingsOpen = true, user = UserProfile(42, "云海观测员", "", level = 5))
        browse {
            val list = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }
            assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!(3))
            settle()
            // Scroll to the reset row at the bottom of AccountStorageGroup.
            assertTrue(list.config[SemanticsActions.ScrollBy].action!!(0f, 1200f))
            settle()
            tap("恢复默认")
            assertReadable(text("恢复默认设置"), "Reset title in confirming state")
            assertReadable(text("5 秒内再次点击"), "Reset hint in confirming state")
            assertWhole(button(text("确认恢复")), "Confirm reset button")
        }
    }

    // ---- 16. Covered browse BackHandlers must not steal first Back from open player ----

    @Test
    @Config(qualifiers = MEDIUM_SHORT)
    fun embeddedPlayerReceivesFirstBackEvenWhenLibraryFilterQueryIsActive() {
        val folderA = listOf(VideoCard("BV1a1", title = "Rust 教程", coverUrl = "", authorName = "讲师A"))
        var hostBackCalls = 0
        var openPlayer by mutableStateOf(false)
        data.browse = data.browse.copy(
            user = UserProfile(42, "测试用户", ""),
            activeTab = MainNavTab.LIBRARY,
            librarySubTab = LibrarySubTab.FAVORITES,
            favFolders = listOf(FavoriteFolder(10L, "默认收藏", 1)),
            selectedFavFolderId = 10L,
            favItems = folderA,
        )
        data.extra = data.extra.copy(settings = data.extra.settings.copy(standaloneCinemaWindow = false))
        window({
            val backOwner = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!
            androidx.compose.runtime.DisposableEffect(backOwner) {
                val callback = object : androidx.activity.OnBackPressedCallback(true) {
                    override fun handleOnBackPressed() {
                        hostBackCalls++
                        openPlayer = false
                    }
                }
                backOwner.onBackPressedDispatcher.addCallback(callback)
                onDispose { callback.remove() }
            }
            val currentBrowse = if (openPlayer) {
                data.browse.copy(
                    player = data.player.copy(
                        isOpen = true,
                        detail = data.player.detail,
                    ),
                )
            } else {
                data.browse
            }
            MainBrowseWindow(
                state = currentBrowse,
                actions = browseActions,
                v2 = data.extra,
                v2Callbacks = data.callbacks,
                embeddedVideoSurface = { Box(it) },
            )
        }) {
            assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("Rust")))
            settle()
            text("Rust 教程")

            // Open embedded player while the library filter query is non-empty.
            openPlayer = true
            settle()
            // First Back must go to the host/player callback rather than being stolen by the hidden filter.
            (view.context as ComponentActivity).onBackPressedDispatcher.onBackPressed()
            settle()
            assertEquals("First Back while player is open must reach host back handler", 1, hostBackCalls)
            assertFalse("Player should close on first Back", openPlayer)
            // The hidden library filter should still be preserved after returning from playback.
            assertEquals("Rust", field().config[SemanticsProperties.EditableText].text)
        }
    }

    // ---- 17. Short list auto-loads next page even after a prior backward scroll ----

    @Test
    @Config(qualifiers = MEDIUM_SHORT)
    fun loadMoreOnScrollLoadsShortListEvenAfterPriorBackwardScroll() {
        val longList = List(48) { i ->
            VideoCard("BV1long$i", title = "长列表视频 $i", coverUrl = "", authorName = "UP$i")
        }
        val shortList = List(2) { i ->
            VideoCard("BV1short$i", title = "短列表视频 $i", coverUrl = "", authorName = "UP$i")
        }
        var items by mutableStateOf(longList)
        var loading by mutableStateOf(false)
        var loadMoreCalls = 0
        val gridState = LazyGridState(firstVisibleItemIndex = 16)
        window({
            BiliSpatialTheme(UiAppearanceMode.LIGHT) {
                VideoGrid(
                    items = items,
                    columns = 4,
                    loadingMore = loading,
                    showProgress = false,
                    gridState = gridState,
                    watchLaterItems = emptyList(),
                    actions = data,
                    onOpenUploader = { _, _ -> },
                    onLoadMore = { loadMoreCalls++ },
                )
            }
        }) {
            // Scroll upward (backward toward index 0) so gridState.lastScrolledBackward becomes true.
            val gridNode = nodes.single { it.config.contains(SemanticsActions.ScrollBy) }
            assertTrue(gridNode.config[SemanticsActions.ScrollBy].action!!(0f, -300f))
            settle()
            settle()
            assertTrue("Grid should record backward scroll direction", gridState.lastScrolledBackward)

            // Replace with a short 2-item list that fits on screen without scrolling.
            loadMoreCalls = 0
            items = shortList
            settle()
            assertEquals("Short list fitting viewport must still auto-load next page", 1, loadMoreCalls)

            // Staying idle after a failed load must not loop.
            loading = false
            settle()
            assertEquals("Idle short list must not auto-loop", 1, loadMoreCalls)
        }
    }
}
