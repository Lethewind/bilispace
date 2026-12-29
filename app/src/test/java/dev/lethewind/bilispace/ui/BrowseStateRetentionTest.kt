package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import dev.lethewind.bilispace.BuildConfig
import dev.lethewind.bilispace.api.BiliApiClient
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.state.BiliSpaceController
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What a viewer left behind must still be there, and a page must not claim something that has not happened. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1080dp-h680dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrowseStateRetentionTest : VisualWindowTest() {
    private fun feed(name: String, count: Int = 60) = List(count) {
        VideoCard("$name$it", title = "$name-$it", coverUrl = "", authorName = "UP$it", authorMid = 9)
    }

    private fun firstVisible(name: String): Int = nodes.filter { !it.boundsInRoot.isEmpty }
        .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text }
        .filter { it.startsWith("$name-") }.minOf { it.substringAfter('-').toInt() }

    private fun scroll(by: Float) {
        val list = nodes.filter { it.config.contains(SemanticsActions.ScrollBy) }
            .maxBy { it.boundsInRoot.width * it.boundsInRoot.height }
        assertTrue(list.config[SemanticsActions.ScrollBy].action!!(0f, by))
        settle()
    }

    private fun type(value: String) {
        assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString(value)))
        settle()
    }

    private fun tab(label: String) = generateSequence(text(label)) { it.parent }
        .first { it.config.contains(SemanticsActions.OnClick) }

    @Test @Config(qualifiers = "zh-rCN-w1360dp-h910dp-land-xhdpi")
    fun headsetTabTargetsClearTheSystemDragHandle() = verifyTabTaps()

    @Test @Config(qualifiers = "zh-rCN-w1320dp-h800dp-land-xhdpi")
    fun launchWindowTabTargetsClearTheSystemDragHandle() = verifyTabTaps()

    @Test @Config(qualifiers = "zh-rCN-w720dp-h480dp-land-xhdpi")
    fun shallowHeadsetWindowPlacesTabsBesideTheHandle() = verifyTabTaps()

    private fun verifyTabTaps() {
        data.browse = data.browse.copy(activeTab = MainNavTab.POPULAR,
            user = UserProfile(42, "观众", "", level = 1), librarySubTab = LibrarySubTab.WATCH_LATER)
        data.extra = data.extra.copy(selectedPopularRid = VideoCategory.MUSIC.rid)
        val taps = mutableListOf<String>()
        val actions = object : BiliSpaceActions by browseActions {
            override fun selectLibrarySubTab(tab: LibrarySubTab) { taps += tab.label }
        }
        val callbacks = data.callbacks.copy(onPopularCategorySelect = { taps += it.label })
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = callbacks) }) {
            for (label in listOf("全部", "历史记录")) {
                val bounds = tab(label).boundsInRoot
                println("tab $label window=${view.width}x${view.height} bounds=$bounds")
                if (BuildConfig.FLAVOR == "spatial") {
                    assertTrue("$label $bounds", bounds.left > 600f && bounds.width >= 120f)
                } else {
                    assertTrue(bounds.center.y < 208f)
                }
                tap(bounds.center)
                assertEquals(label, taps.last())
                data.browse = data.browse.copy(activeTab = MainNavTab.LIBRARY)
                settle()
            }
            assertEquals(listOf("全部", "历史记录"), taps)
        }
    }

    @Test fun firstTapOnAllUsesTheWholePopularTabWhileMusicLoads() {
        data.browse = data.browse.copy(activeTab = MainNavTab.POPULAR, popularLoading = true)
        data.extra = data.extra.copy(selectedPopularRid = VideoCategory.MUSIC.rid)
        val selected = mutableListOf<Int>()
        val callbacks = data.callbacks.copy(onPopularCategorySelect = {
            selected += it.rid
            data.extra = data.extra.copy(selectedPopularRid = it.rid)
        })
        window({ MainBrowseWindow(data.browse, browseActions, v2 = data.extra, v2Callbacks = callbacks) }) {
            assertTrue(tab("音乐").config[SemanticsProperties.Selected])
            val bounds = tab("全部").boundsInRoot
            tap(Offset(bounds.left + 3f, bounds.top + 3f))
            assertEquals(listOf(VideoCategory.ALL.rid), selected)
            assertTrue(tab("全部").config[SemanticsProperties.Selected])
            assertFalse(tab("音乐").config[SemanticsProperties.Selected])
        }
    }

    @Test fun firstHistoryPressSurvivesPointerDriftWhenLibraryTabsFit() {
        data.browse = data.browse.copy(
            activeTab = MainNavTab.LIBRARY, user = UserProfile(42, "观众", "", level = 1),
            librarySubTab = LibrarySubTab.WATCH_LATER, watchLaterItems = data.cards, libraryLoading = true,
        )
        val selected = mutableListOf<LibrarySubTab>()
        val actions = object : BiliSpaceActions by browseActions {
            override fun selectLibrarySubTab(tab: LibrarySubTab) {
                selected += tab
                data.browse = data.browse.copy(librarySubTab = tab)
            }
        }
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = data.callbacks) }) {
            assertTrue(tab("稍后再看").config[SemanticsProperties.Selected])
            val center = tab("历史记录").boundsInRoot.center
            val start = SystemClock.uptimeMillis()
            touch(start, MotionEvent.ACTION_DOWN, center)
            touch(start, MotionEvent.ACTION_MOVE, center + Offset(14f, 0f))
            touch(start, MotionEvent.ACTION_UP, center + Offset(14f, 0f))
            assertEquals(listOf(LibrarySubTab.HISTORY), selected)
            assertTrue(tab("历史记录").config[SemanticsProperties.Selected])
            assertFalse(tab("稍后再看").config[SemanticsProperties.Selected])
            tap("稍后再看")
            val bounds = tab("历史记录").boundsInRoot
            tap(Offset(bounds.left + 3f, bounds.bottom - 3f))
            assertEquals(listOf(LibrarySubTab.HISTORY, LibrarySubTab.WATCH_LATER, LibrarySubTab.HISTORY), selected)
        }
    }

    @Test fun gridsReturnToTheRowTheyWereLeftAt() {
        data.browse = data.browse.copy(recommendItems = feed("推"), popularItems = feed("热"))
        browse {
            scroll(3000f)
            val row = firstVisible("推")
            assertTrue(row > 10)
            tap("热门")
            assertEquals(0, firstVisible("热"))
            tap("推荐")
            assertEquals("After another tab", row, firstVisible("推"))
            data.browse = data.browse.copy(settingsOpen = true)
            settle()
            data.browse = data.browse.copy(settingsOpen = false)
            settle()
            assertEquals("After the settings", row, firstVisible("推"))
            data.extra = data.extra.copy(uploaderSpace = UiUploaderSpace(9, "UP", videos = feed("投")))
            settle()
            assertEquals(0, firstVisible("投"))
            data.extra = data.extra.copy(uploaderSpace = null)
            settle()
            assertEquals("After an uploader's page", row, firstVisible("推"))
        }
    }

    @Test fun searchResultsReturnToTheirRowAndANewSearchStartsAtTheTop() {
        data.browse = data.browse.copy(activeTab = MainNavTab.SEARCH, searchQuery = "山", searchSubmitted = true, searchResults = feed("搜"))
        data.extra = data.extra.copy(searchSubmitted = true)
        browse {
            scroll(3000f)
            val row = firstVisible("搜")
            assertTrue(row > 10)
            data.extra = data.extra.copy(uploaderSpace = UiUploaderSpace(9, "UP", videos = feed("投")))
            settle()
            data.extra = data.extra.copy(uploaderSpace = null)
            settle()
            assertEquals(row, firstVisible("搜"))
            data.browse = data.browse.copy(searchQuery = "海", searchResults = emptyList(), searchLoading = true)
            settle()
            data.browse = data.browse.copy(searchResults = feed("新"), searchLoading = false)
            settle()
            assertEquals(0, firstVisible("新"))
        }
    }

    @Test fun refreshAndCategoryReloadsStartAtTheTop() {
        var more = 0
        val actions = object : BiliSpaceActions by browseActions {
            override fun loadMoreCurrentTab() { more++ }
        }
        data.browse = data.browse.copy(recommendItems = feed("旧"), popularItems = feed("甲"))
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = data.callbacks) }) {
            scroll(6000f)
            assertTrue(firstVisible("旧") > 30)
            more = 0
            tap(icon("刷新").boundsInRoot.center)
            data.browse = data.browse.copy(recommendItems = feed("新", 20))
            settle()
            assertEquals(0, firstVisible("新"))
            assertEquals("A refresh must not ask for page two", 0, more)
            // Switching the category empties the list first. Coming back to one is a fresh load as well.
            tap("热门")
            scroll(3000f)
            data.browse = data.browse.copy(popularItems = emptyList(), popularLoading = true)
            settle()
            data.browse = data.browse.copy(popularItems = feed("乙", 20), popularLoading = false)
            settle()
            assertEquals(0, firstVisible("乙"))
        }
    }

    @Test fun reselectLibraryResetsTheVisibleHistoryAndVinylLists() {
        val cards = feed("专辑")
        val history = cards.mapIndexed { index, video ->
            LocalHistoryEntry(video.bvid, video.title, "", video.authorName, 90, 0, 200L - index, index + 1L)
        }
        data.browse = data.browse.copy(activeTab = MainNavTab.LIBRARY, localHistory = history)
        window({ MainBrowseWindow(data.browse, browseActions, v2 = data.extra, v2Callbacks = data.callbacks) }) {
            fun offset() = nodes.filter { it.config.contains(SemanticsActions.ScrollToIndex) }
                .maxBy { it.boundsInRoot.height }.config[SemanticsProperties.VerticalScrollAxisRange].value()
            fun returnToTop() {
                scroll(1800f)
                assertTrue(offset() > 0f)
                tap("我的")
                settle(900)
                assertEquals(0f, offset(), 0f)
            }
            returnToTop()
            data.browse = data.browse.copy(user = UserProfile(7, "听众", ""), librarySubTab = LibrarySubTab.FAVORITES,
                favFolders = listOf(FavoriteFolder(8, "音乐", 60)), selectedFavFolderId = 8, favItems = cards)
            settle()
            tap("黑胶架")
            returnToTop()
            scroll(1800f)
            tap(icon("刷新").boundsInRoot.center)
            settle(900)
            assertEquals(0f, offset(), 0f)
        }
    }

    @Test fun shortVinylShelfCanRetryTwiceAndFilteringShowsItsScope() {
        val cards = feed("唱片", 2)
        data.browse = data.browse.copy(activeTab = MainNavTab.LIBRARY, user = UserProfile(7, "听众", ""),
            librarySubTab = LibrarySubTab.FAVORITES, favFolders = listOf(FavoriteFolder(8, "音乐", 40)),
            selectedFavFolderId = 8, favItems = cards, libraryHasMore = true)
        var attempts = 0
        val actions = object : BiliSpaceActions by browseActions {
            override fun loadMoreCurrentTab() {
                if (!data.browse.libraryAppendFailed) return
                attempts++
                if (attempts == 2) data.browse = data.browse.copy(
                    favItems = cards + feed("下一页", 2), libraryAppendFailed = false)
            }
        }
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = data.callbacks) }) {
            tap("黑胶架")
            data.browse = data.browse.copy(libraryAppendFailed = true)
            settle()
            assertEquals(0, attempts)
            repeat(2) { tap("加载失败，重试更多唱片") }
            assertEquals(2, attempts)
            assertTrue(texts("加载失败，重试更多唱片").isEmpty())
            type("下一页")
            text("仅筛选已加载的内容")
            text("继续加载")
            text("下一页-0")
            data.browse = data.browse.copy(librarySubTab = LibrarySubTab.BANGUMI)
            settle()
            type("作品")
            text("仅筛选已加载的内容")
            text("继续加载")
        }
    }

    @Test fun editingASubmittedSearchDoesNotReportMissingResults() {
        val actions = object : BiliSpaceActions by data {
            override fun updateSearchQuery(query: String) {
                data.browse = data.browse.copy(searchQuery = query, searchSubmitted = false, searchResults = emptyList())
                data.extra = data.extra.copy(searchSubmitted = false)
            }
        }
        data.browse = data.browse.copy(activeTab = MainNavTab.SEARCH)
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = data.callbacks) }) {
            type("山海")
            tap(texts("搜索").maxBy { it.boundsInRoot.left }.boundsInRoot.center)
            assertTrue(data.browse.searchResults.isNotEmpty())
            type("山海经")
            assertTrue(texts("没有找到相关视频").isEmpty())
            text("已为你隐藏热搜，专注当前输入")
            // A search that really came back empty still says so.
            type("zzz")
            tap(texts("搜索").maxBy { it.boundsInRoot.left }.boundsInRoot.center)
            text("没有找到相关视频")
        }
    }

    @Test fun aFailedLoadIsNotCalledEmpty() {
        data.browse = data.browse.copy(user = UserProfile(42, "云海", ""), activeTab = MainNavTab.LIBRARY, errorBanner = "网络连接失败，请重试")
        browse {
            text("内容没有加载出来")
            assertTrue(texts("还没有观看记录").isEmpty())
            data.browse = data.browse.copy(errorBanner = null)
            settle()
            text("还没有观看记录")
            data.browse = data.browse.copy(activeTab = MainNavTab.SEARCH, searchQuery = "山", errorBanner = "网络连接失败，请重试")
            data.extra = data.extra.copy(searchSubmitted = true)
            settle()
            text("内容没有加载出来")
            assertTrue(texts("没有找到相关视频").isEmpty())
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w698dp-h393dp-land-mdpi") fun everySuggestionIsReachableInAShortWindow() {
        data.browse = data.browse.copy(activeTab = MainNavTab.SEARCH, searchQuery = "山")
        data.extra = data.extra.copy(searchSuggestions = List(8) { "山 联想$it" })
        browse {
            assertTrue(texts("山 联想7").all { it.boundsInRoot.isEmpty })
            val list = generateSequence(texts("山 联想0").single()) { it.parent }.first { it.config.contains(SemanticsActions.ScrollBy) }
            list.config[SemanticsActions.ScrollBy].action!!(0f, 2000f)
            settle()
            // Scrolling only moves a layer. Drawing refreshes the reported bounds.
            view.draw(Canvas(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)))
            assertTrue(text("山 联想7").boundsInRoot.bottom <= view.height)
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w720dp-h480dp-land-mdpi") fun logoutStaysReadableInANarrowWindow() {
        val name = "云海观测员的超长昵称"
        data.browse = data.browse.copy(user = UserProfile(42, name, "", level = 6, isVip = true, vipLabel = "年度大会员"))
        browse {
            tap(texts(name).maxBy { it.boundsInRoot.left }.boundsInRoot.center)
            val layouts = mutableListOf<TextLayoutResult>()
            text("退出登录").config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
            assertEquals("Not cut", "退出登录".length, layouts.single().getLineEnd(0, visibleEnd = true))
            assertTrue("The title keeps its place", texts("推荐").any { it.boundsInRoot.left > 120f && it.boundsInRoot.width > 40f })
            capture("narrow_account_logout", view.height, view.width)
            // The avatar folds it back.
            tap(texts("云").maxBy { it.boundsInRoot.left }.boundsInRoot.center)
            assertTrue(texts("退出登录").isEmpty())
        }
    }

    // ---- login dialog, driven by the real controller -------------------------------------------------

    private fun login(verify: (BiliSpaceController) -> Unit) {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"code":0,"data":{}}""".toResponseBody()).build()
        }.build()
        val controller = BiliSpaceController(RuntimeEnvironment.getApplication()) { BiliApiClient(it, http) }
        window({
            val state by controller.state.collectAsState()
            MainBrowseWindow(
                state, controller,
                v2 = UiV2BrowseExtra(webLoginUrl = "about:blank", loginMethod = UiLoginMethod.valueOf(state.qrLogin.method.name),
                    lanCompanionUrl = state.qrLogin.lanUrl,
                    lanCompanionLoading = state.qrLogin.method == LoginMethod.LAN_COMPANION && state.qrLogin.status == QrLoginStatus.LOADING),
                v2Callbacks = UiV2Callbacks(
                    onLoginMethodChange = { controller.selectLoginMethod(LoginMethod.valueOf(it.name)) },
                    onRefreshLanCompanion = controller::refreshQrCode,
                ),
            )
        }) { verify(controller) }
    }

    @Test fun closingTheLoginDialogKeepsItClosed() = login { controller ->
        repeat(2) {
            controller.openQrLogin()
            settle()
            text("登录哔哩哔哩")
            tap(icon("关闭登录").boundsInRoot.center)
            settle(1_000)
            assertFalse("The dialog opened itself again", controller.state.value.qrLogin.visible)
            assertTrue(texts("登录哔哩哔哩").isEmpty())
        }
    }

    @Test fun aFinishedLoginDoesNotAskForAnotherCode() {
        var refreshes = 0
        val actions = object : BiliSpaceActions by data {
            override fun refreshQrCode() { refreshes++ }
        }
        data.browse = data.browse.copy(qrLogin = QrLoginState(true, method = LoginMethod.LAN_COMPANION, lanUrl = "http://192.0.2.1"))
        data.extra = data.extra.copy(loginMethod = UiLoginMethod.LAN_COMPANION)
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = data.callbacks) }) {
            // What the controller publishes after a confirmed login.
            data.browse = data.browse.copy(qrLogin = QrLoginState(status = QrLoginStatus.SUCCESS))
            data.extra = data.extra.copy(loginMethod = UiLoginMethod.HEADSET_QR)
            settle(1_000)
            assertEquals(0, refreshes)
            assertTrue(texts("登录哔哩哔哩").isEmpty())
        }
    }

    @Test fun anExpiredPhoneAddressSaysSo() {
        data.browse = data.browse.copy(qrLogin = QrLoginState(true, QrLoginStatus.EXPIRED, method = LoginMethod.LAN_COMPANION))
        data.extra = data.extra.copy(loginMethod = UiLoginMethod.LAN_COMPANION, lanCompanionUrl = "")
        browse {
            assertTrue(texts("正在启动头显局域网服务…").isEmpty())
            text("地址已过期，点「刷新地址」重新获取")
            data.browse = data.browse.copy(qrLogin = data.browse.qrLogin.copy(status = QrLoginStatus.ERROR, message = "网络连接失败，请重试"))
            settle()
            text("网络连接失败，请重试，点「刷新地址」重试")
            data.browse = data.browse.copy(qrLogin = data.browse.qrLogin.copy(status = QrLoginStatus.LOADING))
            settle()
            text("正在启动头显局域网服务…")
        }
    }
}
