package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import dev.lethewind.bilispace.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

private const val WINDOW = "zh-rCN-w1360dp-h910dp-land-xhdpi"
/** What compat3d normalizes a landscape container to. */
private const val COMPAT = "zh-rCN-w1240dp-h700dp-land-xhdpi"
private const val MINIMUM = "zh-rCN-w720dp-h480dp-land-xhdpi"

/** The smoked glass look: how much of the window belongs to content, and how little of it is white or pink. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = WINDOW)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CinemaGlassVisualTest : VisualWindowTest() {
    private val density get() = view.resources.displayMetrics.density
    private val user = UserProfile(42, "云海观测员", "", level = 6, isVip = true)

    private fun dark() {
        data.extra = data.extra.copy(settings = UiAppSettings())
        assertEquals("Smoked glass is the default", UiAppearanceMode.DARK, data.extra.settings.appearanceMode)
    }

    private fun shot(name: String) = capture("glass_$name", view.height, view.width) { bitmap ->
        var white = 0
        var total = 0
        for (y in 0 until bitmap.height step 5) for (x in 0 until bitmap.width step 5) {
            val pixel = bitmap.getPixel(x, y)
            total++
            if (minOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel)) > 235) white++
        }
        assertTrue("$name is ${100f * white / total}% white", white < total * .06f)
        if (name == "home") {
            for (node in listOf(icon("哔哩空间"), text("LV6"), text("大会员"))) {
                val box = node.boundsInRoot
                var highlights = 0
                var pink = 0
                for (y in box.top.toInt() until box.bottom.toInt()) {
                    for (x in box.left.toInt() until box.right.toInt()) {
                        val pixel = bitmap.getPixel(x, y)
                        if (Color.red(pixel) - Color.green(pixel) > 40) pink++
                        if (minOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel)) > 140) highlights++
                    }
                }
                println("home region=$box pink=$pink highlights=$highlights")
                assertEquals("Neutral logo and membership", 0, pink)
                assertTrue("Legible silver ink", highlights > 40)
            }
        }
    }

    private fun covers() = nodes.filter { node -> data.cards.any { node.describes(it.title) } && !node.boundsInRoot.isEmpty }
        .map { it.boundsInRoot }

    private fun assertContentStartsWithin(dp: Int) {
        val top = covers().minOf { it.top } / density
        assertTrue("The bars take $top dp", top <= dp)
    }

    @Test fun home() {
        dark()
        data.browse = data.browse.copy(user = user)
        browse {
            assertContentStartsWithin(100)
            assertEquals(4, covers().count { it.top == covers().first().top })
            shot("home")
        }
    }

    @Test fun popular() {
        dark()
        data.browse = data.browse.copy(user = user, activeTab = MainNavTab.POPULAR)
        browse {
            // The categories share the title bar.
            assertContentStartsWithin(100)
            shot("popular")
        }
    }

    @Test fun search() {
        dark()
        data.browse = data.browse.copy(user = user, activeTab = MainNavTab.SEARCH)
        browse {
            shot("search_idle")
            data.submitSearch("山海")
            settle()
            assertContentStartsWithin(170)
            shot("search_results")
        }
    }

    private fun library(verify: () -> Unit) {
        dark()
        data.browse = data.browse.copy(
            user = user, activeTab = MainNavTab.LIBRARY, librarySubTab = LibrarySubTab.FAVORITES,
            favFolders = listOf(FavoriteFolder(1, "默认收藏夹", 37), FavoriteFolder(2, "深夜电台", 12), FavoriteFolder(3, "旅拍技巧", 8)),
            selectedFavFolderId = 1, favItems = data.cards, historyItems = data.cards,
        )
        browse(verify)
    }

    private fun sleeves(): List<SemanticsNode> = nodes.filter { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith("黑胶唱片 ") } == true
    }

    @Test fun vinylShelf() = library {
        tap("黑胶架")
        assertContentStartsWithin(180)
        val whole = sleeves().filter { it.boundsInRoot.height >= it.size.height - 1 }
        assertEquals("Two full shelves of four", 8, whole.size)
        assertTrue("A third shelf peeks in", sleeves().size > 8)
        assertShelfClearance()
        // The records slide without leaving their clickable tile, where they would be cut.
        tap(data.cards[5].title)
        assertEquals(1, sleeves().count { it.config.getOrNull(SemanticsProperties.Selected) == true })
        shot("vinyl_shelf")
    }

    private fun assertShelfClearance() {
        val playerTop = icon("黑胶播放栏").boundsInRoot.top
        val thirdCover = icon(data.cards[8].title).boundsInRoot
        for (i in listOf(5, 6)) {
            val sleeve = sleeves()[i].boundsInRoot
            val author = texts(data.cards[i].authorName).single { sleeve.contains(it.boundsInRoot.center) }
            println("vinyl ${view.width}x${view.height} item=$i author=${author.boundsInRoot} barTop=$playerTop thirdCover=${thirdCover.height}")
            assertTrue("row 2 author clipped", author.boundsInRoot.height >= author.size.height - 1)
            assertTrue("author overlaps the player", author.boundsInRoot.bottom + 8 * density <= playerTop)
        }
        assertTrue("third row must show actual cover art above the controls", thirdCover.height >= 16 * density)
        assertTrue(thirdCover.bottom < playerTop)
    }

    @Test @Config(qualifiers = "zh-rCN-w1320dp-h800dp-land-xhdpi")
    fun vinylAuthorsClearFloatingPlayerAtLaunchSize() = library {
        tap("黑胶架")
        assertShelfClearance()
        shot("vinyl_launch")
    }

    @Test @Config(qualifiers = COMPAT) fun vinylShelfInCompatWindow() = library {
        assertContentStartsWithin(180)
        tap("黑胶架")
        shot("vinyl_shelf_1240x700")
    }

    @Test @Config(qualifiers = MINIMUM) fun vinylShelfAtSpatialMinimum() = library {
        tap("黑胶架")
        assertContentStartsWithin(180)
        shot("vinyl_shelf_720x480")
    }

    @Test fun clearLaterNeedsConfirmationAndCanBeDismissed() {
        dark()
        data.browse = data.browse.copy(user = user, activeTab = MainNavTab.LIBRARY,
            librarySubTab = LibrarySubTab.WATCH_LATER, watchLaterItems = data.cards)
        var clears = 0
        val actions = object : BiliSpaceActions by browseActions {
            override fun clearWatchLater() { clears++ }
        }
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = data.callbacks) }) {
            tap("清空")
            tap("取消")
            assertEquals(0, clears)
            tap("清空")
            tap("确认清空")
            assertEquals(1, clears)
        }
    }

    @Test fun followedSeriesOffersResumeAndEpisodeSelection() {
        dark()
        val season = FollowedSeason(15, "山海漫游", "", 4)
        val episode = VideoSeasonEpisode("BVsecond", 17, 19, "第 2 话", episodeId = 22)
        data.browse = data.browse.copy(user = user, activeTab = MainNavTab.LIBRARY,
            librarySubTab = LibrarySubTab.BANGUMI, followedSeasons = listOf(season))
        var resumed = false
        var selected: VideoCard? = null
        val actions = object : BiliSpaceActions by browseActions {
            override fun openSeason(season: FollowedSeason, resume: Boolean) {
                if (resume) resumed = true else data.browse = data.browse.copy(
                    selectedSeason = VideoSeason(season.id, season.title, listOf(episode), season))
            }
            override fun openVideo(card: VideoCard) { selected = card }
        }
        window({ MainBrowseWindow(data.browse, actions, v2 = data.extra, v2Callbacks = data.callbacks) }) {
            text("山海漫游")
            tap("续看")
            assertTrue(resumed)
            tap("选集")
            tap("第 2 话")
            assertEquals(22L, selected?.episodeId)
        }
    }

    @Test fun history() = library {
        data.browse = data.browse.copy(librarySubTab = LibrarySubTab.HISTORY)
        settle()
        // Without folders the header is a single bar.
        assertContentStartsWithin(120)
        shot("library_history")
    }

    @Test fun settings() {
        dark()
        data.browse = data.browse.copy(user = user, settingsOpen = true)
        browse { shot("settings") }
    }

    private val shots = UiVideoshotInfo(listOf("fixture:wall"), 5, 5, 320, 180, List(25) { it * 24 }, 600)

    private fun cinema(verify: () -> Unit) {
        val frame = landscape(0, 1280, 720).asImageBitmap()
        val sheet = Bitmap.createBitmap(1600, 900, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        repeat(25) { canvas.drawBitmap(landscape(it, 320, 180), it % 5 * 320f, it / 5 * 180f, null) }
        data.player = data.player.copy(
            inMainWindow = true, chapters = chapters,
            highEnergyCurve = List(40) { ((it * 7) % 11) / 11f },
            subtitleCues = listOf(
                SubtitleCue(20_000, 26_000, "凌晨三点，我们从山脚的村子出发"),
                SubtitleCue(118_000, 124_000, "这台相机的价格其实不到三千块"),
                SubtitleCue(176_000, 186_000, "当第一缕阳光越过山脊，云海开始流动。"),
                SubtitleCue(188_000, 196_000, "整座山谷都安静了下来。"),
                SubtitleCue(300_000, 306_000, "回到刚才说的价格，镜头反而更贵"),
                SubtitleCue(420_000, 426_000, "风停的那几分钟是最好的窗口"),
            ),
            subtitleText = "当第一缕阳光越过山脊，云海开始流动。",
        )
        window({
            PlayerCinemaWindow(
                data.player, data, videoSurface = { Image(frame, "video", it, contentScale = ContentScale.Crop) },
                modifier = Modifier.fillMaxSize(),
                v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED, videoshot = shots, alwaysShowControls = false),
            )
        }) {
            ReflectionHelpers.getStaticField<LruCache<String, ImageBitmap>>(BiliImageCache::class.java, "sheets")
                .put("fixture:wall", sheet.asImageBitmap())
            verify()
        }
    }

    @Test fun cinemaControls() = cinema { shot("cinema_controls") }

    @Test fun storyboardWall() = cinema {
        tap(icon("摊开看（G）").boundsInRoot.center)
        settle()
        shot("storyboard_wall")
        assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("价格")))
        // The search runs on a background dispatcher.
        val deadline = System.nanoTime() + 10_000_000_000L
        while (nodes.none { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text.startsWith("命中") } == true } &&
            System.nanoTime() < deadline) {
            Thread.sleep(10)
            settle(32)
        }
        settle()
        shot("storyboard_hits")
    }

    @Test fun ambientStage() {
        data.player = data.player.copy(audioOnlyMode = true, sleepTimerOption = SleepTimerOption.MIN_30, sleepTimerRemainingSec = 1720)
        cinema { shot("ambient_stage") }
    }
}
