package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import dev.lethewind.bilispace.cinema.CinemaControls
import dev.lethewind.bilispace.cinema.CinemaScaleGesture
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.core.view.descendants
import dev.lethewind.bilispace.model.AppSettings
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.CompanionTab
import dev.lethewind.bilispace.model.DanmakuMode
import dev.lethewind.bilispace.model.DynamicUploaderChip
import dev.lethewind.bilispace.model.FavoriteFolder
import dev.lethewind.bilispace.model.LibrarySubTab
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.model.QrLoginStatus
import dev.lethewind.bilispace.model.UserProfile
import dev.lethewind.bilispace.model.VideoCard
import dev.lethewind.bilispace.model.VideoChapter
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

abstract class VisualWindowTest {
    private val clock = BroadcastFrameClock()
    private var frameTime = 0L
    internal val data = VisualFixtures()
    protected lateinit var view: ComposeView
    private lateinit var recomposer: Recomposer
    private var companionContent: View? = null
    protected val targetView: View get() = companionContent ?: view

    /** Switch both semantics and input to the actual Compose root in the platform window. */
    protected fun useCompanion() {
        val window = WindowInspector.getGlobalWindowViews()
            .filterIsInstance<ViewGroup>()
            .filter { it !== view.rootView }
            .single { root -> root.descendants.filterIsInstance<RootForTest>().any { owner ->
                owner.semanticsOwner.unmergedRootSemanticsNode.walk().any {
                    it.config.getOrNull(SemanticsProperties.PaneTitle) == "播放详情"
                }
            } }
        val child = window.descendants.first { it is RootForTest }
        setWindowFocus(window, true)
        (child as RootForTest).measureAndLayoutForTest()
        child.requestFocusFromTouch()
        companionContent = child
        settle(64)
        assertTrue(child.width > 0 && child.height > 0)
    }

    // Mirror ActivityController.windowFocusChanged for a window without an Activity.
    private fun setWindowFocus(window: View, focused: Boolean) {
        val root = ReflectionHelpers.callInstanceMethod<Any>(window, "getViewRootImpl")
        ReflectionHelpers.callInstanceMethod<Unit>(
            root, "windowFocusChanged", ClassParameter.from(Boolean::class.javaPrimitiveType!!, focused),
        )
        settle(64)
    }

    protected fun usePlayer() {
        companionContent?.takeIf { it.isAttachedToWindow }?.let { setWindowFocus(it.rootView, false) }
        companionContent = null
        view.rootView.dispatchWindowFocusChanged(true)
        settle(64)
    }

    /** Grows only when a recomposition changed something. Draw and layer animations leave it alone. */
    protected val recompositions: Long get() = recomposer.changeCount

    /** False once no animation or effect is waiting for another frame. */
    protected val animating: Boolean get() = clock.hasAwaiters

    @After fun reset() {
        BiliImageCache.clear()
        SpatialUiSession.appearanceMode = UiAppearanceMode.DARK
        SpatialUiSession.alwaysShowPlayerControls = false
    }

