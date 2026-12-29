package dev.lethewind.bilispace.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.lethewind.bilispace.model.*
import org.robolectric.util.ReflectionHelpers
import kotlin.math.sin

/** Synthetic offline data. No controller, network client, media decoder or real login. */
internal class VisualFixtures : BiliSpaceActions {
    val cards = listOf(
        "山海之间｜凌晨五点，云海漫过了整座山谷" to "光影手记",
        "山海列车：沿着海岸线一路向北" to "慢车旅行社",
        "山海奇遇，徒步穿越无人峡谷的三天两夜" to "背包客小林",
        "山海经里的世界，用三维动画还原奇幻地貌" to "小满工作室",
        "山海摄影课：如何拍出日落的层次感？" to "像素研究所",
        "山海交响曲 · 一小时自然白噪音" to "耳朵旅行",
        "山海四季｜从雪峰到海平面的延时摄影合集" to "风的方向",
        "山海徒步日记｜在最美的山脊等待第一缕阳光" to "云端行者",
        "航拍群山深处的隐秘湖泊" to "山野相册",
        "十分钟学会风光调色" to "后期课堂",
        "在高原看一场流星雨" to "星野频道",
        "海岛慢生活，听潮起潮落" to "岛屿电台",
    ).mapIndexed { i, (title, author) ->
        VideoCard(
            bvid = "demo$i", title = title, coverUrl = "fixture:cover/$i", authorName = author,
            playCount = 1268000L / (i + 1), danmakuCount = 3650L / (i + 1),
            durationSec = 600 + i * 83, badgeText = if (i % 4 == 0) "4K" else "",
        )
    }

    var browse by mutableStateOf(
        MainBrowseUiState(
            recommendItems = cards, popularItems = cards.reversed(),
            hotKeywords = listOf("深空探测", "夏日音乐节", "国产动画", "周末去哪儿", "城市漫步", "科学实验室"),
        ),
    )
    var extra by mutableStateOf(
        UiV2BrowseExtra(
            settings = UiAppSettings(appearanceMode = UiAppearanceMode.LIGHT),
            webLoginUrl = "about:blank", lanCompanionUrl = "http://192.0.2.1:8080",
        ),
    )
    val callbacks = UiV2Callbacks(
        onSettingsChange = { extra = extra.copy(settings = it) },
        onPopularCategorySelect = { extra = extra.copy(selectedPopularRid = it.rid) },
        onLoginMethodChange = { extra = extra.copy(loginMethod = it) },
    )

    override fun selectMainTab(tab: MainNavTab) {
        browse = browse.copy(activeTab = tab)
    }

    override fun updateSearchQuery(query: String) {
        browse = browse.copy(searchQuery = query)
        extra = extra.copy(
            searchSuggestions = listOf("之间", "列车", "奇遇", "经 动画", "摄影教程", "交响曲").map { "<em>$query</em>$it" },
        )
    }

    override fun submitSearch(query: String) {
        browse = browse.copy(searchQuery = query, searchResults = cards.filter { query in it.title })
        extra = extra.copy(searchSubmitted = true, searchSuggestions = emptyList())
    }

    override fun openQrLogin() {
        browse = browse.copy(
            qrLogin = QrLoginState(visible = true, status = QrLoginStatus.WAITING_SCAN, qrUrl = "https://example.invalid/demo"),
        )
    }

    var player by mutableStateOf(
        PlayerUiState(
            isOpen = true, inMainWindow = false, isPlaying = true,
            positionMs = 180000, bufferedMs = 372000, durationMs = 600000,
            detail = VideoDetail(
                bvid = cards.first().bvid, aid = 1, title = cards.first().title,
                description = "高山延时摄影", coverUrl = cards.first().coverUrl,
                authorName = cards.first().authorName, authorFaceUrl = "", authorMid = 1, pubDateSec = 0,
                viewCount = 1268000, danmakuCount = 3650, likeCount = 7458, coinCount = 2580,
                favoriteCount = 893, shareCount = 218,
                parts = listOf(VideoPart(1, 1, "晨光", 600), VideoPart(2, 2, "暮色", 720)),
            ),
            // Start together on the first frame so host scheduling cannot shift individual tracks.
            danmakuList = listOf("这个光影太美了", "想去这里看日出！", "每一帧都是壁纸").mapIndexed { i, text ->
                DanmakuItem(i.toLong(), 180000L, DanmakuMode.SCROLL, 24, 0xffffff, text)
            },
            comments = listOf(CommentItem(1, "旅人", "", 5, "期待下一期！", 128, 0)),
            relatedVideos = cards.drop(1),
        ),
    )
    val cinema = UiV2PlayerExtra(
        appearanceMode = UiAppearanceMode.DARK, subtitleAvailable = true, subtitleEnabled = true,
        subtitleText = "当第一缕阳光越过山脊，云海开始流动。",
        videoshot = UiVideoshotInfo(listOf("fixture:sheet"), 2, 1, 320, 180, listOf(0, 300), 600),
    )

