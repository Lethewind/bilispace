package dev.lethewind.bilispace.state

import android.app.Application
import dev.lethewind.bilispace.DeepLinkResolver
import dev.lethewind.bilispace.VideoLink
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.ui.buildBiliShareUrl
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ButtonHardeningTest : PlaybackControllerFixture() {
    private val browse get() = controller.state.value
    private val writes = CopyOnWriteArrayList<Request>()
    private val noRelation = """{"code":0,"data":{"like":false,"coin":0,"favorite":false,"attention":false}}"""
    private val allRelation = """{"code":0,"data":{"like":true,"coin":2,"favorite":true,"attention":true}}"""
    private val failure = """{"code":-1,"message":"读取失败"}"""
    @Volatile private var relation = noRelation
    @Volatile private var defaultState: Int? = 0
    @Volatile private var custom = false
    @Volatile private var account = 7L
    private var response: (Request) -> String? = { null }

    private fun folders(): String {
        val default = defaultState?.let {
            """,{"id":7,"title":"默认收藏夹","is_default":true,"media_count":$it,"fav_state":$it}"""
        }.orEmpty()
        return """{"code":0,"data":{"list":[{"id":8,"title":"手选","fav_state":${if (custom) 1 else 0}}$default]}}"""
    }

    private fun Request.field(name: String): String? {
        val form = body as FormBody
        return (0 until form.size).firstOrNull { form.name(it) == name }?.let(form::value)
    }

    private fun posts(endpoint: String) = writes.filter { it.url.pathSegments.last() == endpoint }

    private fun signedIn(play: Boolean = true) {
        reply = { request ->
            if (request.method == "POST") writes += request
            response(request) ?: when (request.url.pathSegments.last()) {
                "nav" -> if (account == 7L) null else """{"code":0,"data":{"isLogin":true,"mid":$account}}"""
                "relation" -> relation
                "list-all" -> folders()
                "deal" -> {
                    request.field("add_media_ids")?.let { if ("7" in it) defaultState = 1 }
                    request.field("del_media_ids")?.let { if ("7" in it) defaultState = 0 }
                    """{"code":0}"""
                }
                else -> null
            }
        }
        createController(signedIn = true)
        await { browse.user?.mid == 7L && !browse.recommendLoading }
        if (play) {
            controller.openVideo(card)
            awaitStream()
            await { ui.relationStatus == RelationStatus.READY }
        }
    }

    private fun switchAccount() {
        controller.openQrLogin()
        account = 9L
        controller.completeWebLoginFromCookies("SESSDATA=fixture; bili_jct=fixture")
        await { browse.user?.mid == 9L && ui.relationStatus == RelationStatus.READY }
    }

    @Test fun customOnlyThenMultipleFoldersUseTheShownDefaultDirectionAndKeepAggregateStar() {
        relation = allRelation
        custom = true
        signedIn()
        assertTrue(ui.detail!!.isFavorited)
        assertEquals("加入默认夹", ui.favoriteLabel)
        controller.toggleFavorite()
        await { ui.defaultFavorite?.containsVideo == true }
        assertEquals("7", posts("deal").single().field("add_media_ids"))
        assertEquals("移出默认夹", ui.favoriteLabel)
        assertEquals(1, browse.favFolders.single { it.id == 7L }.mediaCount)
        controller.toggleFavorite()
        await { ui.defaultFavorite?.containsVideo == false }
        assertEquals("7", posts("deal").last().field("del_media_ids"))
        assertTrue(ui.detail!!.isFavorited)
        assertEquals(0, browse.favFolders.single { it.id == 7L }.mediaCount)
    }

    @Test fun missingOrChangedDefaultOpensPickerWithoutImplicitWrite() {
        defaultState = null
        signedIn()
        assertEquals("选择收藏夹", ui.favoriteLabel)
        controller.toggleFavorite()
        await { ui.favoritePickerVisible && !ui.favoritePickerLoading }
        assertEquals(8L, ui.favoritePickerFolders.single().id)
        controller.dismissFavoritePicker()
        defaultState = 1
        controller.retryRelation()
        await { ui.favoriteLabel == "移出默认夹" }
        defaultState = 0
        controller.toggleFavorite()
        await { ui.favoritePickerVisible }
        assertTrue(posts("deal").isEmpty())
    }

    @Test fun accountSwitchRefreshesRelationsAndBlocksWritesUnderLogin() {
        relation = allRelation
        defaultState = 1
        signedIn()
        val old = ui.gestureSession
        controller.openCommentThread(CommentItem(8, "UP", "", 2, "回复", 0, 0))
        controller.openQrLogin()
        controller.sendDanmaku("测试")
        controller.postComment("测试")
        controller.toggleLike()
        controller.giveCoin()
        controller.toggleFavorite()
        controller.tripleAction()
        clock.idle()
        assertTrue(writes.isEmpty())
        relation = noRelation
        defaultState = 0
        switchAccount()
        assertEquals(9L, ui.accountMid)
        assertNotEquals(old, ui.gestureSession)
        assertNull(ui.activeCommentThread)
        assertFalse(ui.favoritePickerVisible)
        assertEquals(0, ui.commentsSent + ui.danmakuSent)
        assertEquals("加入默认夹", ui.favoriteLabel)
        assertFalse(ui.detail!!.run { isLiked || isCoined || isFollowing || isFavorited })
    }

    @Test fun oldHeartbeatAndCheckpointEndBeforeNewViewerExplicitlyPlays() {
        signedIn()
        val previous = decoder
        previous.sample(24_000L)
        switchAccount()
        assertTrue(previous.released)
        assertTrue(ui.awaitingAccountPlay)
        assertNull(ui.streamInfo)
        clock.idleFor(Duration.ofSeconds(31))
        assertTrue(posts("heartbeat").isEmpty())
        val resume = PlaybackResumeStore(context)
        resume.selectAccount(7L)
        assertEquals(24_000L, resume.get(card.bvid, 23L)?.positionMs)
        resume.selectAccount(9L)
        assertNull(resume.get(card.bvid, 23L))
        controller.togglePlayPause()
        awaitStream()
        assertEquals(0L, decoder.position)
        repeat(3) { step ->
            decoder.sample(5_000L + step * 4_000L)
            clock.idleFor(Duration.ofSeconds(4))
        }
        decoder.sample(17_000L)
        clock.idleFor(Duration.ofSeconds(3))
        await { posts("heartbeat").isNotEmpty() }
        assertEquals("17", posts("heartbeat").single().field("played_time"))
        controller.closePlayer()
        val after = PlaybackResumeStore(context)
        after.selectAccount(9L)
        assertEquals(17_000L, after.get(card.bvid, 23L)?.positionMs)
    }

    @Test fun oneRemainingOriginalCoinCostsOneAndFullQuotaIgnoresExtraTaps() {
        relation = """{"code":0,"data":{"coin":1,"like":false,"favorite":false}}"""
        response = { request ->
            if (request.url.pathSegments.last() == "view")
                """{"code":0,"data":{"aid":18,"bvid":"BVclip","title":"clip","cid":23,"copyright":1}}"""
            else null
        }
        signedIn()
        assertEquals("再投 1 枚", ui.detail!!.coinLabel)
        controller.giveCoin()
        await { ui.detail!!.coinsGiven == 2 }
        assertFalse(ui.detail!!.canGiveCoin)
        controller.giveCoin()
        assertEquals("1", posts("add").single().field("multiply"))
        assertFalse(ui.detail!!.copy(coinLimit = 1, coinsGiven = 1).canGiveCoin)
    }

    @Test fun failedTripleReadRequiresExplicitSyncAndNeverReissuesTheWrite() {
        signedIn()
        val before = ui.detail!!
        relation = failure
        controller.tripleAction()
        await { ui.relationStatus == RelationStatus.RETRY }
        assertTrue(ui.toastMessage.orEmpty().contains("待同步"))
        assertFalse(ui.detail!!.run { isLiked || isCoined || isFavorited })
        assertEquals(before.coinCount, ui.detail!!.coinCount)
        clock.idleFor(Duration.ofSeconds(3))
        controller.giveCoin()
        controller.tripleAction()
        relation = allRelation
        defaultState = 1
        controller.retryRelation()
        await { ui.relationStatus == RelationStatus.READY }
        assertEquals(1, posts("triple").size)
        assertTrue(posts("add").isEmpty())
        assertEquals(before.coinCount + 2, ui.detail!!.coinCount)
        assertEquals(before.likeCount + 1, ui.detail!!.likeCount)
        assertEquals("移出默认夹", ui.favoriteLabel)
    }

    @Test fun savingCannotBeDismissedOrOvertakenByQuickFavoriteOrTriple() {
        val gate = CountDownLatch(1)
        response = { request ->
            if (request.url.pathSegments.last() == "deal") gate.await(5, TimeUnit.SECONDS)
            null
        }
        signedIn()
        controller.openFavoritePicker()
        await { ui.favoritePickerVisible && !ui.favoritePickerLoading }
        try {
            controller.saveFavoriteSelection(setOf(7))
            await { posts("deal").isNotEmpty() }
            controller.dismissFavoritePicker()
            controller.toggleFavorite()
            controller.tripleAction()
            controller.saveFavoriteSelection(setOf(8))
            assertTrue(ui.favoriteSaving && ui.favoritePickerVisible)
        } finally {
            gate.countDown()
        }
        await { !ui.favoriteSaving }
        assertFalse(ui.favoritePickerVisible)
        assertEquals(1, posts("deal").size)
        assertTrue(posts("triple").isEmpty())
        assertTrue(ui.defaultFavorite!!.containsVideo)
    }

    @Test fun quickFavoriteBlocksPickerAndTripleAndRefreshesTheDisplayedList() {
        val gate = CountDownLatch(1)
        val reads = AtomicInteger()
        response = { request ->
            when (request.url.pathSegments.last()) {
                "deal" -> {
                    gate.await(5, TimeUnit.SECONDS)
                    null
                }
                "list" -> """{"code":0,"data":{"medias":[{"bvid":"BV${reads.incrementAndGet()}","title":"item"}]}}"""
                else -> null
            }
        }
        signedIn()
        controller.selectFavFolder(7)
        await { browse.favItems.isNotEmpty() }
        val before = browse.favItems.single()
        try {
            controller.toggleFavorite()
            await { posts("deal").size == 1 }
            controller.openFavoritePicker()
            controller.tripleAction()
            assertFalse(ui.favoritePickerVisible)
        } finally {
            gate.countDown()
        }
        await { !browse.libraryLoading && browse.favItems.singleOrNull()?.bvid != before.bvid && browse.favItems.isNotEmpty() }
        assertTrue(posts("triple").isEmpty())
        assertEquals(1, posts("deal").size)
    }

    @Test fun tripleOwnsFavoriteUntilReadbackAndInvalidatesTheActiveFolder() {
        val gate = CountDownLatch(1)
        val reads = AtomicInteger()
        response = { request ->
            when (request.url.pathSegments.last()) {
                "triple" -> {
                    gate.await(5, TimeUnit.SECONDS)
                    relation = allRelation
                    defaultState = 1
                    null
                }
                "list" -> """{"code":0,"data":{"medias":[{"bvid":"BV${reads.incrementAndGet()}","title":"视频"}]}}"""
                else -> null
            }
        }
        signedIn()
        controller.selectFavFolder(7)
        await { browse.favItems.isNotEmpty() }
        val first = browse.favItems.single()
        try {
            controller.tripleAction()
            await { posts("triple").isNotEmpty() }
            controller.openFavoritePicker()
            controller.toggleFavorite()
            assertFalse(ui.favoritePickerVisible)
        } finally {
            gate.countDown()
        }
        await { ui.detail!!.isLiked && browse.favItems.isNotEmpty() && browse.favItems.single() != first }
        assertEquals(1, browse.favFolders.single { it.id == 7L }.mediaCount)
        assertTrue(posts("deal").isEmpty())
        assertEquals("移出默认夹", ui.favoriteLabel)
    }

    @Test fun closingDuringTripleReadbackCannotRestoreCachedFavorites() {
        val gate = CountDownLatch(1)
        val reads = AtomicInteger()
        response = { request ->
            when (request.url.pathSegments.last()) {
                "triple" -> {
                    defaultState = 1
                    null
                }
                "relation" -> {
                    if (defaultState == 1) gate.await(8, TimeUnit.SECONDS)
                    null
                }
                "list" -> """{"code":0,"data":{"medias":[{"bvid":"BV${reads.incrementAndGet()}","title":"视频"}]}}"""
                else -> null
            }
        }
        signedIn()
        controller.selectFavFolder(7)
        await { browse.favItems.isNotEmpty() }
        val first = browse.favItems.single()
        try {
            controller.tripleAction()
            await { ui.relationStatus == RelationStatus.LOADING }
            controller.closePlayer()
            await { !browse.libraryLoading && browse.favItems.isNotEmpty() && browse.favItems.single() != first }
            assertEquals(1, browse.favFolders.single { it.id == 7L }.mediaCount)
        } finally {
            gate.countDown()
        }
    }

    @Test fun windowOpenCloseAndResetFailureKeepStorageAndActualHostInAgreement() {
        var failOpen = true
        var closes = 0
        val windows = PlayerWindows(
            open = { check(!failOpen) },
            close = { closes++; error("close failed") },
        )
        testWindows = windows
        start()
        fun verify(detached: Boolean) {
            assertEquals(detached, windows.detached)
            assertEquals(!detached, ui.inMainWindow)
            assertEquals(detached, browse.settings.detachedPlayerWindow)
            assertEquals(browse.settings, BiliSettingsStore(context).load())
        }
        controller.updateSettings { it.copy(detachedPlayerWindow = true) }
        verify(false)
        failOpen = false
        controller.updateSettings { it.copy(detachedPlayerWindow = true, defaultSpeed = 1.5f) }
        verify(true)
        controller.updateSettings { it.copy(detachedPlayerWindow = false) }
        verify(true)
        controller.resetSettingsToDefault()
        verify(true)
        assertEquals(2, closes)
        assertEquals(AppSettings().defaultSpeed, browse.settings.defaultSpeed)
        assertTrue(ui.toastMessage.orEmpty().contains("窗口切换失败"))
    }

    @Test fun synchronousDetachedDisposalDuringSwitchPreservesTheSource() {
        testWindows = PlayerWindows(open = {}, close = { controller.windowDisposed() })
        start()
        val source = decoder
        controller.updateSettings { it.copy(detachedPlayerWindow = true) }
        controller.updateSettings { it.copy(detachedPlayerWindow = false) }
        assertTrue(ui.inMainWindow && ui.isOpen)
        assertFalse(source.released)
        assertNotNull(ui.streamInfo)
    }

    @Test fun deepLinkPageAndTimeOverrideResumeAndSameVideoCanRetarget() = runBlocking {
        val id = "BV1xx411c7mD"
        val resolver = DeepLinkResolver { error("unexpected network") }
        val raw = buildBiliShareUrl(id, page = 2, totalPages = 2, includeTimestamp = true, positionMs = 28_000)
        val link = requireNotNull(resolver.resolve(raw))
        assertEquals(VideoLink(id, 2, 28_000L), link)
        assertNull(resolver.resolve("$raw&p=1"))
        assertNull(resolver.resolve("bilispace://play?bvid=$id&t=-1"))
        createController()
        controller.openLink(link)
        awaitStream()
        assertEquals(1, ui.currentPartIndex)
        assertEquals(28_000L, decoder.position)
        controller.openLink(VideoLink(id, 1, 12_000L))
        awaitStream()
        assertEquals(0, ui.currentPartIndex)
        assertEquals(12_000L, decoder.position)
    }

    @Test fun downgradeShowsActualQualityAndSwitchFailurePreservesThatStream() {
        start()
        controller.selectQuality(120)
        awaitStream()
        assertEquals(80, ui.selectedQn)
        val active = ui.streamInfo
        val label = active!!.availableQualities.single { it.qn == ui.selectedQn }.label
        assertTrue(ui.toastMessage.orEmpty().contains("已切至 $label"))
        reply = { if (it.url.pathSegments.last() == "playurl") failure else null }
        controller.selectQuality(64)
        awaitStream()
        assertSame(active, ui.streamInfo)
        assertEquals(80, ui.selectedQn)
        assertTrue(ui.toastMessage.orEmpty().contains("切换画质失败，保留 $label"))
    }

    @Test fun healthyPartRetainsLoopAndExpiredSkipCannotChangePreference() {
        start()
        decoder.sample(5_000)
        controller.setAbLoopPoint()
        val before = decoder.prepares
        val auto = browse.settings.sponsorBlockEnabled
        controller.selectPart(0)
        assertEquals(before, decoder.prepares)
        assertEquals(5_000L, ui.abLoopStartMs)
        controller.skipSponsorSegment()
        assertEquals(auto, browse.settings.sponsorBlockEnabled)
        assertEquals("当前片段已结束", ui.toastMessage)
        controller.toggleSponsorBlock()
        assertEquals(!auto, browse.settings.sponsorBlockEnabled)
        decoder.seekable = false
        decoder.sample(6_000)
        controller.jumpToTimestamp(10_000)
        assertTrue(decoder.seeks.isEmpty())
        assertFalse(ui.toastMessage.orEmpty().contains("已空降"))
        assertFalse(ui.copy(canSeek = true, durationMs = 1_000L).canSetLoop)
    }

    @Test fun failedWatchLaterPreloadOnlySynchronizesOnFirstPressAndCleanupKeepsOnlyUnwatched() {
        val reads = AtomicInteger()
        response = { request ->
            if (request.url.pathSegments.last() != "toview") null
            else if (reads.incrementAndGet() == 2) """{"code":0,"data":{"list":[
                {"aid":18,"bvid":"BVclip","title":"看完","progress":-1},
                {"aid":19,"bvid":"BVhalf","title":"在看","progress":5,"duration":100}
            ]}}""" else failure
        }
        signedIn()
        assertFalse(browse.watchLaterSynced)
        controller.toggleWatchLater()
        await { ui.watchLaterSynced }
        assertTrue(ui.isInWatchLater)
        assertTrue(browse.watchLaterItems.first().watched)
        assertTrue(posts("add").isEmpty() && posts("del").isEmpty())
        controller.clearWatchedFromWatchLater()
        await { !ui.watchLaterSynced }
        assertEquals(listOf("BVhalf"), browse.watchLaterItems.map { it.bvid })
        assertFalse(ui.isInWatchLater)
        assertEquals(1, posts("del").size)
        controller.removeFromWatchLater(19L, "BVhalf")
        await { browse.watchLaterItems.isEmpty() }
        assertFalse(browse.watchLaterSynced)
    }

    @Test fun tappingSyncWhilePreloadIsInFlightCannotRemoveTheJustLoadedItem() {
        val gate = CountDownLatch(1)
        response = { request ->
            if (request.url.pathSegments.last() == "toview") gate.await(5, TimeUnit.SECONDS)
            null
        }
        try {
            signedIn(play = false)
            assertFalse(browse.watchLaterSynced)
            controller.toggleCardWatchLater(card)
        } finally {
            gate.countDown()
        }
        await { browse.watchLaterSynced }
        assertTrue(browse.watchLaterItems.any { it.bvid == card.bvid })
        assertTrue(posts("del").isEmpty() && posts("add").isEmpty())
    }

    @Test fun invalidCoinCountBlocksSpendingUntilRefresh() {
        signedIn()
        relation = """{"code":0,"data":{"like":true,"attention":false}}"""
        controller.retryRelation()
        await { ui.relationStatus == RelationStatus.RETRY }
        controller.giveCoin()
        assertTrue(posts("add").isEmpty())
    }

    @Test fun danmakuMenuLimitSurvivesReopeningSettings() {
        val maximum = DanmakuSettings.MAX_ON_SCREEN
        assertEquals(200, maximum)
        val legacy = DanmakuSettings(maxOnScreen = 300)
        assertEquals(maximum, legacy.screenLimit)
        BiliSettingsStore(context).save(AppSettings(danmakuSettings = legacy))
        assertEquals(maximum, BiliSettingsStore(context).load().danmakuSettings.maxOnScreen)
    }

    @Test fun localCompletionSurvivesZeroProgressAndSnapshotRestore() {
        signedIn()
        await { ui.watchLaterSynced }
        val checkpoint = browse.recordLibraryProgress(ui.detail!!, ui.currentPart!!, 88_000, 90_000)
        val snapshot = LibraryStore(context)
        snapshot.save(LibrarySnapshot(7, emptyList(), checkpoint.watchLaterItems, emptyList(), LibrarySubTab.WATCH_LATER))
        val restored = snapshot.restore(MainBrowseUiState(user = browse.user))
        val watched = restored.watchLaterItems.single { it.bvid == card.bvid }
        assertTrue(watched.watched)
        assertEquals(0, watched.progressSec)
        assertFalse(restored.watchLaterSynced)
    }

    @Test fun metadataFailureIsRetryableAndSuccessfulEmptyMetadataStaysEmpty() {
        val attempts = AtomicInteger()
        val gate = CountDownLatch(1)
        reply = { request ->
            if (request.url.pathSegments.last() == "v2" && attempts.incrementAndGet() == 1) {
                gate.await(5, TimeUnit.SECONDS)
                failure
            } else null
        }
        createController()
        controller.openVideo(card)
        try {
            await { attempts.get() == 1 }
            controller.requestSubtitleCues()
        } finally {
            gate.countDown()
        }
        await { ui.subtitleLoadFailed }
        assertNull(ui.subtitleCues)
        controller.requestSubtitleCues()
        await { ui.subtitleCues != null }
        assertFalse(ui.subtitleLoadFailed)
        assertTrue(ui.subtitleCues!!.isEmpty())
        assertEquals(2, attempts.get())
    }

    @Test fun profileAndKeywordsFailuresExposeIndependentRetryPaths() {
        val keywords = AtomicInteger()
        val profiles = AtomicInteger()
        reply = { request ->
            when (request.url.pathSegments.last()) {
                "square" -> if (keywords.incrementAndGet() == 1) failure else """{"code":0,"data":{"trending":{"list":[]}}}"""
                "card" -> if (profiles.incrementAndGet() == 1) failure else """{"code":0,"data":{"card":{"name":"UP"}}}"""
                else -> null
            }
        }
        createController()
        await { browse.hotKeywordsFailed }
        assertFalse(browse.hotKeywordsLoading)
        controller.selectMainTab(MainNavTab.SEARCH)
        await { !browse.hotKeywordsLoading }
        assertTrue(browse.hotKeywords.isEmpty())
        assertFalse(browse.hotKeywordsFailed)
        controller.openUpSpace(42, "UP")
        await { browse.upProfileFailed }
        controller.retryUpProfile()
        await { browse.upSpaceProfile != null }
        assertFalse(browse.upProfileFailed)
    }

    @Test fun noteDeliveryRetainsIdentityAndDeleteFailureIsVisible() {
        start()
        val submission = NoteSubmission(card.bvid, 23, "手写草稿")
        controller.submitNote(submission)
        await { ui.savedSubmission == submission }
        controller.captureSubtitleNote("摘录", 1_000L, "字幕")
        await { ui.notesSaved == 2 }
        assertEquals(submission, ui.savedSubmission)
        controller.deleteVideoNote("missing")
        await { ui.toastMessage.orEmpty().contains("删除笔记失败") }
        assertEquals(2, ui.videoNotes.size)
    }

    @Test fun closingRepliesOrSwitchingToNotesLeavesTheThread() {
        start()
        val comment = CommentItem(5, "作者", "", 1, "内容", 0, 0)
        controller.toggleCompanion(CompanionTab.COMMENTS)
        controller.openCommentThread(comment)
        assertNotNull(ui.activeCommentThread)
        controller.toggleCompanion(null)
        assertFalse(ui.companionOpen)
        assertNull(ui.activeCommentThread)
        controller.toggleCompanion(CompanionTab.COMMENTS)
        controller.openCommentThread(comment)
        controller.toggleCompanion(CompanionTab.NOTES)
        assertNull(ui.activeCommentThread)
        assertEquals(CompanionTab.NOTES, ui.companionTab)
    }

    @Test fun closingDetailsTwiceStaysClosedOnEveryTab() {
        start()
        controller.closeCompanion()
        assertFalse(ui.companionOpen)
        for (tab in CompanionTab.entries) {
            controller.toggleCompanion(tab)
            assertTrue("$tab opens", ui.companionOpen)
            controller.closeCompanion()
            controller.closeCompanion()
            assertFalse("$tab must stay closed", ui.companionOpen)
            assertEquals(tab, ui.companionTab)
        }
        controller.toggleCompanion(CompanionTab.COMMENTS)
        controller.openCommentThread(CommentItem(5, "作者", "", 1, "内容", 0, 0))
        controller.closeCompanion()
        assertNull(ui.activeCommentThread)
        assertFalse(ui.companionOpen)
    }
}