    protected fun window(content: @Composable () -> Unit, verify: () -> Unit) {
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            data.seedImages()
            val activity = controller.get()
            view = ComposeView(activity)
            // Each Robolectric test gets a new looper. Drive the composition with a per-test
            // clock so later activities never wait on a previous Choreographer.
            val scope = CoroutineScope(Dispatchers.Main.immediate + clock)
            recomposer = Recomposer(scope.coroutineContext)
            scope.launch { recomposer.runRecomposeAndApplyChanges() }
            view.setParentCompositionContext(recomposer)
            activity.setContentView(view)
            try {
                view.setContent(content)
                controller.windowFocusChanged(true)
                settle()
                verify()
            } finally {
                companionContent = null
                view.disposeComposition()
                recomposer.cancel()
                scope.cancel()
            }
        }
    }

    protected val browseActions: BiliSpaceActions = object : BiliSpaceActions by data {
        override fun updateSettings(transform: (AppSettings) -> AppSettings) {
            data.browse = data.browse.copy(settings = transform(data.browse.settings))
        }
        override fun selectDynamicUploader(mid: Long?) {
            val uploader = data.browse.dynamicUploaders.find { it.mid == mid }
            data.browse = data.browse.copy(
                selectedDynamicUploaderMid = mid,
                dynamicItems = if (uploader == null) data.cards else data.cards.map {
                    it.copy(authorName = uploader.name, authorFaceUrl = uploader.faceUrl, authorMid = uploader.mid)
                },
            )
        }
        override fun selectFavoriteFolder(folderId: Long) {
            data.browse = data.browse.copy(selectedFavFolderId = folderId)
        }
        override fun openSettings() { data.browse = data.browse.copy(settingsOpen = true) }
        override fun closeSettings() { data.browse = data.browse.copy(settingsOpen = false) }
        override fun refreshQrCode() {
            data.browse = data.browse.copy(qrLogin = data.browse.qrLogin.copy(status = QrLoginStatus.IDLE))
        }
    }

    protected fun browse(verify: () -> Unit) = window({
        MainBrowseWindow(data.browse, browseActions, v2 = data.extra, v2Callbacks = data.callbacks)
    }, verify)

    protected fun settle(ms: Long = 500) {
        repeat((ms / 16).toInt()) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            if (frameTime == 0L) frameTime = System.nanoTime()
            frameTime += 16_000_000
            clock.sendFrame(frameTime)
            // A synthetic frame has no platform draw pass to lay out newly composed children.
            (view.getChildAt(0) as? RootForTest)?.measureAndLayoutForTest()
            if (companionContent?.isAttachedToWindow == true) {
                (companionContent as RootForTest).measureAndLayoutForTest()
            }
        }
    }

    // Native rendering can also advance the Android clock while the looper drains.
    protected fun advanceUptime(ms: Long) {
        val deadline = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < deadline) settle(16)
    }

    protected fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    protected val nodes: List<SemanticsNode>
        get() = ((companionContent ?: view.getChildAt(0)) as RootForTest).semanticsOwner.unmergedRootSemanticsNode.walk()

    protected fun texts(label: String) = nodes.filter {
        it.config.getOrNull(SemanticsProperties.Text)?.any { value -> value.text == label } == true
    }

    protected fun text(label: String): SemanticsNode = texts(label).firstOrNull { !it.boundsInRoot.isEmpty }
        ?: error("Missing visible text: $label")

    protected fun SemanticsNode.describes(label: String) =
        config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true

    protected fun icon(label: String) = nodes.firstOrNull { it.describes(label) && !it.boundsInRoot.isEmpty }
        ?: error("Missing visible image: $label")

    protected fun tap(label: String) = tap(text(label).boundsInRoot.center)

    protected fun tap(point: Offset) {
        val now = SystemClock.uptimeMillis()
        touch(now, MotionEvent.ACTION_DOWN, point)
        touch(now, MotionEvent.ACTION_UP, point)
        settle()
    }

    protected fun touch(start: Long, action: Int, point: Offset) {
        val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, point.x, point.y, 0)
        try {
            val handled = targetView.dispatchTouchEvent(event)
            if (action != MotionEvent.ACTION_CANCEL) assertTrue("Unhandled touch at $point", handled)
        } finally {
            event.recycle()
        }
        settle(32)
    }

    protected fun capture(name: String, height: Int = 1820, width: Int = 2720, check: (Bitmap) -> Unit = {}): Int {
        assertEquals(width, view.width)
        assertEquals(height, view.height)
        val paint = Paint()
        for (glyph in "设置搜索弹幕") assertTrue("Missing glyph $glyph", paint.hasGlyph(glyph.toString()))
        // Keep the full player and render the adjacent window in its own pixel space.
        val side = companionContent
        val bitmap = Bitmap.createBitmap(width + (side?.width ?: 0), maxOf(height, side?.height ?: 0), Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xff566478.toInt()) // Neutral backdrop behind the translucent spatial window.
        val canvas = Canvas(bitmap)
        view.draw(canvas)
        if (side != null) {
            canvas.save()
            canvas.translate(width.toFloat(), (bitmap.height - side.height) / 2f)
            side.draw(canvas)
            canvas.restore()
        }
        for (popup in tooltipWindows().filterNot { it === side?.rootView }) {
            val params = popup.layoutParams as WindowManager.LayoutParams
            canvas.save()
            canvas.translate(params.x.toFloat(), params.y.toFloat())
            popup.draw(canvas)
            canvas.restore()
        }
        check(bitmap)
        val samples = mutableSetOf<Int>()
        for (y in 0 until bitmap.height step 13) {
            for (x in 0 until bitmap.width step 13) samples.add(bitmap.getPixel(x, y))
        }
        assertTrue("Blank frame: $name", samples.size > 100)
        val output = File(System.getProperty("bilispace.visualDir", "build/visual-checks"), "$name.png")
        output.parentFile?.mkdirs()
        output.outputStream().buffered().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        println("$name ${bitmap.width}x${bitmap.height} sampled colors=${samples.size}")
        val background = bitmap.getPixel(0, 0)
        bitmap.recycle()
        return background
    }

    protected fun field() = nodes.single { it.config.contains(SemanticsActions.SetText) }

    protected fun tooltipWindows() = WindowInspector.getGlobalWindowViews().filter {
        (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL
    }

    protected fun hover(action: Int, point: Offset) {
        mouse(action, point)
        settle()
    }

    protected fun mouse(action: Int, point: Offset) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(
            now, now, action, 1,
            arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }),
            arrayOf(MotionEvent.PointerCoords().apply { x = point.x; y = point.y }),
            0, if (action == MotionEvent.ACTION_DOWN) MotionEvent.BUTTON_PRIMARY else 0,
            1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0,
        )
        try {
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP) {
                assertTrue(targetView.dispatchTouchEvent(event))
            } else {
                targetView.dispatchGenericMotionEvent(event)
            }
        } finally {
            event.recycle()
        }
        settle(32)
    }

    protected val chapters = listOf(
        VideoChapter("夜色中的山谷", 0, 125),
        VideoChapter("日出前的蓝调时刻", 125, 240),
        VideoChapter("第一缕阳光", 240, 360),
        VideoChapter("云海漫过山脊", 360, 492),
        VideoChapter("拍摄手记", 492, 600),
    )
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1360dp-h910dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VisualUiTest : VisualWindowTest() {
    private fun assertFourColumns() {
        val covers = nodes.filter { node -> data.cards.any { node.describes(it.title) } }
            .map { it.boundsInRoot }.filterNot { it.isEmpty }
        val rows = covers.groupBy { it.top }.toSortedMap().values
        assertTrue(rows.size >= 2)
        for (row in rows.take(2)) {
            assertEquals(4, row.size)
            assertTrue(row.sortedBy { it.left }.zipWithNext().all { (a, b) -> a.right < b.left })
        }
        println("Grid: ${rows.first().sortedBy { it.left }}")
    }

    @Test fun browseAndChangeAppearance() = browse {
        assertFourColumns()
        assertTrue(Color.red(capture("01_main_light_4col")) > 180)
        tap("设置")
        tap("深色影院")
        assertEquals(UiAppearanceMode.DARK, data.extra.settings.appearanceMode)
        tap("热门")
        assertFalse(data.browse.settingsOpen)
        tap("科技")
        assertEquals(188, data.extra.selectedPopularRid)
        assertFourColumns()
        assertTrue(Color.red(capture("02_main_dark_4col")) < 80)
    }

    @Test fun typeAndSubmitSearch() = browse {
        tap("搜索")
        text("bilibili 热搜")
        data.browse.hotKeywords.forEach { text(it) }
        tap(field().boundsInRoot.center)
        assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("山海")))
        settle()
        text("山海之间")
        text("山海列车")
        assertTrue(texts("按「搜索」或捏合联想词即可查看结果").isEmpty())
        assertTrue(texts("已为你隐藏热搜，专注当前输入").isEmpty())
        capture("03_search_suggestions")
        val submit = texts("搜索").maxBy { it.boundsInRoot.left }
        tap(submit.boundsInRoot.center)
        text("「山海」相关视频")
        assertTrue(data.extra.searchSubmitted)
        assertTrue(texts("山海之间").isEmpty())
        for (label in data.browse.hotKeywords + "bilibili 热搜") assertTrue(label, texts(label).isEmpty())
        val input = field()
        assertEquals("山海", input.config[SemanticsProperties.EditableText].text)
        val box = input.commonBounds(icon("清空"))
        println("Input: ${input.boundsInRoot}, field: $box")
        assertEquals(box.center.y, input.boundsInRoot.center.y, 2f)
        assertFourColumns()
        capture("04_search_results")
    }

    @Test
    @Config(qualifiers = "zh-rCN-w1360dp-h2050dp-port-xhdpi")
    fun allSettingsGroups() {
        data.browse = data.browse.copy(user = UserProfile(42, "云海观测员", "", level = 5))
        browse {
            tap("设置")
            // Two columns at this width. Each keeps its own order and never reaches into the other.
            val left = listOf("外观与显示", "列表密度", "账号与存储", "关于哔哩空间 v${data.extra.appVersionName}")
                .map { text(it).boundsInRoot }
            val right = listOf("播放与窗口", "默认播放循环", "弹幕与字幕", "默认开启 AI / CC 字幕")
                .map { text(it).boundsInRoot }
            println("Settings: $left | $right")
            for (column in listOf(left, right)) {
                assertTrue(column.zipWithNext().all { (a, b) -> a.bottom < b.top })
                assertTrue(column.last().bottom < view.height)
            }
            assertTrue(left.maxOf { it.right } < right.minOf { it.left })
            assertFalse(data.extra.settings.alwaysShowPlayerControls)
            tap("播控栏常驻显示")
            assertTrue(data.extra.settings.alwaysShowPlayerControls)
            assertTrue(SpatialUiSession.alwaysShowPlayerControls)
            capture("05_settings", 4100)
            tap("播控栏常驻显示")
            assertFalse(SpatialUiSession.alwaysShowPlayerControls)
            assertTrue(data.browse.settingsOpen)
            browseActions.closeSettings() // Back is dispatched by both activity hosts.
            settle()
            assertTrue(texts("外观与显示").isEmpty())
            assertFourColumns()
        }
    }

    @Test fun v06BrowseFilters() {
        data.browse = data.browse.copy(
            activeTab = MainNavTab.DYNAMIC, user = UserProfile(42, "云海观测员", ""),
            dynamicUploaders = data.cards.mapIndexed { i, card ->
                DynamicUploaderChip(i + 1L, card.authorName, card.coverUrl)
            },
            dynamicItems = data.cards,
        )
        browse {
            val chip = texts(data.cards[2].authorName).minBy { it.boundsInRoot.top }
            assertTrue(chip.boundsInRoot.bottom < icon(data.cards.first().title).boundsInRoot.top)
            tap(chip.boundsInRoot.center)
            assertEquals(3L, data.browse.selectedDynamicUploaderMid)
            capture("27_dynamic_up_filter")
            tap("全部")
            assertNull(data.browse.selectedDynamicUploaderMid)
            data.browse = data.browse.copy(
                activeTab = MainNavTab.LIBRARY, librarySubTab = LibrarySubTab.FAVORITES,
                favFolders = listOf(FavoriteFolder(20, "风景", 37), FavoriteFolder(40, "旅拍技巧", 12)),
                selectedFavFolderId = 20, favItems = data.cards,
            )
            settle()
            text("37")
            tap("旅拍技巧")
            assertEquals(40L, data.browse.selectedFavoriteFolderId)
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w1360dp-h2840dp-port-xhdpi")
    fun v06Settings() {
        data.browse = data.browse.copy(settingsOpen = true)
        browse {
            tap("记忆上次播放进度（断点续播）")
            tap("播完自动连播相关推荐")
            assertFalse(data.browse.settings.resumePlaybackEnabled)
            assertFalse(data.browse.settings.autoPlayRelated)
            tap("记忆上次播放进度（断点续播）")
            tap("顶部弹幕")
            tap("底部弹幕")
            tap("彩色弹幕")
            with(data.browse.settings.danmakuSettings) {
                assertFalse(showTop || showBottom || showColor)
            }
            tap("顶部弹幕")
            fun add(word: String) {
                assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString(word)))
                settle()
                tap("添加")
            }
            add("  剧透 ")
            add("打卡")
            add("空降")
            add(" 剧透 ")
            assertEquals(listOf("剧透", "打卡", "空降"), data.browse.settings.danmakuSettings.blockKeywords)
            assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("")))
            settle()
            capture("28_settings_v06", 5680)
            tap("打卡")
            assertEquals(listOf("剧透", "空降"), data.browse.settings.danmakuSettings.blockKeywords)
            assertTrue(data.browse.settings.resumePlaybackEnabled)
            assertFalse(data.browse.settings.autoPlayRelated)
        }
    }

    @Test fun searchQueryAndSortResetScroll() {
        val results = List(32) { index -> data.cards[index % data.cards.size].copy(bvid = "search-$index") }
        data.browse = data.browse.copy(activeTab = MainNavTab.SEARCH, searchQuery = "山海", searchResults = results)
        browse {
            fun grid() = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }
            fun offset() = grid().config[SemanticsProperties.VerticalScrollAxisRange].value()
            fun scroll() {
                assertTrue(grid().config[SemanticsActions.ScrollToIndex].action!!(16))
                settle()
                assertTrue(offset() > 0f)
            }
            scroll()
            data.browse = data.browse.copy(searchQuery = "列车")
            settle()
            assertEquals(0f, offset(), 0f)
            scroll()
            tap("最多播放")
            assertEquals(0f, offset(), 0f)
        }
    }

    @Test fun webLoginFailureAllowsCleanRetry() = browse {
        tap("登录")
        val original = view.descendants.filterIsInstance<WebView>().single()
        assertFalse(original.settings.allowFileAccess)
        assertFalse(original.settings.allowContentAccess)
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, original.settings.mixedContentMode)
        fun blocked(target: String) = original.webViewClient.shouldOverrideUrlLoading(original, object : WebResourceRequest {
            override fun getUrl() = Uri.parse(target)
            override fun isForMainFrame() = true
            override fun isRedirect() = true
            override fun hasGesture() = false
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        })
        assertFalse(blocked("https://passport.bilibili.com/login"))
        assertTrue(blocked("https://passport.bilibili.com.example.org/"))
        assertTrue(blocked("http://www.bilibili.com/"))
        assertTrue(blocked("file:///test"))
        data.browse = data.browse.copy(qrLogin = data.browse.qrLogin.copy(status = QrLoginStatus.LOADING))
        settle()
        text("正在验证登录信息…")
        assertEquals(ProgressBarRangeInfo.Indeterminate, icon("加载中").config[SemanticsProperties.ProgressBarRangeInfo])
        data.browse = data.browse.copy(qrLogin = data.browse.qrLogin.copy(status = QrLoginStatus.ERROR, message = "验证失败"))
        settle()
        text("网页登录失败")
        text("验证失败")
        assertTrue(texts("正在验证登录信息…").isEmpty())
        tap("重试")
        assertEquals(QrLoginStatus.IDLE, data.browse.qrLogin.status)
        assertNotSame(original, view.descendants.filterIsInstance<WebView>().single())
        assertTrue(texts("网页登录失败").isEmpty())
    }

    @Test fun switchLoginMethods() = browse {
        tap("登录")
        text("登录哔哩哔哩")
        UiLoginMethod.entries.forEach { text(it.label) }
        assertTrue(view.descendants.any { it is WebView })
        tap(UiLoginMethod.LAN_COMPANION.label)
        text("用手机浏览器打开这个地址")
        tap(UiLoginMethod.HEADSET_QR.label)
        text("打开哔哩哔哩 App → 右上角「扫一扫」")
        assertEquals(UiLoginMethod.HEADSET_QR, data.extra.loginMethod)
        // QR generation runs on Dispatchers.Default, outside the virtual frame clock.
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (nodes.none { it.describes("登录二维码") && !it.boundsInRoot.isEmpty } && System.nanoTime() < deadline) {
            Thread.sleep(10)
            settle(32)
        }
        val qr = icon("登录二维码").boundsInRoot
        assertEquals(qr.width, qr.height, 1f)
        capture("06_login_modal") { bitmap ->
            // The blank margin next to the QR crosses a cover, its title and a grid gap.
            val x = qr.left.toInt() - 100
            val margin = (qr.top.toInt()..qr.bottom.toInt() step 8).map { bitmap.getPixel(x, it) }
            assertEquals("Cover bled through the login card", 1, margin.distinct().size)
        }
    }

    // Lowest common layout ancestor includes the container's padding, unlike the text bounds.
    private fun SemanticsNode.commonBounds(other: SemanticsNode): Rect {
        fun ancestors(node: SemanticsNode) = generateSequence(node.layoutInfo) { it.parentInfo }
        val parents = ancestors(other).toSet()
        val shared = ancestors(this).first { it in parents }
        val inner = shared.coordinates
        val outer = generateSequence(inner) { it.parentCoordinates }
            .takeWhile { it !== inner.parentLayoutCoordinates }.last()
        return outer.boundsInRoot()
    }

    private fun assertFullWindow(): Rect {
        val bounds = icon("video").boundsInRoot
        assertEquals(Rect(0f, 0f, view.width.toFloat(), view.height.toFloat()), bounds)
        return bounds
    }

    @Test fun embeddedReturnsToScrolledGrid() {
        data.browse = data.browse.copy(recommendItems = data.cards + data.cards.take(4).map {
            it.copy(bvid = "extra-${it.bvid}", title = "续集 · ${it.title}")
        })
        var refreshes = 0
        var loads = 0
        val actions = object : BiliSpaceActions by data {
            override fun refreshCurrentTab() { refreshes++ }
            override fun loadMoreCurrentTab() { loads++ }
            override fun openVideo(card: VideoCard) {
                data.browse = data.browse.copy(player = data.player.copy(inMainWindow = true))
            }
            override fun closePlayer() {
                data.browse = data.browse.copy(player = data.player.copy(isOpen = false))
            }
        }
        val frame = landscape(0, 2720, 1530).asImageBitmap()
        window({
            MainBrowseWindow(
                data.browse, actions, v2 = data.extra,
                embeddedVideoSurface = { Image(frame, contentDescription = "video", modifier = it) },
            )
        }) {
            val grid = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }
            val card = data.cards[8].title
            val initial = icon(card).boundsInRoot
            // Robolectric lacks PICO's SpaceFlingCheckerProxy. Scroll via the grid's own semantics.
            // Jump to the last row. The bottom clamp leaves a partial row at the top.
            assertTrue(grid.config[SemanticsActions.ScrollToIndex].action!!(12))
            settle(1200)
            val before = icon(card).boundsInRoot
            assertTrue(before.top < initial.top)
            assertTrue(before.top > grid.boundsInRoot.top + 12f)
            val initialLoads = loads
            val rail = text("设置")
            println("Scroll $initial -> $before")
            tap(before.center)
            assertTrue(data.browse.player.isOpen)
            val surface = assertFullWindow()
            assertFalse(rail.layoutInfo.isPlaced)
            val back = text("返回列表").commonBounds(icon("返回列表"))
            assertTrue(back.height >= 120f)
            capture("10_embedded_full_window")
            hover(MotionEvent.ACTION_HOVER_ENTER, back.center)
            val popup = tooltipWindows().single()
            val params = popup.layoutParams as WindowManager.LayoutParams
            assertTrue(params.y >= back.bottom)
            assertTrue(params.x >= 0 && params.x + popup.width <= view.width)
            capture("17_light_tooltip")
            mouse(MotionEvent.ACTION_DOWN, back.center)
            mouse(MotionEvent.ACTION_UP, back.center)
            settle()
            assertFalse("Close did not fire", data.browse.player.isOpen)
            assertTrue(rail.layoutInfo.isPlaced)
            assertEquals(grid.id, nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }.id)
            assertEquals(before, icon(card).boundsInRoot)
            assertEquals(0, refreshes)
            assertEquals(initialLoads, loads)
            println("Embedded $surface, back $back, grid top ${initial.top} -> ${before.top} -> ${icon(card).boundsInRoot.top}, refreshes=$refreshes")
            capture("11_return_to_grid")
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w1360dp-h765dp-land-xhdpi")
    fun cinemaAutoHideAndImmersion() {
        val frame = landscape(0, 2720, 1530).asImageBitmap()
        val extra = mutableStateOf(data.cinema)
        var entries = 0
        val callbacks = UiV2Callbacks(
            onEnterCinemaStage = { entries++ },
            onVideo3dModeChange = { extra.value = extra.value.copy(video3dMode = it) },
        )
        window({
            PlayerCinemaWindow(
                data.player, data, v2 = extra.value, v2Callbacks = callbacks,
                videoSurface = { Image(frame, contentDescription = "video", modifier = it) },
            )
        }) {
            val video = assertFullWindow()
            settle(2800)
            val bar = text("03:00").commonBounds(icon("暂停"))
            assertEquals(28f, video.bottom - bar.bottom, 1f)
            val raised = text(data.cinema.subtitleText).boundsInRoot
            assertTrue(raised.bottom < bar.top)
            settle(700)
            assertTrue(texts("03:00").isEmpty())
            assertTrue(nodes.none { it.describes("关闭") })
            assertFullWindow()
            val lowered = text(data.cinema.subtitleText).boundsInRoot
            assertTrue(lowered.top > raised.top)
            println("Auto $video, bar $bar, subtitle $raised -> $lowered")
            capture("08_player_hidden", 1530)
            tap(video.center)
            icon("暂停")
            icon("关闭")
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            if (dev.lethewind.bilispace.BuildConfig.FLAVOR != "compat3d") {
                tap("3D · 2D")
                settle(4100)
                text("3D 模式")
                icon("暂停")
                capture("12_player_3d", 1530)
                tap("左右 3D")
                assertEquals(UiVideo3dMode.SIDE_BY_SIDE, extra.value.video3dMode)
                tap(icon("更多功能").boundsInRoot.center)
                tap("画面与工具")
                text("3D · 左右 3D")
            } else {
                assertTrue(texts("3D · 2D").isEmpty())
            }
            tap(icon("关闭更多功能").boundsInRoot.center)
            tap(icon(if (dev.lethewind.bilispace.BuildConfig.FLAVOR == "compat3d") "调暗播放环境" else "全屏影院环境").boundsInRoot.center)
            assertEquals(1, entries)
            settle(4100)
            assertTrue(texts("03:00").isEmpty())
            val edge = Offset(video.center.x, video.bottom - 8f)
            hover(MotionEvent.ACTION_HOVER_ENTER, edge)
            icon("暂停")
            val track = Offset(bar.center.x, text("03:00").boundsInRoot.center.y)
            hover(MotionEvent.ACTION_HOVER_MOVE, track)
            icon("进度预览帧")
            hover(MotionEvent.ACTION_HOVER_MOVE, text("1.0x").boundsInRoot.center)
            settle(4100)
            icon("暂停")
            val popup = tooltipWindows().single()
            val params = popup.layoutParams as WindowManager.LayoutParams
            assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
            assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
            assertTrue(popup.width > 0 && popup.height > 0)
            assertTrue(params.y + popup.height <= text("1.0x").boundsInRoot.top)
            capture("16_player_tooltip", 1530)
            hover(MotionEvent.ACTION_HOVER_EXIT, bar.center)
            settle(4100)
            assertTrue(texts("03:00").isEmpty())
            tap(video.center)
            val down = SystemClock.uptimeMillis()
            touch(down, MotionEvent.ACTION_DOWN, track)
            touch(down, MotionEvent.ACTION_MOVE, track + Offset(150f, 0f))
            touch(down, MotionEvent.ACTION_MOVE, track + Offset(260f, 0f))
            settle(4100)
            icon("暂停")
            val preview = icon("进度预览帧").boundsInRoot
            assertTrue(text(data.cinema.subtitleText).boundsInRoot.bottom < preview.top)
            capture("18_auto_scrub", 1530)
            touch(down, MotionEvent.ACTION_UP, track + Offset(260f, 0f))
            data.seekTo(180000)
            settle(4100)
            assertTrue(texts("03:00").isEmpty())
            data.togglePlayPause()
            settle(4100)
            assertFullWindow()
            assertEquals(raised, text(data.cinema.subtitleText).boundsInRoot)
            text("03:00")
            capture("09_player_paused", 1530)
            extra.value = extra.value.copy(alwaysShowControls = true)
            data.togglePlayPause()
            settle(4100)
            val pinned = text("03:00").commonBounds(icon("暂停"))
            assertEquals(24f, pinned.top - icon("video").boundsInRoot.bottom, 1f)
        }
    }

    @Test fun uploaderSearchStaysInSpace() {
        val card = data.cards.first().copy(authorMid = 42)
        data.browse = data.browse.copy(recommendItems = listOf(card) + data.cards.drop(1))
        val searches = mutableListOf<String>()
        val callbacks = data.callbacks.copy(
            onOpenUploaderSpace = { mid, name ->
                assertEquals(42L, mid)
                val videos = data.cards.map { it.copy(authorMid = mid, authorName = name) }
                val unrelated = card.copy(authorMid = 99, bvid = "other", title = "其他作者的列车")
                data.extra = data.extra.copy(uploaderSpace = UiUploaderSpace(mid, name, videos = videos + unrelated))
            },
            onSearchUploaderSpace = { searches += it },
        )
        window({ MainBrowseWindow(data.browse, data, v2 = data.extra, v2Callbacks = callbacks) }) {
            tap(card.authorName)
            text("搜索 TA 的投稿…")
            tap(icon("搜索 TA 的投稿").boundsInRoot.center)
            assertTrue(field().config[SemanticsProperties.Focused])
            assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("列车")))
            settle()
            tap(icon("搜索 TA 的投稿").boundsInRoot.center)
            assertEquals(listOf("列车"), searches)
            assertEquals("", data.browse.searchQuery)
            icon(data.cards[1].title)
            assertTrue(nodes.none { it.describes(card.title) || it.describes("其他作者的列车") })
            capture("14_uploader_search")
            tap(icon("清空").boundsInRoot.center)
            assertEquals(listOf("列车", ""), searches)
            icon(card.title)
        }
    }

    @Test fun v06ChaptersAndResume() {
        val frame = landscape(0, 1960, 1820).asImageBitmap()
        data.player = data.player.copy(chapters = chapters, resumedFromMs = 178_000, companionOpen = true,
            danmakuList = emptyList())
        var restarted = false
        val actions = object : BiliSpaceActions by data {
            override fun restartFromBeginning() { restarted = true }
        }
        window({
            PlayerCinemaWindow(data.player, actions, v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED),
                videoSurface = { Image(frame, contentDescription = "video", modifier = it) })
        }) {
            val video = icon("video").boundsInRoot
            assertFullWindow()
            useCompanion()
            text("章节")
            val active = text(chapters[1].title)
            assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.Selected) == true &&
                it.boundsInRoot.contains(active.boundsInRoot.center) })
            usePlayer()
            val resume = text("已从 02:58 继续播放").commonBounds(text("重头看"))
            val bar = text("03:00").commonBounds(icon("暂停"))
            assertTrue(resume.right < video.center.x && resume.bottom < bar.top)
            assertTrue(text(data.cinema.subtitleText).boundsInRoot.bottom < resume.top)
            capture("25_chapters_resume") { bitmap ->
                val rail = icon("播放进度条").boundsInRoot
                for (chapter in chapters.drop(1)) {
                    val x = rail.left + 22f + (rail.width - 44f) * chapter.fromSec / 600f
                    val y = rail.center.y.toInt() - 9
                    assertTrue("Missing tick at ${chapter.fromSec}", Color.green(bitmap.getPixel(x.toInt(), y)) > 140)
                }
            }
            tap("重头看")
            assertTrue(restarted)
            useCompanion()
            tap(chapters[2].title)
            usePlayer()
            assertEquals(240_000L, data.player.positionMs)
            val track = icon("播放进度条").boundsInRoot
            val down = SystemClock.uptimeMillis()
            touch(down, MotionEvent.ACTION_DOWN, track.center - Offset(150f, 0f))
            touch(down, MotionEvent.ACTION_MOVE, track.center)
            settle(180)
            text("05:00 · 第一缕阳光")
            touch(down, MotionEvent.ACTION_UP, track.center)
        }
    }

    @Test fun v06UpNextCountdown() {
        val frame = landscape(0, 2720, 1820).asImageBitmap()
        val next = data.cards[2]
        data.player = data.player.copy(isPlaying = false, positionMs = data.player.durationMs,
            upNextVideo = next, upNextCountdownSec = 5)
        val events = mutableListOf<String>()
        val actions = object : BiliSpaceActions by data {
            override fun playUpNextNow() { events += "播放" }
            override fun cancelUpNext() { events += "取消" }
        }
        window({
            PlayerCinemaWindow(data.player, actions, v2 = data.cinema.copy(subtitleText = ""),
                videoSurface = { Image(frame, contentDescription = "video", modifier = it) })
        }) {
            val video = assertFullWindow()
            val card = icon(next.title).commonBounds(text("立即播放"))
            assertTrue(card.left > video.center.x && card.top > video.center.y)
            assertTrue(card.bottom < icon("播放进度条").boundsInRoot.top)
            text("5 秒后即将播放")
            text(next.authorName)
            text(next.title)
            capture("26_up_next_countdown")
            data.player = data.player.copy(upNextCountdownSec = 4)
            settle()
            text("4 秒后即将播放")
            tap("立即播放")
            tap("取消")
            assertEquals(listOf("播放", "取消"), events)
            data.player = data.player.copy(upNextCountdownSec = null)
            settle()
            assertTrue(texts("立即播放").isEmpty())
        }
    }

    @Test fun v06LiveClockDrivesOnlyPlaybackConsumers() {
        val live = MutableStateFlow(182_940L)
        val seeks = mutableListOf<Long>()
        val actions = object : BiliSpaceActions by data {
            override fun seekTo(positionMs: Long) { seeks += positionMs }
        }
        var surfaceCompositions = 0
        val message = data.player.danmakuList.first().copy(timeMs = 183_000L, mode = DanmakuMode.TOP, colorRgb = 0x00ff00)
        data.player = data.player.copy(isPlaying = false, danmakuList = listOf(message), chapters = chapters)
        window({
            CompositionLocalProvider(LocalPlaybackPositionMs provides live) {
                PlayerCinemaWindow(data.player, actions, v2 = data.cinema, videoSurface = {
                    SideEffect { surfaceCompositions++ }
                    Box(it.semantics { contentDescription = "video" })
                })
            }
        }) {
            val video = assertFullWindow()
            val baseline = surfaceCompositions
            text("03:02")
            repeat(4) {
                live.value += 60L
                settle(64)
                val progress = icon("播放进度条").config[SemanticsProperties.ProgressBarRangeInfo].current
                assertEquals(live.value.toFloat() / data.player.durationMs, progress, .000001f)
            }
            text("03:03")
            assertEquals(baseline, surfaceCompositions)
            // A paused, fixed green comment scheduled after the stale 03:00 snapshot.
            val bitmap = Bitmap.createBitmap(view.width, 320, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            assertTrue((168..310).any { y ->
                (960..1760).any { x ->
                    val pixel = bitmap.getPixel(x, y)
                    Color.green(pixel) > 160 && Color.red(pixel) < 60 && Color.blue(pixel) < 60
                }
            })
            bitmap.recycle()
            for (point in listOf(Offset(300f, video.center.y), Offset(2300f, video.center.y))) {
                val down = SystemClock.uptimeMillis()
                touch(down, MotionEvent.ACTION_DOWN, point)
                touch(down, MotionEvent.ACTION_UP, point)
                settle(64)
                tap(point)
            }
            val down = SystemClock.uptimeMillis()
            // Stay clear of the central play button on the paused canvas.
            val origin = video.center - Offset(0f, 240f)
            val end = origin + Offset(video.width / 4, 0f)
            touch(down, MotionEvent.ACTION_DOWN, origin)
            live.value += 600L
            touch(down, MotionEvent.ACTION_MOVE, end)
            settle(160)
            text("03:33  +30 秒 · 日出前的蓝调时刻")
            touch(down, MotionEvent.ACTION_UP, end)
            assertEquals(listOf(173_180L, 193_180L, 213_180L), seeks)
        }
    }

    @Test fun embeddedDetailsAndUploader() {
        val frame = landscape(0, 2720, 1530).asImageBitmap()
        val events = mutableListOf<String>()
        val actions = object : BiliSpaceActions by data {
            override fun toggleCompanion(tab: CompanionTab?) {
                data.player = data.player.copy(
                    companionOpen = !data.player.companionOpen || tab != null && tab != data.player.companionTab,
                    companionTab = tab ?: data.player.companionTab,
                )
            }
            override fun tripleAction() { events += "三连" }
            override fun toggleLike() { events += "点赞" }
            override fun giveCoin() { events += "投币" }
            override fun toggleWatchLater() { events += "稍后" }
            override fun toggleFollowUp() { events += "关注" }
            override fun selectPart(index: Int) { events += "P${index + 1}" }
            override fun openVideo(card: VideoCard) { events += card.bvid }
        }
        val callbacks = UiV2Callbacks(
            onOpenUploaderSpace = { mid, name -> events += "$mid $name" },
            onToggleFavorite = { events += "收藏" },
        )
        window({
            PlayerCinemaWindow(
                data.player, actions, v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED),
                v2Callbacks = callbacks, videoSurface = { Image(frame, contentDescription = "video", modifier = it) },
            )
        }) {
            val closed = assertFullWindow()
            tap("光影手记")
            tap("详情 / 评论")
            assertEquals(closed, assertFullWindow())
            useCompanion()
            text("简介")
            text("高山延时摄影")
            tap("关注")
            tap("三连")
            assertFalse("三连需要明确确认", "三连" in events)
            usePlayer()
            tap("确认三连")
            useCompanion()
            for (label in listOf("点赞", "投币", "收藏", "加入稍后再看")) {
                tap(icon(label).boundsInRoot.center)
            }
            tap("选集")
            tap("暮色")
            tap("热评")
            text("期待下一期！")
            capture("15_embedded_comments")
            tap("相关推荐")
            tap(icon(data.cards[1].title).boundsInRoot.center)
            tap(icon("关闭详情").boundsInRoot.center)
            usePlayer()
            assertEquals(closed, assertFullWindow())
            assertEquals(listOf("1 光影手记", "关注", "三连", "点赞", "投币", "收藏", "稍后", "P2", "demo1"), events)
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w1360dp-h765dp-land-xhdpi")
    fun gestureCanvasPreviewsRollbackAndCommit() {
        val frame = landscape(0, 2720, 1530).asImageBitmap()
        val seeks = mutableListOf<Long>()
        val actions = object : BiliSpaceActions by data {
            override fun seekTo(positionMs: Long) { seeks += positionMs }
        }
        window({
            PlayerCinemaWindow(data.player, actions, v2 = data.cinema,
                videoSurface = { Image(frame, contentDescription = "video", modifier = it) })
        }) {
            val video = assertFullWindow()
            val origin = video.center
            val end = origin + Offset(video.width / 4, 10f)
            fun start(point: Offset) = SystemClock.uptimeMillis().also { touch(it, MotionEvent.ACTION_DOWN, point) }
            var down = start(origin)
            touch(down, MotionEvent.ACTION_MOVE, end)
            settle(200)
            val preview = icon("进度预览帧").boundsInRoot
            assertEquals(480f, preview.width, 1f)
            assertEquals(270f, preview.height, 1f)
            assertTrue(preview.bottom < origin.y)
            text("03:30  +30 秒")
            capture("19_canvas_seek", 1530)
            assertTrue(seeks.isEmpty())
            touch(down, MotionEvent.ACTION_CANCEL, end)
            assertTrue(nodes.none { it.describes("进度预览帧") })
            // A drag starting inside the post-cancel block must never open a preview or seek.
            down = start(origin)
            touch(down, MotionEvent.ACTION_MOVE, end)
            assertTrue(nodes.none { it.describes("进度预览帧") })
            touch(down, MotionEvent.ACTION_UP, end)
            assertTrue(seeks.isEmpty())
            advanceUptime(320)
            down = start(origin)
            touch(down, MotionEvent.ACTION_MOVE, end)
            touch(down, MotionEvent.ACTION_MOVE, origin)
            touch(down, MotionEvent.ACTION_UP, origin)
            assertTrue(seeks.isEmpty())
            advanceUptime(320)
            down = start(origin)
            touch(down, MotionEvent.ACTION_MOVE, end)
            touch(down, MotionEvent.ACTION_UP, end)
            assertEquals(listOf(210_000L), seeks)

            val left = Offset(240f, origin.y)
            advanceUptime(320)
            down = start(left)
            val lower = left + Offset(0f, 321f)
            touch(down, MotionEvent.ACTION_MOVE, lower)
            settle(200)
            text("亮度  70%")
            capture("20_canvas_brightness", 1530)
            touch(down, MotionEvent.ACTION_CANCEL, lower)
            assertTrue(texts("亮度  70%").isEmpty())

            val audio = view.context.getSystemService(android.media.AudioManager::class.java)!!
            val music = android.media.AudioManager.STREAM_MUSIC
            val baseline = audio.getStreamMaxVolume(music) / 2
            audio.setStreamVolume(music, baseline, 0)
            val right = Offset(video.right - 260f, origin.y)
            val higher = right - Offset(0f, 600f)
            advanceUptime(320)
            down = start(right)
            touch(down, MotionEvent.ACTION_MOVE, higher)
            settle(220)
            assertEquals(baseline, audio.getStreamVolume(music))
            text("播放器音量  100%")
            capture("21_canvas_volume", 1530)
            touch(down, MotionEvent.ACTION_CANCEL, higher)
            assertEquals(baseline, audio.getStreamVolume(music))
            advanceUptime(320)
            down = start(right)
            touch(down, MotionEvent.ACTION_MOVE, higher)
            text("播放器音量  100%")
            touch(down, MotionEvent.ACTION_UP, higher)
            assertEquals(baseline, audio.getStreamVolume(music))
            text("播放器音量  100%")
            advanceUptime(800)
            text("播放器音量  100%")
            settle(500)
            assertTrue(texts("播放器音量  100%").isEmpty())
            assertEquals(listOf(210_000L), seeks)
        }
    }

    @Test fun gestureDoubleTapAndLikeHold() {
        val frame = landscape(0, 2720, 1820).asImageBitmap()
        val events = mutableListOf<String>()
        val actions = object : BiliSpaceActions by data {
            override fun tripleAction() { events += "三连" }
            override fun toggleLike() { events += "点赞" }
            override fun seekTo(positionMs: Long) { events += positionMs.toString() }
            override fun togglePlayPause() { events += "播停" }
        }
        window({
            PlayerCinemaWindow(data.player, actions, v2 = data.cinema,
                videoSurface = { Image(frame, contentDescription = "video", modifier = it) })
        }) {
            val video = assertFullWindow()
            fun doubleTap(point: Offset) {
                val down = SystemClock.uptimeMillis()
                touch(down, MotionEvent.ACTION_DOWN, point)
                touch(down, MotionEvent.ACTION_UP, point)
                settle(64)
                tap(point)
                icon("暂停")
            }
            doubleTap(Offset(300f, video.center.y))
            text("−10 秒")
            doubleTap(video.center)
            doubleTap(Offset(2350f, video.center.y))
            text("+10 秒")
            doubleTap(Offset(2350f, video.center.y))
            settle(140)
            text("+10 秒")
            capture("22_canvas_double_tap")
            assertEquals(listOf("170000", "播停", "190000", "190000"), events)
            tap(video.center)
            settle(180)
            assertTrue(nodes.none { it.describes("暂停") })
            tap(video.center)
            val like = icon("点赞").boundsInRoot.center
            events.clear()
            tap(like)
            val aborted = SystemClock.uptimeMillis()
            touch(aborted, MotionEvent.ACTION_DOWN, like)
            advanceUptime(370)
            touch(aborted, MotionEvent.ACTION_UP, like)
            val outside = SystemClock.uptimeMillis()
            touch(outside, MotionEvent.ACTION_DOWN, like)
            touch(outside, MotionEvent.ACTION_MOVE, like + Offset(150f, 0f))
            settle(800)
            touch(outside, MotionEvent.ACTION_UP, like)
            assertEquals(listOf("点赞"), events)
            val held = SystemClock.uptimeMillis()
            touch(held, MotionEvent.ACTION_DOWN, like)
            advanceUptime(420)
            icon("一键三连进度")
            capture("23_like_hold")
            settle(800)
            assertEquals(listOf("点赞"), events)
            touch(held, MotionEvent.ACTION_UP, like)
            tap("取消")
            assertEquals(listOf("点赞"), events)
            val again = SystemClock.uptimeMillis()
            touch(again, MotionEvent.ACTION_DOWN, like)
            advanceUptime(800)
            touch(again, MotionEvent.ACTION_UP, like)
            tap("确认三连")
            assertEquals(listOf("点赞", "三连"), events)
            assertTrue(nodes.none { it.describes("一键三连进度") })
            val stale = SystemClock.uptimeMillis()
            touch(stale, MotionEvent.ACTION_DOWN, like)
            advanceUptime(800)
            touch(stale, MotionEvent.ACTION_UP, like)
            text("确认三连")
            data.player = data.player.copy(gestureSession = data.player.gestureSession + 1)
            settle()
            assertTrue(texts("确认三连").isEmpty())
            assertEquals(listOf("点赞", "三连"), events)
        }
    }

    @Test fun gestureSessionAndControlIsolation() {
        val frame = landscape(0, 2720, 1820).asImageBitmap()
        val events = mutableListOf<String>()
        val actions = object : BiliSpaceActions by data {
            override fun tripleAction() { events += "三连" }
            override fun toggleLike() { events += "点赞" }
            override fun seekTo(positionMs: Long) { events += "跳转" }
            override fun togglePlayPause() { events += "播停" }
        }
        window({
            PlayerCinemaWindow(data.player, actions, v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED),
                videoSurface = { Image(frame, contentDescription = "video", modifier = it) })
        }) {
            val origin = assertFullWindow().center
            val end = origin + Offset(480f, 0f)
            fun start(point: Offset) = SystemClock.uptimeMillis().also { touch(it, MotionEvent.ACTION_DOWN, point) }
            var down = start(origin)
            touch(down, MotionEvent.ACTION_MOVE, end)
            icon("进度预览帧")
            data.player = data.player.copy(currentPartIndex = 1)
            settle(100)
            touch(down, MotionEvent.ACTION_UP, end)
            assertTrue(nodes.none { it.describes("进度预览帧") })
            val like = icon("点赞").boundsInRoot.center
            down = start(like)
            advanceUptime(300)
            data.player = data.player.copy(gestureSession = 2L)
            settle(800)
            touch(down, MotionEvent.ACTION_UP, like)
            assertTrue(nodes.none { it.describes("一键三连进度") })
            tap("1.0x")
            down = start(origin)
            touch(down, MotionEvent.ACTION_MOVE, end)
            touch(down, MotionEvent.ACTION_UP, end)
            settle()
            assertTrue(nodes.none { it.describes("进度预览帧") })
            data.player = data.player.copy(companionOpen = true)
            settle()
            useCompanion()
            tap("热评")
            val comment = text("期待下一期！").boundsInRoot.center
            val reports = android.view.SpaceFlingCheckerProxy.reports
            down = start(comment)
            val across = comment - Offset(800f, 160f)
            touch(down, MotionEvent.ACTION_MOVE, across)
            touch(down, MotionEvent.ACTION_UP, across)
            settle()
            if (dev.lethewind.bilispace.BuildConfig.FLAVOR == "spatial") {
                assertTrue(android.view.SpaceFlingCheckerProxy.reports > reports)
            } else {
                assertEquals("AndroidX scrolls without the PICO OS bridge", reports, android.view.SpaceFlingCheckerProxy.reports)
            }
            assertTrue(events.toString(), events.isEmpty())
        }
    }

    @Test fun gestureStageSizingPanel() {
        val wake = mutableIntStateOf(0)
        val scale = CinemaScaleGesture { SystemClock.uptimeMillis() }
        val saved = mutableListOf<Float>()
        val actions = object : BiliSpaceActions by data {
            override fun setCinemaScreenScale(scale: Float) {
                saved += scale
                data.player = data.player.copy(cinemaScreenScale = scale)
            }
        }
        window({
            BiliSpatialTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CinemaControls(data.player, false, actions, wake, scale)
                }
            }
        }) {
            tap("影院设置")
            tap("调整幕布")
            scale.begin(1f)
            scale.adjust(1.32f)
            settle(160)
            text("双手捏合幕布 · 132%")
            assertTrue(saved.isEmpty())
            scale.finish(actions::setCinemaScreenScale)
            settle(160)
            text("已保存 · 140%")
            text("完成调整")
            text("退出影院")
            capture("24_stage_scale")
            advanceUptime(1400)
            assertTrue(texts("已保存 · 140%").isEmpty())
            tap("完成调整")
            tap("影院设置")
            tap("巨幕")
            assertEquals(listOf(1.4f, 1.2f), saved)
        }
    }

    @Test fun gestureHoverOnFlatHost() {
        window({
            val guarded = Modifier.biliSpatialHover(enabled = true)
            assertSame(Modifier, guarded)
            Box(Modifier.fillMaxSize().then(guarded))
        }) {
            hover(MotionEvent.ACTION_HOVER_ENTER, Offset(100f, 100f))
            hover(MotionEvent.ACTION_HOVER_EXIT, Offset(100f, 100f))
        }
    }

    @Test fun cinemaControlsBelowVideo() {
        val frame = landscape(0, 2720, 1530).asImageBitmap()
        window({
            PlayerCinemaWindow(
                data.player, data, v2 = data.cinema.copy(alwaysShowControls = true),
                videoSurface = { Image(frame, contentDescription = "video", modifier = it) },
            )
        }) {
            settle(4200)
            val surface = icon("video")
            val cue = text(data.cinema.subtitleText)
            val video = surface.commonBounds(cue)
            assertEquals("Video must fill the canvas edge to edge", video, surface.boundsInRoot)
            val pause = icon("暂停")
            val current = text("03:00")
            val bar = current.commonBounds(pause)
            val subtitle = cue.boundsInRoot
            println("Video: $video, bar: $bar, subtitle: $subtitle")
            assertTrue("Control bar $bar overlaps video $video", bar.top >= video.bottom)
            assertEquals(24f, bar.top - video.bottom, 1f)
            assertTrue(bar.bottom <= view.height)
            assertEquals(video.center.x, bar.center.x, 1f)
            assertEquals(video.width * 9 / 16, video.height, 1f)
            assertTrue(subtitle.bottom <= video.bottom && subtitle.top > video.center.y)
            capture("07_player_cinema")
            val midpoint = Offset(bar.center.x, current.boundsInRoot.center.y)
            tap(pause.boundsInRoot.center)
            assertFalse(data.player.isPlaying)
            tap(midpoint)
            assertEquals(300000.0, data.player.positionMs.toDouble(), 500.0)
            text(formatPlaybackTime(data.player.positionMs))

            // Drag across the midpoint into the second sprite. The preview and the
            // current-time label both show the target until the finger lifts.
            val start = SystemClock.uptimeMillis()
            val target = midpoint + Offset(icon("播放进度条").boundsInRoot.width * .16f, 0f)
            touch(start, MotionEvent.ACTION_DOWN, midpoint)
            touch(start, MotionEvent.ACTION_MOVE, midpoint + Offset(100f, 0f))
            touch(start, MotionEvent.ACTION_MOVE, target)
            settle()
            val preview = nodes.mapNotNull { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text
            }.first { it.startsWith("06:") }
            println("Drag preview and seek target: $preview")
            assertEquals(2, texts(preview).size)
            val frameBounds = icon("进度预览帧").boundsInRoot
            assertEquals(480f, frameBounds.width, 1f)
            assertEquals(270f, frameBounds.height, 1f)
            assertTrue(frameBounds.bottom < bar.top)
            assertTrue(text(data.cinema.subtitleText).boundsInRoot.bottom < frameBounds.top)
            capture("13_scrub_preview")
            touch(start, MotionEvent.ACTION_UP, target)
            settle()
            assertEquals(preview, formatPlaybackTime(data.player.positionMs))
            assertEquals(1, texts(preview).size)
            val progress = icon("播放进度条").config
            assertEquals(0f..1f, progress[SemanticsProperties.ProgressBarRangeInfo].range)
            assertTrue(progress[SemanticsActions.SetProgress].action!!(.25f))
            settle()
            assertEquals(150_000L, data.player.positionMs)
            data.player = data.player.copy(toastMessage = "进度已更新")
            settle()
            assertEquals(LiveRegionMode.Polite, text("进度已更新").config[SemanticsProperties.LiveRegion])
        }
    }
}