    override fun togglePlayPause() { player = player.copy(isPlaying = !player.isPlaying) }
    override fun seekTo(positionMs: Long) { player = player.copy(positionMs = positionMs) }

    override fun refreshCurrentTab() = Unit
    override fun loadMoreCurrentTab() = Unit
    override fun selectLibrarySubTab(tab: LibrarySubTab) = Unit
    override fun selectFavFolder(folderId: Long) = Unit
    override fun dismissQrLogin() = Unit
    override fun refreshQrCode() = Unit
    override fun logout() = Unit
    override fun openVideo(card: VideoCard) = Unit
    override fun closePlayer() = Unit
    override fun selectPart(index: Int) = Unit
    override fun selectQuality(qn: Int) = Unit
    override fun setPlaybackSpeed(speed: Float) = Unit
    override fun seekRelative(deltaMs: Long) = Unit
    override fun toggleTheaterDimming() = Unit
    override fun toggleCompanion(tab: CompanionTab?) = Unit
    override fun updateDanmakuSettings(transform: (DanmakuSettings) -> DanmakuSettings) = Unit
    override fun toggleLike() = Unit
    override fun giveCoin() = Unit
    override fun addToWatchLater() = Unit
    override fun dismissToast(sequence: Long?) = Unit
    override fun dismissErrorBanner() = Unit

    // Seed only the two in-memory caches. Production Image, cropping and scrubbing stay intact.
    fun seedImages() {
        val covers = cache("memory")
        cards.forEachIndexed { i, card -> covers.put(card.coverUrl, landscape(i).asImageBitmap()) }
        val sheet = Bitmap.createBitmap(640, 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        repeat(2) { canvas.drawBitmap(landscape(it, 320, 180), it * 320f, 0f, null) }
        cache("sheets").put(cinema.videoshot!!.imageUrls.single(), sheet.asImageBitmap())
    }

    private fun cache(name: String): LruCache<String, ImageBitmap> =
        ReflectionHelpers.getStaticField(BiliImageCache::class.java, name)
}

/** A deterministic frame with a gradient sky and layered ridges, also used for covers. */
internal fun landscape(seed: Int, width: Int = 640, height: Int = 400): Bitmap {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val hue = (210f + seed * 47) % 360
    fun color(h: Float, s: Float, v: Float) = Color.HSVToColor(floatArrayOf(h % 360, s, v))
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.shader = LinearGradient(
        0f, 0f, 0f, height * .75f, color(hue, .72f, .64f),
        color(30f + seed * 31, .46f, 1f), Shader.TileMode.CLAMP,
    )
    canvas.drawPaint(paint)
    paint.shader = null
    paint.color = 0xfffff1c9.toInt()
    canvas.drawCircle(width * (.25f + (seed * 3 % 8) * .07f), height * .39f, height * .125f, paint)
    repeat(5) { layer ->
        val path = Path()
        path.moveTo(0f, height.toFloat())
        for (x in 0..240) {
            val t = x / 240f
            val phase = t * 11 + seed * 4 + layer * 2
            val y = .49f + .09f * layer + .095f * sin(phase) + .036f * sin(phase * 2.5f) + .009f * sin(phase * 14)
            path.lineTo(t * width, y * height)
        }
        path.lineTo(width.toFloat(), height.toFloat())
        path.close()
        paint.color = color(hue + 9 * layer, .32f + layer * .11f, .79f - layer * .15f)
        canvas.drawPath(path, paint)
    }
    return bitmap
}
