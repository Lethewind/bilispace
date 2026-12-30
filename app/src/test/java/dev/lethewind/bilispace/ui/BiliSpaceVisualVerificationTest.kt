package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.Image
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.state.BiliSettingsStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1360dp-h910dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BiliSpaceVisualVerificationTest : VisualWindowTest() {
    private val frame by lazy { landscape(0, 2720, 1820).asImageBitmap() }
    private var extra by mutableStateOf(data.cinema)
    private fun player(actions: BiliSpaceActions, verify: () -> Unit) = window({
        PlayerCinemaWindow(data.player, actions, v2 = extra, appSettings = data.browse.settings,
            videoSurface = { Image(frame, "video", it, contentScale = ContentScale.Crop) })
    }, verify)

    private fun type(value: String) {
        assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString(value)))
        settle()
    }

    // Mutually exclusive views are captured before and after the actual click, at native density.
    private fun snapshot(): Bitmap {
        val bitmap = Bitmap.createBitmap(targetView.width, targetView.height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xff566478.toInt())
        val canvas = Canvas(bitmap)
        targetView.draw(canvas)
        return bitmap
    }

    private fun pair(name: String, first: Bitmap, second: Bitmap, vertical: Boolean = false) {
        assertEquals(first.width, second.width)
        assertEquals(first.height, second.height)
        val x = if (vertical) 0 else first.width + 24
        val y = if (vertical) first.height + 24 else 0
        val bitmap = Bitmap.createBitmap(first.width + x, first.height + y, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xff303743.toInt())
        canvas.drawBitmap(first, 0f, 0f, null)
        canvas.drawBitmap(second, x.toFloat(), y.toFloat(), null)
        val output = File(System.getProperty("bilispace.visualDir", "build/visual-checks"), "$name.png")
        output.parentFile?.mkdirs()
        output.outputStream().buffered().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        first.recycle()
        second.recycle()
        bitmap.recycle()
    }

    private fun settingsWindow(verify: () -> Unit) {
        val context = RuntimeEnvironment.getApplication()
        val store = BiliSettingsStore(context)
        val actions = object : BiliSpaceActions by data {
            override fun updateSettings(transform: (AppSettings) -> AppSettings) {
                store.save(transform(data.browse.settings))
                data.browse = data.browse.copy(settings = store.load())
            }
        }
        data.browse = data.browse.copy(settingsOpen = true)
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra) }, verify)
    }

    @Test @Config(qualifiers = "zh-rCN-w1360dp-h1800dp-port-xhdpi")
    fun highEnergyPreferenceRoundTrip() {
        val context = RuntimeEnvironment.getApplication()
        settingsWindow {
            for (mode in listOf(PlaybackLoopMode.SINGLE_LOOP, PlaybackLoopMode.PAUSE_AFTER, PlaybackLoopMode.AUTO_NEXT)) {
                tap(mode.label)
                assertEquals(mode, BiliSettingsStore(context).load().playbackLoopMode)
            }
            tap("高能进度条")
            assertFalse(BiliSettingsStore(context).load().highEnergyBarEnabled)
            tap("高能进度条")
            assertTrue(BiliSettingsStore(context).load().highEnergyBarEnabled)
        }
    }

    @Test fun waveChaptersSponsorAndPreview() {
        val curve = listOf(1,2,4,3,2,3,8,10,5,4,3,2,2,4,6,3,2,4,7,6,8,10,7,5,3,2,2,4,3,6,9,5,4,2,1,2,4,3,2,1)
            .map { it / 10f }
        data.player = data.player.copy(highEnergyCurve = curve.take(3), chapters = chapters, danmakuList = emptyList())
        extra = extra.copy(appearanceMode = UiAppearanceMode.LIGHT, alwaysShowControls = true, sponsorSegmentActive = true)
        player(data) {
            fun hasWave() = icon("播放进度条").config.getOrNull(SemanticsProperties.StateDescription) == "高能波形"
            assertFalse(hasWave())
            data.player = data.player.copy(highEnergyCurve = curve)
            data.browse = data.browse.copy(settings = AppSettings(highEnergyBarEnabled = false))
            settle()
            assertFalse(hasWave())
            data.browse = data.browse.copy(settings = AppSettings(highEnergyBarEnabled = true))
            settle()
            assertTrue(hasWave())
            val rail = icon("播放进度条").boundsInRoot
            val down = SystemClock.uptimeMillis()
            touch(down, MotionEvent.ACTION_DOWN, rail.center - Offset(150f, 0f))
            touch(down, MotionEvent.ACTION_MOVE, rail.center)
            settle()
            val preview = icon("进度预览帧").boundsInRoot
            val time = text("05:00 · 第一缕阳光").boundsInRoot
            assertTrue(preview.bottom < time.top && time.bottom < rail.top)
            assertTrue(text("跳过恰饭片段").boundsInRoot.bottom < preview.top)
            assertTrue(text(data.cinema.subtitleText).boundsInRoot.bottom < preview.top)
            capture("29_high_energy_bar") { image ->
                val y = rail.top.toInt() + 30
                val peak = (rail.left + 22 + (rail.width - 44) * 7 / curve.lastIndex).toInt()
                val pixel = image.getPixel(peak, y)
                assertTrue(Color.red(pixel) - Color.green(pixel) > 25)
                for (chapter in chapters.drop(1)) {
                    val x = rail.left + 22 + (rail.width - 44) * chapter.fromSec / 600
                    assertTrue(Color.green(image.getPixel(x.toInt(), rail.top.toInt() + 61)) < 130)
                }
            }
            touch(down, MotionEvent.ACTION_UP, rail.center)
            assertEquals(300000L, data.player.positionMs)
            extra = extra.copy(appearanceMode = UiAppearanceMode.DARK)
            settle()
            capture("29_high_energy_bar_dark")
        }
    }

    @Test fun composerAndSelfHighlight() {
        val sent = mutableListOf<Triple<String, DanmakuMode, Int>>()
        val actions = object : BiliSpaceActions by data {
            override fun sendDanmaku(message: String, mode: DanmakuMode, colorRgb: Int) {
                sent += Triple(message, mode, colorRgb)
                data.player = data.player.copy(danmakuSending = true)
            }
        }
        val self = DanmakuItem(99, 180000, DanmakuMode.TOP, 25, 0xffffff, "这束光刚好落在山脊上！", isSelf = true)
        data.player = data.player.copy(danmakuList = listOf(self), playbackSpeed = .5f)
        player(actions) {
            tap(icon("更多功能").boundsInRoot.center)
            val entry = text("发弹幕").boundsInRoot.center
            hover(MotionEvent.ACTION_HOVER_ENTER, entry)
            assertEquals(180L, SpatialTooltipDefaults.DelayMillis)
            assertTrue(tooltipWindows().isNotEmpty())
            hover(MotionEvent.ACTION_HOVER_EXIT, entry)
            tap("发弹幕")
            type("  想和你一起看日出  ")
            tap("顶部")
            tap(icon("粉色弹幕").boundsInRoot.center)
            assertTrue(text("发送").boundsInRoot.bottom < icon("播放进度条").boundsInRoot.top)
            capture("30_danmaku_composer_and_self") { bitmap ->
                var border = 0
                for (y in 170..240) for (x in 1010..1710) {
                    val pixel = bitmap.getPixel(x, y)
                    if (Color.red(pixel) > 200 && Color.red(pixel) - Color.green(pixel) > 16 &&
                        Color.blue(pixel) > Color.green(pixel)) border++
                }
                assertTrue("Self frame missing: $border", border > 300)
            }
            tap("底部")
            assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.Selected) == true &&
                it.boundsInRoot.contains(text("底部").boundsInRoot.center) })
            tap("顶部")
            listOf("白", "金", "青", "绿", "紫", "粉").forEach { name ->
                tap(icon("${name}色弹幕").boundsInRoot.center)
                assertTrue(icon("${name}色弹幕").config[SemanticsProperties.Selected])
            }
            settle(3800)
            icon("暂停")
            tap("发送")
            assertEquals(listOf(Triple("想和你一起看日出", DanmakuMode.TOP, 0xFB7299)), sent)
            assertTrue(texts("滚动").isEmpty())
            tap(icon("更多功能").boundsInRoot.center)
            icon("正在发送弹幕")
            data.player = data.player.copy(danmakuSending = false, danmakuSent = 1)
            settle()
            tap("发弹幕")
            assertEquals("", field().config[SemanticsProperties.EditableText].text)
            tap("发送")
            assertEquals(1, sent.size)
            type("再看一次")
            val send = text("发送").boundsInRoot.center
            val down = SystemClock.uptimeMillis()
            touch(down, MotionEvent.ACTION_DOWN, send)
            touch(down, MotionEvent.ACTION_UP, send)
            assertEquals(Triple("再看一次", DanmakuMode.SCROLL, 0xFFFFFF), sent.last())
            // The auto-hide coroutine runs on Android uptime, not the Compose frame clock.
            advanceUptime(2000)
            icon("暂停")
            advanceUptime(2100)
            settle(300)
            assertTrue(texts("03:00").isEmpty())
        }
    }

    @Test fun commentsSortThreadAndSending() {
        val now = System.currentTimeMillis() / 1000
        val reply = CommentItem(42, "慢车旅行社", "", 4, "在东侧的观景台，记得带件外套。", 8, now - 60)
        val root = CommentItem(21, "云海观测员", "", 5, "日出这一段是在哪里拍的？", 128, now - 900,
            subReplyCount = 12, topReplies = listOf(reply), isPinned = true, isUpLiked = true)
        val likes = mutableListOf<Long>()
        val posts = mutableListOf<Pair<String, Long?>>()
        val loads = mutableListOf<String>()
        val actions = object : BiliSpaceActions by data {
            override fun setCommentSortMode(mode: CommentSortMode) {
                data.player = data.player.copy(commentSortMode = mode)
            }
            override fun toggleCommentLike(rpid: Long) {
                likes += rpid
                fun update(row: CommentItem) = if (row.rpid == rpid) row.copy(isLiked = !row.isLiked) else row
                val thread = data.player.activeCommentThread
                data.player = data.player.copy(comments = data.player.comments.map(::update),
                    activeCommentThread = thread?.copy(replies = thread.replies.map(::update)))
            }
            override fun loadMoreComments() {
                loads += "评论"
                data.player = data.player.copy(commentsLoadingMore = true)
            }
            override fun openCommentThread(comment: CommentItem) {
                data.player = data.player.copy(activeCommentThread = CommentThreadState(comment, listOf(reply), hasMore = true))
            }
            override fun closeCommentThread() { data.player = data.player.copy(activeCommentThread = null) }
            override fun loadMoreCommentReplies() {
                loads += "回复"
                data.player = data.player.copy(activeCommentThread = data.player.activeCommentThread!!.copy(loading = true))
            }
            override fun postComment(message: String, rootRpid: Long?) {
                posts += message to rootRpid
                data.player = data.player.copy(commentSending = true)
            }
        }
        data.player = data.player.copy(companionOpen = true, comments = listOf(root), commentsHasMore = true)
        extra = extra.copy(hostMode = UiPlayerHostMode.EMBEDDED)
        player(actions) {
            useCompanion()
            tap("热评")
            tap("最新")
            assertEquals(CommentSortMode.LATEST, data.player.commentSortMode)
            tap("热门")
            assertEquals(CommentSortMode.HOT, data.player.commentSortMode)
            tap("128")
            assertEquals(listOf(21L), likes)
            icon("取消评论点赞")
            val main = snapshot()
            assertTrue(text("加载更多评论").boundsInRoot.bottom < field().boundsInRoot.top)
            tap("加载更多评论")
            icon("正在加载更多")
            data.player = data.player.copy(commentsLoadingMore = false)
            settle()
            type("  好喜欢这片云海！ ")
            tap("发送")
            assertEquals("Kept until the server accepts it", "  好喜欢这片云海！ ", field().config[SemanticsProperties.EditableText].text)
            icon("发送中")
            type("等待发送")
            tap(icon("发送中").boundsInRoot.center)
            assertEquals(1, posts.size)
            data.player = data.player.copy(commentSending = false, commentsSent = 1)
            settle()
            assertEquals("Typed meanwhile", "等待发送", field().config[SemanticsProperties.EditableText].text)
            tap("共 12 条回复")
            assertEquals(root.rpid, data.player.activeCommentThread?.root?.rpid)
            text("回复 @云海观测员…")
            text(reply.message)
            tap("8")
            assertEquals(listOf(21L, 42L), likes)
            extra = extra.copy(appearanceMode = UiAppearanceMode.LIGHT)
            settle()
            assertTrue(text("加载更多回复").boundsInRoot.bottom < field().boundsInRoot.top)
            pair("31_comments_thread_and_sort", main, snapshot())
            tap("加载更多回复")
            icon("正在加载更多")
            assertEquals(listOf("评论", "回复"), loads)
            type("谢谢指路！")
            tap("发送")
            assertEquals(listOf("好喜欢这片云海！" to null, "谢谢指路！" to 21L), posts)
            tap("返回热评 · 12 条回复")
            assertNull(data.player.activeCommentThread)
            assertEquals("The hot comment draft is still there", "等待发送", field().config[SemanticsProperties.EditableText].text)
        }
    }

    @Test fun searchHistoryAndFavorites() {
        val history = listOf("山海", "极光摄影", "航拍中国", "海岸线列车", "露营装备", "日出延时")
        val folders = listOf(FavoriteFolderOption(1, "默认收藏夹", 86, true),
            FavoriteFolderOption(2, "旅行灵感", 32), FavoriteFolderOption(3, "摄影课堂", 15, true))
        var saved: Set<Long>? = null
        var cinema by mutableStateOf(false)
        val actions = object : BiliSpaceActions by data {
            override fun clearSearchHistory() { data.browse = data.browse.copy(searchHistory = emptyList()) }
            override fun removeSearchHistory(keyword: String) {
                data.browse = data.browse.copy(searchHistory = data.browse.searchHistory - keyword)
            }
            override fun openFavoritePicker() {
                data.player = data.player.copy(favoritePickerVisible = true, favoritePickerLoading = true)
            }
            override fun dismissFavoritePicker() { data.player = data.player.copy(favoritePickerVisible = false) }
            override fun saveFavoriteSelection(selectedFolderIds: Set<Long>) {
                saved = selectedFolderIds
                dismissFavoritePicker()
            }
        }
        data.browse = data.browse.copy(activeTab = MainNavTab.SEARCH, searchHistory = history)
        data.player = data.player.copy(companionOpen = true, danmakuList = emptyList())
        window({
            if (!cinema) MainBrowseWindow(data.browse, actions, v2 = data.extra)
            else PlayerCinemaWindow(data.player, actions, v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED),
                videoSurface = { Image(frame, "video", it, contentScale = ContentScale.Crop) })
        }) {
            assertTrue(text("最近搜索").boundsInRoot.bottom < text("山海").boundsInRoot.top)
            assertTrue(text(history.last()).boundsInRoot.bottom < text("bilibili 热搜").boundsInRoot.top)
            val search = snapshot()
            tap(icon("删除搜索记录 极光摄影").boundsInRoot.center)
            assertEquals(history - "极光摄影", data.browse.searchHistory)
            assertFalse(data.extra.searchSubmitted)
            type("山海")
            assertTrue(texts("最近搜索").isEmpty())
            text("山海之间")
            type("")
            tap("清空")
            assertTrue(data.browse.searchHistory.isEmpty())
            data.browse = data.browse.copy(searchHistory = history)
            settle()
            tap("山海")
            assertEquals("山海", data.browse.searchQuery)
            assertTrue(data.extra.searchSubmitted && texts("最近搜索").isEmpty())
            text("「山海」相关视频")
            cinema = true
            settle()
            fun open() {
                useCompanion()
                tap("收藏夹")
                usePlayer()
                text("选择收藏夹")
                icon("正在加载收藏夹")
                assertTrue(texts(data.cinema.subtitleText).isEmpty())
                assertTrue(texts("旅行灵感").isEmpty())
                data.player = data.player.copy(favoritePickerLoading = false, favoritePickerFolders = folders)
                settle()
            }
            open()
            tap("默认收藏夹")
            tap("取消")
            assertFalse(data.player.favoritePickerVisible)
            assertNull(saved)
            open()
            text("已选 2")
            tap("默认收藏夹")
            tap("旅行灵感")
            pair("32_search_history_and_fav_picker", search, snapshot(), vertical = true)
            tap("保存收藏")
            assertEquals(setOf(2L, 3L), saved)
            assertFalse(data.player.favoritePickerVisible)
        }
    }

    @Test fun v08SeasonAndParts() {
        val original = data.player.detail!!
        val titles = listOf("序章 · 初见群山", "凌晨五点，云海漫过整座山谷", "沿着海岸线一路向北", "山谷里的星空", "尾声 · 风的方向")
        val episodes = titles.mapIndexed { i, title ->
            VideoSeasonEpisode(if (i == 1) original.bvid else "season$i", 101L + i, 201L + i,
                title, data.cards[i].coverUrl, 555 + 45 * i)
        }
        val detail = original.copy(parts = original.parts.take(1), season = VideoSeason(12, "山海之间", episodes))
        data.player = data.player.copy(detail = detail, isPlaying = false, companionOpen = true, companionTab = CompanionTab.PARTS,
            danmakuList = emptyList())
        extra = extra.copy(hostMode = UiPlayerHostMode.EMBEDDED)
        val opened = mutableListOf<VideoCard>()
        val actions = object : BiliSpaceActions by data {
            override fun openVideo(card: VideoCard) { opened += card }
            override fun toggleWatchLater() {
                data.player = data.player.copy(isInWatchLater = !data.player.isInWatchLater)
            }
        }
        player(actions) {
            useCompanion()
            tap("选集")
            text("第 2 / 5 集")
            assertTrue(texts("P1").isEmpty())
            val current = text(titles[1]).boundsInRoot
            assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.Selected) == true &&
                it.boundsInRoot.contains(current.center) && it.boundsInRoot.contains(text("播放中").boundsInRoot.center) })
            capture("33_ugc_season_episodes")
            tap(titles[1])
            assertTrue(opened.isEmpty())
            tap(titles[2])
            assertEquals(listOf(VideoCard("season2", 103, 203, titles[2], data.cards[2].coverUrl, detail.authorName,
                detail.authorFaceUrl, detail.authorMid, 645)), opened)
            tap(icon("加入稍后再看").boundsInRoot.center)
            assertTrue(data.player.isInWatchLater)
            usePlayer()
            val video = icon("video").boundsInRoot
            tap(icon("更多功能").boundsInRoot.center)
            tap(nodes.single { it.describes("移出稍后再看") && it.boundsInRoot.right <= video.right }.boundsInRoot.center)
            assertFalse(data.player.isInWatchLater)
            data.player = data.player.copy(detail = detail.copy(parts = original.parts))
            settle()
            useCompanion()
            assertTrue(text("暮色").boundsInRoot.bottom < text("合集 · 山海之间").boundsInRoot.top)
        }
    }

    private fun assertHoverHint(point: Offset) {
        hover(MotionEvent.ACTION_HOVER_ENTER, point)
        assertEquals(180L, SpatialTooltipDefaults.DelayMillis)
        assertEquals(1, tooltipWindows().size)
        hover(MotionEvent.ACTION_HOVER_EXIT, point)
    }

    @Test fun v08SleepTimerAndLoop() {
        val chosen = mutableListOf<SleepTimerOption>()
        val actions = object : BiliSpaceActions by data {
            override fun cyclePlaybackLoopMode() {
                val modes = PlaybackLoopMode.entries
                data.player = data.player.copy(playbackLoopMode = modes[(data.player.playbackLoopMode.ordinal + 1) % modes.size])
            }
            override fun setSleepTimer(option: SleepTimerOption) {
                chosen += option
                data.player = data.player.copy(sleepTimerOption = option, sleepTimerRemainingSec = option.minutes * 60)
            }
        }
        data.player = data.player.copy(danmakuList = emptyList())
        player(actions) {
            val rail = icon("播放进度条").boundsInRoot
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            assertHoverHint(text("连播").boundsInRoot.center)
            assertHoverHint(text("定时").boundsInRoot.center)
            tap("连播")
            text("单集循环")
            tap("常用")
            tap("发弹幕")
            text("发送")
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            tap("定时")
            assertTrue(texts("发送").isEmpty())
            tap("15 分钟")
            assertTrue(texts("睡前定时关闭").isEmpty())
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            tap("15:00")
            data.player = data.player.copy(sleepTimerRemainingSec = 899)
            settle()
            assertEquals(rail, icon("播放进度条").boundsInRoot)
            val options = SleepTimerOption.entries.map { text(it.label).boundsInRoot }
            assertTrue(options.zipWithNext().all { (a, b) -> a.right < b.left })
            assertTrue(options.all { it.bottom < rail.top })
            assertTrue(text(extra.subtitleText).boundsInRoot.bottom < text("睡前定时关闭").boundsInRoot.top)
            assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.Selected) == true &&
                it.boundsInRoot.contains(text("15 分钟").boundsInRoot.center) })
            capture("34_sleep_timer_and_loop")
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            text("14:59")
            tap("常用")
            tap(icon("弹幕设置").boundsInRoot.center)
            text("不透明度")
            assertTrue(texts("睡前定时关闭").isEmpty())
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            tap("14:59")
            assertTrue(texts("不透明度").isEmpty())
            tap("播完本集")
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            tap("本集后停")
            tap("关闭")
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            text("定时")
            assertEquals(listOf(SleepTimerOption.MIN_15, SleepTimerOption.END_OF_VIDEO, SleepTimerOption.OFF), chosen)
            tap("单集循环")
            tap("播完暂停")
            text("连播")
        }
    }

    @Test fun v08FollowingGrid() {
        val creators = data.cards.mapIndexed { i, card ->
            FollowedUploader(100L + i, card.authorName, card.coverUrl, card.title,
                if (i == 0) "旅行摄影师 · 记录山川与四季" else "")
        }
        data.browse = data.browse.copy(activeTab = MainNavTab.LIBRARY, user = UserProfile(42, "云海观测员", ""),
            librarySubTab = LibrarySubTab.FOLLOWINGS, followingUploaders = creators)
        var space: Pair<Long, String>? = null
        var pages = 0
        val actions = object : BiliSpaceActions by data {
            override fun openUpSpace(mid: Long, name: String) { space = mid to name }
            override fun loadMoreCurrentTab() { pages++ }
        }
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra) }) {
            val first = creators.take(3).map { text(it.name).boundsInRoot }
            assertTrue(first.zipWithNext().all { (a, b) -> a.top == b.top && a.right < b.left })
            text(creators.first().officialVerifyDesc)
            text(creators.last().name)
            capture("35_library_followings")
            data.extra = data.extra.copy(settings = data.extra.settings.copy(appearanceMode = UiAppearanceMode.DARK))
            settle()
            capture("35_library_followings_dark")
            tap(creators[1].name)
            assertEquals(101L to creators[1].name, space)
            val many = List(36) { creators[it % creators.size].copy(mid = 300L + it) }
            data.browse = data.browse.copy(followingUploaders = many)
            settle()
            val before = pages
            val grid = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }
            assertTrue(grid.config[SemanticsActions.ScrollToIndex].action!!(many.lastIndex))
            settle()
            assertEquals(before + 1, pages)
            data.browse = data.browse.copy(followingUploaders = emptyList())
            settle()
            text("还没有关注的 UP 主")
        }
    }

    @Test fun v08WatchLaterAndHistory() {
        val videos = data.cards.take(8).mapIndexed { i, card ->
            card.copy(aid = 701L + i, authorMid = 301L + i, progressSec = if (i % 3 == 0) -1 else 50 * i)
        }
        data.browse = data.browse.copy(activeTab = MainNavTab.LIBRARY, user = UserProfile(42, "云海观测员", ""),
            librarySubTab = LibrarySubTab.WATCH_LATER, watchLaterItems = videos, historyItems = videos)
        val events = mutableListOf<String>()
        val actions = object : BiliSpaceActions by data {
            override fun selectLibrarySubTab(tab: LibrarySubTab) { data.browse = data.browse.copy(librarySubTab = tab) }
            override fun clearWatchedFromWatchLater() { events += "clear" }
            override fun openWatchLaterVideo(card: VideoCard) { events += "queue ${card.bvid}" }
            override fun removeFromWatchLater(aid: Long, bvid: String) { events += "later $aid $bvid" }
            override fun removeHistoryItem(aid: Long, bvid: String) { events += "history $aid $bvid" }
            override fun openVideo(card: VideoCard) { events += "open ${card.bvid}" }
        }
        val callbacks = UiV2Callbacks(onOpenUploaderSpace = { mid, _ -> events += "up $mid" })
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = callbacks) }) {
            assertTrue(text("清理已看完").boundsInRoot.bottom < icon(videos.first().title).boundsInRoot.top)
            assertTrue(text(videos.first().authorName).boundsInRoot.right < icon("移出稍后再看").boundsInRoot.left)
            capture("36_watch_later_manage")
            tap(videos[2].title)
            assertEquals(listOf("queue demo2"), events)
            events.clear()
            tap("清理已看完")
            assertHoverHint(icon("移出稍后再看").boundsInRoot.center)
            tap(icon("移出稍后再看").boundsInRoot.center)
            data.browse = data.browse.copy(watchLaterItems = emptyList())
            settle()
            assertTrue(texts("清理已看完").isEmpty())
            tap("历史记录")
            assertTrue(texts("清理已看完").isEmpty())
            assertHoverHint(icon("删除记录").boundsInRoot.center)
            tap(icon("删除记录").boundsInRoot.center)
            assertEquals(listOf("clear", "later 701 demo0", "history 701 demo0"), events)
            tap(videos.first().authorName)
            tap(videos[1].title)
            assertEquals(listOf("up 301", "open demo1"), events.takeLast(2))
        }
    }

    @Test fun v09StatsAndAspect() {
        val actions = object : BiliSpaceActions by data {
            override fun cycleVideoAspectMode() {
                val modes = VideoAspectMode.entries
                data.player = data.player.copy(videoAspectMode = modes[(data.player.videoAspectMode.ordinal + 1) % modes.size])
            }
            override fun toggleStatsOverlay() {
                data.player = data.player.copy(statsOverlayVisible = !data.player.statsOverlayVisible)
            }
        }
        data.player = data.player.copy(
            danmakuList = emptyList(),
            selectedQn = 120,
            playbackStats = PlaybackStats("3840×2160", "60", "HEVC", "18.6", "AAC · 48 kHz · 2.0", "DASH", 18),
        )
        player(actions) {
            val track = icon("播放进度条").boundsInRoot
            tap(icon("更多功能").boundsInRoot.center)
            tap("画面与工具")
            assertHoverHint(text("适应").boundsInRoot.center)
            assertHoverHint(text("统计").boundsInRoot.center)
            tap("适应")
            tap("满屏")
            tap("16:9")
            tap("统计")
            assertEquals(VideoAspectMode.RATIO_21_9, data.player.videoAspectMode)
            assertEquals(2, texts("21:9").size)
            for (label in listOf("21:9", "统计")) {
                val chip = texts(label).maxBy { it.boundsInRoot.top }
                assertTrue(nodes.any { it.config.getOrNull(SemanticsProperties.Selected) == true &&
                    it.boundsInRoot.contains(chip.boundsInRoot.center) })
            }
            assertEquals(track, icon("播放进度条").boundsInRoot)
            assertTrue(text("播放统计").boundsInRoot.top > text(data.player.detail!!.title).boundsInRoot.bottom)
            assertTrue(text("18s").boundsInRoot.bottom < text(extra.subtitleText).boundsInRoot.top)
            assertTrue(text(extra.subtitleText).boundsInRoot.bottom < track.top)
            capture("37_stats_and_aspect")
            extra = extra.copy(appearanceMode = UiAppearanceMode.LIGHT)
            settle()
            tap(icon("关闭播放统计").boundsInRoot.center)
            assertTrue(texts("播放统计").isEmpty())
            tap("21:9")
            text("适应")
        }
    }

    // Tap a glyph in the actual layout, including inside the clickable thread preview.
    private fun tapLink(body: String, link: String) {
        val node = text(body)
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
        val layout = layouts.single()
        val index = body.indexOf(link)
        assertTrue(index >= 0)
        assertEquals(1, layout.layoutInput.text.getLinkAnnotations(index, index + link.length).size)
        tap(node.boundsInRoot.topLeft + layout.getBoundingBox(index + link.length / 2).center)
    }

    @Test fun v09CommentLinks() {
        val bvid = "BV1AbCdE1234"
        val root = data.player.comments.first().copy(message = "从 02：15 开始，云海翻过山脊。")
        val reply = root.copy(rpid = 2, authorName = "追光者", message = "04:08 的日出也很美！\n拍摄花絮见 $bvid", likeCount = 16)
        val events = mutableListOf<String>()
        val actions = object : BiliSpaceActions by data {
            override fun jumpToTimestamp(positionMs: Long) { events += "seek $positionMs" }
            override fun openVideoByBvid(bvid: String) { events += bvid }
            override fun openCommentThread(comment: CommentItem) {
                data.player = data.player.copy(activeCommentThread = CommentThreadState(comment, comment.topReplies))
            }
        }
        extra = extra.copy(hostMode = UiPlayerHostMode.EMBEDDED)
        data.player = data.player.copy(companionOpen = true, danmakuList = emptyList(),
            comments = listOf(root.copy(topReplies = listOf(reply))))
        player(actions) {
            useCompanion()
            tap("热评")
            tapLink(root.message, "02：15")
            tapLink("追光者：${reply.message}", "04:08")
            assertNull(data.player.activeCommentThread)
            tap("共 1 条回复")
            assertTrue(text(reply.message).boundsInRoot.bottom < field().boundsInRoot.top)
            capture("38_clickable_timestamps_and_bv")
            tapLink(reply.message, bvid)
            assertEquals(listOf("seek 135000", "seek 248000", bvid), events)
        }
    }

    @Test fun v09TagsAndDescription() {
        val bvid = "BV1Qx4y1a7B2"
        val body = "00:35 晨雾散去，山谷渐渐苏醒。\n05：20 日光照亮远处的雪峰。\n幕后拍摄手记  $bvid"
        val tags = listOf("延时摄影", "4K风光", "云海", "日出", "自然风光")
        val events = mutableListOf<String>()
        val actions = object : BiliSpaceActions by data {
            override fun searchTag(tag: String) { events += tag }
            override fun jumpToTimestamp(positionMs: Long) { events += "seek $positionMs" }
            override fun openVideoByBvid(bvid: String) { events += bvid }
        }
        extra = extra.copy(hostMode = UiPlayerHostMode.EMBEDDED, appearanceMode = UiAppearanceMode.LIGHT)
        data.player = data.player.copy(companionOpen = true, danmakuList = emptyList(),
            statsOverlayVisible = true,
            playbackStats = PlaybackStats("1920×1080", "30", "AVC", "5.2", "AAC · 48 kHz", "MP4", 26),
            detail = data.player.detail!!.copy(description = body, tags = tags))
        player(actions) {
            assertTrue(text("26s").boundsInRoot.bottom < text(extra.subtitleText).boundsInRoot.top)
            useCompanion()
            assertTrue(text(body).boundsInRoot.bottom < text("# 延时摄影").boundsInRoot.top)
            assertTrue(text("# 自然风光").boundsInRoot.top > text("# 延时摄影").boundsInRoot.bottom)
            capture("39_video_tags_and_desc_links")
            tapLink(body, "05：20")
            tapLink(body, bvid)
            tags.forEach { tap("# $it") }
            assertEquals(listOf("seek 320000", bvid) + tags, events)
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w1360dp-h2840dp-port-xhdpi")
    fun v09Settings() {
        val context = RuntimeEnvironment.getApplication()
        data.extra = data.extra.copy(appVersionName = "0.9.0")
        settingsWindow {
            tap("单集循环")
            for (mode in VideoAspectMode.entries.drop(1) + VideoAspectMode.FIT + VideoAspectMode.RATIO_21_9) {
                tap(mode.label)
                val saved = BiliSettingsStore(context).load()
                assertEquals(mode, saved.videoAspectMode)
                assertEquals(PlaybackLoopMode.SINGLE_LOOP, saved.playbackLoopMode)
            }
            assertTrue(text("默认播放循环").boundsInRoot.bottom < text("默认画面比例").boundsInRoot.top)
            assertTrue(text("关于哔哩空间 v0.9.0").boundsInRoot.bottom < view.height - 60)
            capture("40_settings_v09_aspect_and_loop", 5680)
        }
    }

    @Test fun v09ReselectScrollsWithoutReload() {
        var reloads = 0
        val actions = object : BiliSpaceActions by data {
            override fun selectMainTab(tab: MainNavTab) { reloads++ }
            override fun refreshCurrentTab() { reloads++ }
        }
        val cards = List(48) { data.cards[it % data.cards.size].copy(bvid = "video-$it") }
        data.browse = data.browse.copy(recommendItems = cards)
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra) }) {
            fun grid() = nodes.single { it.config.contains(SemanticsActions.ScrollToIndex) }
            fun offset() = grid().config[SemanticsProperties.VerticalScrollAxisRange].value()
            repeat(2) {
                assertTrue(grid().config[SemanticsActions.ScrollToIndex].action!!(24))
                settle()
                assertTrue(offset() > 0f)
                tap(icon("推荐").boundsInRoot.center)
                settle(1500)
                assertEquals(0f, offset(), 0f)
                assertEquals(0, reloads)
            }
        }
    }
}
