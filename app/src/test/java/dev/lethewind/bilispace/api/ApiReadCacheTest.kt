package dev.lethewind.bilispace.api

import android.app.Application
import android.os.Looper
import dev.lethewind.bilispace.deferredMockDispatcher
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.state.BiliSpaceController
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ApiReadCacheTest {

    private class FakeClock(initialMs: Long = 10_000L) {
        private val now = AtomicLong(initialMs)
        fun current(): Long = now.get()
        fun advance(deltaMs: Long) {
            now.addAndGet(deltaMs)
        }
    }

    private fun testCookies(
        sessdata: String = "sess_a",
        uid: String = "42",
        csrf: String = "csrf_a",
    ) = BiliCookieStore(
        mapOf(
            "buvid3" to "b3",
            "buvid4" to "b4",
            "b_nut" to "123",
            "SESSDATA" to sessdata,
            "DedeUserID" to uid,
            "bili_jct" to csrf,
        )
    ) {}

    private fun testClient(
        cookies: BiliCookieStore = testCookies(),
        cache: BiliReadCache,
        handler: (Request) -> Response,
    ): BiliApiClient {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            handler(chain.request().withBiliHeaders(cookies))
        }.build()
        return BiliApiClient(cookies, http, cache)
    }

    private fun sampleDetail(bvid: String, aid: Long, title: String) = VideoDetail(
        bvid = bvid,
        aid = aid,
        title = title,
        description = "",
        coverUrl = "",
        authorName = "UP",
        authorFaceUrl = "",
        authorMid = 42L,
        pubDateSec = 0L,
        viewCount = 0L,
        danmakuCount = 0L,
        likeCount = 0L,
        coinCount = 0L,
        favoriteCount = 0L,
        shareCount = 0L,
        parts = listOf(VideoPart(cid = 1L, page = 1, title = "P1", durationSec = 60)),
    )

    private fun jsonResponse(request: Request, body: String, code: Int = 200): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("OK")
            .body(body.toResponseBody())
            .build()

    @Test
    fun allFourDataTypesHitWithinTtlAndExpireAtExactBoundary() = runBlocking {
        val clock = FakeClock(1_000L)
        val cache = BiliReadCache(clockMs = clock::current)
        val counts = ConcurrentHashMap<String, AtomicInteger>()
        fun bump(key: String) = counts.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()

        val api = testClient(cache = cache) { req ->
            val endpoint = req.url.pathSegments.last()
            val n = bump(endpoint)
            val body = when (endpoint) {
                "nav" -> """{"code":0,"data":{"isLogin":true,"mid":42,"wbi_img":{"img_url":"${"1".repeat(32)}","sub_url":"${"2".repeat(32)}"}}}"""
                "square" -> """{"code":0,"data":{"trending":{"list":[{"keyword":"热词$n"}]}}}"""
                "card" -> {
                    val mid = req.url.queryParameter("mid")
                    """{"code":0,"data":{"card":{"mid":"$mid","name":"UP$mid-$n","face":"//f/$mid","sign":"s$n"},"follower":$n,"archive_count":10,"following":false}}"""
                }
                "view" -> {
                    val bvid = req.url.queryParameter("bvid")
                    """{"code":0,"data":{"bvid":"$bvid","aid":${100 + n},"title":"标题$bvid-$n","pages":[{"cid":1}],"owner":{"mid":42,"name":"UP"}}}"""
                }
                "list-all" -> """{"code":0,"data":{"list":[{"id":1,"title":"收藏夹$n","media_count":$n}]}}"""
                else -> """{"code":0,"data":{}}"""
            }
            jsonResponse(req, body)
        }

        // 1. Hot keywords: TTL = 120s
        assertEquals(listOf("热词1"), api.fetchHotKeywords())
        clock.advance(BiliReadCache.HOT_KEYWORDS_TTL_MS - 1L)
        assertEquals(listOf("热词1"), api.fetchHotKeywords())
        assertEquals(1, counts["square"]?.get())
        clock.advance(1L) // exact 120s boundary -> expired
        assertEquals(listOf("热词2"), api.fetchHotKeywords())
        assertEquals(2, counts["square"]?.get())

        // 2. UP profile: TTL = 90s, isolated per mid
        val up42 = api.fetchUpProfile(42L)
        assertEquals("UP42-1", up42?.name)
        val up99 = api.fetchUpProfile(99L)
        assertEquals("UP99-2", up99?.name)
        clock.advance(BiliReadCache.UP_PROFILE_TTL_MS - 1L)
        assertEquals("UP42-1", api.fetchUpProfile(42L)?.name)
        assertEquals("UP99-2", api.fetchUpProfile(99L)?.name)
        assertEquals(2, counts["card"]?.get())
        clock.advance(1L) // exact 90s boundary -> expired
        assertEquals("UP42-3", api.fetchUpProfile(42L)?.name)
        assertEquals(3, counts["card"]?.get())

        // 3. Video detail: TTL = 60s, isolated per bvid
        assertEquals("标题BV1-1", api.fetchVideoDetail("BV1").title)
        assertEquals("标题BV2-2", api.fetchVideoDetail("BV2").title)
        clock.advance(BiliReadCache.VIDEO_DETAIL_TTL_MS - 1L)
        assertEquals("标题BV1-1", api.fetchVideoDetail("BV1").title)
        assertEquals("标题BV2-2", api.fetchVideoDetail("BV2").title)
        assertEquals(2, counts["view"]?.get())
        clock.advance(1L) // exact 60s boundary -> expired
        assertEquals("标题BV1-3", api.fetchVideoDetail("BV1").title)
        assertEquals(3, counts["view"]?.get())

        // 4. Favorite folders: TTL = 60s
        assertEquals(listOf(FavoriteFolder(1L, "收藏夹1", 1)), api.fetchFavoriteFolders(42L))
        clock.advance(BiliReadCache.FAVORITE_FOLDERS_TTL_MS - 1L)
        assertEquals(listOf(FavoriteFolder(1L, "收藏夹1", 1)), api.fetchFavFolders(42L))
        assertEquals(1, counts["list-all"]?.get())
        clock.advance(1L) // exact 60s boundary -> expired
        assertEquals(listOf(FavoriteFolder(1L, "收藏夹2", 2)), api.fetchFavoriteFolders(42L))
        assertEquals(2, counts["list-all"]?.get())
    }

    @Test
    fun forceRefreshBypassesCacheAndRepopulatesFreshData() = runBlocking {
        val clock = FakeClock(5_000L)
        val cache = BiliReadCache(clockMs = clock::current)
        val counts = ConcurrentHashMap<String, AtomicInteger>()
        fun bump(key: String) = counts.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()

        val api = testClient(cache = cache) { req ->
            val endpoint = req.url.pathSegments.last()
            val n = bump(endpoint)
            val body = when (endpoint) {
                "nav" -> """{"code":0,"data":{"wbi_img":{"img_url":"${"a".repeat(32)}","sub_url":"${"b".repeat(32)}"}}}"""
                "square" -> """{"code":0,"data":{"trending":{"list":[{"keyword":"热词$n"}]}}}"""
                "card" -> """{"code":0,"data":{"card":{"mid":"42","name":"UP$n"},"follower":$n,"following":false}}"""
                "view" -> """{"code":0,"data":{"bvid":"BV1","aid":18,"title":"视频$n","pages":[{"cid":1}]}}"""
                "list-all" -> """{"code":0,"data":{"list":[{"id":7,"title":"夹$n","media_count":$n}]}}"""
                else -> """{"code":0,"data":{}}"""
            }
            jsonResponse(req, body)
        }

        // Prime all four caches at t = 5_000
        assertEquals(listOf("热词1"), api.fetchHotKeywords())
        assertEquals("UP1", api.fetchUpProfile(42L)?.name)
        assertEquals("视频1", api.fetchVideoDetail("BV1").title)
        assertEquals("夹1", api.fetchFavoriteFolders(42L).single().title)

        // Advance half TTL and forceRefresh each -> hits network and overwrites cache with renewed TTL
        clock.advance(30_000L)
        assertEquals(listOf("热词2"), api.fetchHotKeywords(forceRefresh = true))
        assertEquals("UP2", api.fetchUpProfile(42L, forceRefresh = true)?.name)
        assertEquals("视频2", api.fetchVideoDetail("BV1", forceRefresh = true).title)
        assertEquals("夹2", api.fetchFavoriteFolders(42L, forceRefresh = true).single().title)

        // Subsequent normal reads within the renewed TTL return the refreshed values without network calls
        clock.advance(40_000L) // 70s after initial write (past original 60s), 40s after forceRefresh (within 60s)
        assertEquals(listOf("热词2"), api.fetchHotKeywords())
        assertEquals("UP2", api.fetchUpProfile(42L)?.name)
        assertEquals("视频2", api.fetchVideoDetail("BV1").title)
        assertEquals("夹2", api.fetchFavoriteFolders(42L).single().title)

        assertEquals(2, counts["square"]?.get())
        assertEquals(2, counts["card"]?.get())
        assertEquals(2, counts["view"]?.get())
        assertEquals(2, counts["list-all"]?.get())
    }

    @Test
    fun capacityLimitEvictsLeastRecentlyUsedAndPrunesExpiredFirst() = runBlocking {
        val clock = FakeClock(1_000L)
        val cache = BiliReadCache(clockMs = clock::current, maxEntries = 3)
        val fetches = AtomicInteger(0)

        suspend fun load(bvid: String): VideoDetail = cache.getVideoDetail(bvid) {
            val n = fetches.incrementAndGet()
            sampleDetail(bvid = bvid, aid = n.toLong(), title = "$bvid-$n")
        }

        assertEquals("BV1-1", load("BV1").title)
        assertEquals("BV2-2", load("BV2").title)
        assertEquals("BV3-3", load("BV3").title)
        assertEquals(3, cache.size())

        // Touch BV1 so BV2 becomes the least-recently-used entry
        assertEquals("BV1-1", load("BV1").title)
        assertEquals(3, fetches.get())

        // Inserting BV4 evicts BV2 while keeping BV1, BV3, BV4
        assertEquals("BV4-4", load("BV4").title)
        assertEquals(3, cache.size())
        assertEquals("BV1-1", load("BV1").title)
        assertEquals("BV3-3", load("BV3").title)
        assertEquals("BV4-4", load("BV4").title)
        assertEquals(4, fetches.get())

        // BV2 must miss and re-fetch (which evicts BV1 since BV3/BV4 were accessed more recently)
        assertEquals("BV2-5", load("BV2").title)
        assertEquals(5, fetches.get())

        // Expired entries are pruned before evicting a fresh entry
        clock.advance(40_000L)
        // Refresh BV3 so BV3 expires at t = 101_000 while BV4/BV2 expire at t = 61_000
        assertEquals("BV3-6", cache.getVideoDetail("BV3", forceRefresh = true) {
            sampleDetail(bvid = "BV3", aid = 6L, title = "BV3-6")
        }.title)
        clock.advance(25_000L) // t = 66_000: BV4 & BV2 expired, BV3 still valid
        assertEquals("BV5-6", load("BV5").title)
        assertEquals("BV3-6", load("BV3").title)
        assertEquals(2, cache.size())
    }

    @Test
    fun accountChangeAndLogoutInvalidateAllCachedData() = runBlocking {
        val clock = FakeClock(1_000L)
        val cache = BiliReadCache(clockMs = clock::current)
        val cookies = testCookies(sessdata = "sess_user1", uid = "100", csrf = "csrf1")
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        fun bump(key: String) = calls.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()

        val api = testClient(cookies = cookies, cache = cache) { req ->
            val endpoint = req.url.pathSegments.last()
            val n = bump(endpoint)
            val userTag = cookies.header().substringAfter("SESSDATA=", "guest").substringBefore(";")
            val body = when (endpoint) {
                "nav" -> """{"code":0,"data":{"isLogin":true,"mid":100,"wbi_img":{"img_url":"${"1".repeat(32)}","sub_url":"${"2".repeat(32)}"}}}"""
                "square" -> """{"code":0,"data":{"trending":{"list":[{"keyword":"$userTag-$n"}]}}}"""
                "card" -> """{"code":0,"data":{"card":{"mid":"42","name":"$userTag-$n"},"following":${userTag == "sess_user1"}}}"""
                "view" -> """{"code":0,"data":{"bvid":"BV1","aid":18,"title":"$userTag-$n","pages":[{"cid":1}]}}"""
                "list-all" -> """{"code":0,"data":{"list":[{"id":1,"title":"$userTag-$n","media_count":1}]}}"""
                else -> """{"code":0,"data":{}}"""
            }
            jsonResponse(req, body)
        }

        // Warm all 4 categories under user 1
        assertEquals(listOf("sess_user1-1"), api.fetchHotKeywords())
        assertTrue(api.fetchUpProfile(42L)!!.isFollowing)
        assertEquals("sess_user1-1", api.fetchVideoDetail("BV1").title)
        assertEquals("sess_user1-1", api.fetchFavoriteFolders(100L).single().title)
        assertEquals(4, cache.size())

        // Switch account via cookie import -> must not return user 1's cached data
        assertTrue(cookies.importWebLogin("SESSDATA=sess_user2; DedeUserID=200; bili_jct=csrf2"))
        assertEquals(listOf("sess_user2-2"), api.fetchHotKeywords())
        assertFalse(api.fetchUpProfile(42L)!!.isFollowing)
        assertEquals("sess_user2-2", api.fetchVideoDetail("BV1").title)
        assertEquals("sess_user2-2", api.fetchFavoriteFolders(100L).single().title)

        // Logout -> invalidates all cached entries again
        cookies.logout()
        assertEquals(listOf("guest-3"), api.fetchHotKeywords())
        assertEquals("guest-3", api.fetchVideoDetail("BV1").title)
        assertEquals(3, calls["square"]?.get())
        assertEquals(3, calls["view"]?.get())
    }

    @Test
    fun writeOperationsPreciselyInvalidateOnlyTargetedEntries() = runBlocking {
        val clock = FakeClock(1_000L)
        val cache = BiliReadCache(clockMs = clock::current)
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        fun bump(key: String) = calls.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()

        val api = testClient(cache = cache) { req ->
            val endpoint = req.url.pathSegments.last()
            val n = bump(endpoint)
            val body = when (endpoint) {
                "card" -> {
                    val mid = req.url.queryParameter("mid")
                    """{"code":0,"data":{"card":{"mid":"$mid","name":"UP$mid-v$n"},"follower":$n,"following":true}}"""
                }
                "view" -> {
                    val bvid = req.url.queryParameter("bvid")
                    val aid = if (bvid == "BVtarget") 18 else 19
                    """{"code":0,"data":{"bvid":"$bvid","aid":$aid,"title":"$bvid-v$n","pages":[{"cid":1}]}}"""
                }
                "list-all" -> {
                    val rid = req.url.queryParameter("rid")
                    if (rid != null) {
                        """{"code":0,"data":{"list":[{"id":7,"is_default":true,"fav_state":0,"title":"默认收藏夹"}]}}"""
                    } else {
                        """{"code":0,"data":{"list":[{"id":7,"title":"默认收藏夹-v$n","media_count":$n}]}}"""
                    }
                }
                else -> """{"code":0,"data":{}}"""
            }
            jsonResponse(req, body)
        }

        // Prime two UP profiles, two video details, and favorite folders
        assertEquals("UP42-v1", api.fetchUpProfile(42L)?.name)
        assertEquals("UP99-v2", api.fetchUpProfile(99L)?.name)
        assertEquals("BVtarget-v1", api.fetchVideoDetail("BVtarget").title)
        assertEquals("BVother-v2", api.fetchVideoDetail("BVother").title)
        assertEquals("默认收藏夹-v1", api.fetchFavoriteFolders(42L).single().title)

        // 1. followUp(42) invalidates ONLY mid=42; mid=99 & video details remain cached
        api.followUp(42L, follow = true)
        assertEquals("UP42-v3", api.fetchUpProfile(42L)?.name)
        assertEquals("UP99-v2", api.fetchUpProfile(99L)?.name)
        assertEquals("BVtarget-v1", api.fetchVideoDetail("BVtarget").title)
        assertEquals(3, calls["card"]?.get())

        // Unfollow(42) invalidates mid=42 again
        api.followUp(42L, follow = false)
        assertEquals("UP42-v4", api.fetchUpProfile(42L)?.name)
        assertEquals(4, calls["card"]?.get())

        // 2. likeVideo invalidates ONLY BVtarget; BVother remains cached
        api.likeVideo("BVtarget", like = true)
        assertEquals("BVtarget-v3", api.fetchVideoDetail("BVtarget").title)
        assertEquals("BVother-v2", api.fetchVideoDetail("BVother").title)

        // 3. giveCoin invalidates ONLY BVtarget
        api.giveCoin("BVtarget")
        assertEquals("BVtarget-v4", api.fetchVideoDetail("BVtarget").title)
        assertEquals("BVother-v2", api.fetchVideoDetail("BVother").title)

        // 4. updateVideoFavorites(aid=18) invalidates favorite folders AND BVtarget (matched by aid=18), NOT BVother
        api.updateVideoFavorites(18L, addIds = listOf(7L), delIds = emptyList())
        assertEquals("BVtarget-v5", api.fetchVideoDetail("BVtarget").title)
        assertEquals("BVother-v2", api.fetchVideoDetail("BVother").title)
        assertEquals("默认收藏夹-v2", api.fetchFavoriteFolders(42L).single().title)

        // 5. toggleDefaultFavorite(aid=18, mid=42) invalidates favorite folders AND BVtarget, NOT BVother
        assertTrue(api.toggleDefaultFavorite(18L, 42L, favorited = false))
        assertEquals("BVtarget-v6", api.fetchVideoDetail("BVtarget").title)
        assertEquals("BVother-v2", api.fetchVideoDetail("BVother").title)
        assertEquals("默认收藏夹-v4", api.fetchFavoriteFolders(42L).single().title)

        // 6. tripleVideo invalidates BVtarget AND favorite folders, NOT BVother
        api.tripleVideo("BVtarget")
        assertEquals("BVtarget-v7", api.fetchVideoDetail("BVtarget").title)
        assertEquals("BVother-v2", api.fetchVideoDetail("BVother").title)
        assertEquals("默认收藏夹-v5", api.fetchFavoriteFolders(42L).single().title)
    }

    @Test
    fun failuresNullAndEmptyResponsesAreNeverCached() = runBlocking {
        val clock = FakeClock(1_000L)
        val cache = BiliReadCache(clockMs = clock::current)
        var failMode = true
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        fun bump(key: String) = calls.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()

        val api = testClient(cache = cache) { req ->
            val endpoint = req.url.pathSegments.last()
            bump(endpoint)
            if (endpoint == "nav") {
                return@testClient jsonResponse(
                    req,
                    """{"code":0,"data":{"wbi_img":{"img_url":"${"1".repeat(32)}","sub_url":"${"2".repeat(32)}"}}}"""
                )
            }
            if (failMode) {
                when (endpoint) {
                    "square" -> return@testClient jsonResponse(req, """{"code":0,"data":{"trending":{"list":[]}}}""")
                    "card" -> return@testClient jsonResponse(req, """{"code":-403,"data":{}}""")
                    "view" -> throw IOException("temporary network error")
                    "list-all" -> return@testClient jsonResponse(req, """{"code":0,"data":{"list":[]}}""")
                }
            }
            val body = when (endpoint) {
                "square" -> """{"code":0,"data":{"trending":{"list":[{"keyword":"恢复热词"}]}}}"""
                "card" -> """{"code":0,"data":{"card":{"mid":"42","name":"恢复UP"}}}"""
                "view" -> """{"code":0,"data":{"bvid":"BVok","aid":18,"title":"恢复视频","pages":[{"cid":1}]}}"""
                "list-all" -> """{"code":0,"data":{"list":[{"id":1,"title":"恢复夹","media_count":2}]}}"""
                else -> """{"code":0,"data":{}}"""
            }
            jsonResponse(req, body)
        }

        // First attempts fail or return empty/null -> nothing cached
        assertTrue(api.fetchHotKeywords().isEmpty())
        assertNull(api.fetchUpProfile(42L))
        assertTrue(runCatching { api.fetchVideoDetail("BVok") }.exceptionOrNull() is IOException)
        assertTrue(api.fetchFavoriteFolders(42L).isEmpty())
        assertEquals(0, cache.size())

        // Recover -> second attempts must hit network and populate cache
        failMode = false
        assertEquals(listOf("恢复热词"), api.fetchHotKeywords())
        assertEquals("恢复UP", api.fetchUpProfile(42L)?.name)
        assertEquals("恢复视频", api.fetchVideoDetail("BVok").title)
        assertEquals("恢复夹", api.fetchFavoriteFolders(42L).single().title)
        assertEquals(4, cache.size())

        // Failed forceRefresh must throw and never return stale data to the caller
        failMode = true
        assertTrue(runCatching { api.fetchVideoDetail("BVok", forceRefresh = true) }.exceptionOrNull() is IOException)
        assertEquals(3, calls["view"]?.get())
    }

    @Test
    fun concurrentMissesCoalesceIntoSingleFlightAndStaleInFlightNeverPoisonsInvalidatedEntry() = runBlocking {
        val clock = FakeClock(1_000L)
        val cache = BiliReadCache(clockMs = clock::current)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val networkCalls = AtomicInteger(0)

        // 1. Single-flight coalescing: 24 concurrent callers on the same cold key share 1 fetch
        val results = withContext(Dispatchers.Default) {
            (1..24).map {
                async {
                    cache.getVideoDetail("BVshared") {
                        val callNum = networkCalls.incrementAndGet()
                        started.countDown()
                        release.await(5, TimeUnit.SECONDS)
                        sampleDetail(bvid = "BVshared", aid = 18L, title = "shared-$callNum")
                    }
                }
            }.also {
                assertTrue(started.await(5, TimeUnit.SECONDS))
                delay(30)
                release.countDown()
            }.awaitAll()
        }
        assertEquals(1, networkCalls.get())
        assertTrue(results.all { it.title == "shared-1" })

        // 2. Stale in-flight read racing with write invalidation must NOT repopulate cache
        val readStarted = CountDownLatch(1)
        val readRelease = CountDownLatch(1)
        val profileCalls = AtomicInteger(0)
        val staleJob = async(Dispatchers.Default) {
            cache.getUpProfile(42L) {
                val n = profileCalls.incrementAndGet()
                readStarted.countDown()
                readRelease.await(5, TimeUnit.SECONDS)
                UpSpaceProfile(mid = 42L, name = "stale-$n", isFollowing = false)
            }
        }
        assertTrue(readStarted.await(5, TimeUnit.SECONDS))
        // Follow write invalidates mid=42 while the stale read is still in-flight
        cache.invalidateUpProfile(42L)
        readRelease.countDown()
        assertEquals("stale-1", staleJob.await()?.name)

        // Next read MUST miss and fetch fresh post-write profile
        val fresh = cache.getUpProfile(42L) {
            val n = profileCalls.incrementAndGet()
            UpSpaceProfile(mid = 42L, name = "fresh-$n", isFollowing = true)
        }
        assertEquals("fresh-2", fresh?.name)
        assertTrue(fresh!!.isFollowing)
        assertEquals(2, profileCalls.get())
    }

    @Test
    fun highConcurrencyReadsWritesAndInvalidationsRemainThreadSafeAndBounded() = runBlocking {
        val clock = FakeClock(1_000L)
        val maxEntries = 16
        val cache = BiliReadCache(clockMs = clock::current, maxEntries = maxEntries)
        val seq = AtomicInteger(0)

        withContext(Dispatchers.Default) {
            val jobs = (0 until 48).map { worker ->
                launch {
                    repeat(40) { step ->
                        val keyIndex = (worker * 7 + step) % 24
                        when (step % 7) {
                            0 -> cache.getVideoDetail("BV$keyIndex", forceRefresh = step % 14 == 0) {
                                val id = seq.incrementAndGet()
                                sampleDetail(bvid = "BV$keyIndex", aid = (keyIndex + 1).toLong(), title = "v$id")
                            }
                            1 -> cache.getUpProfile(keyIndex.toLong() + 1L) {
                                UpSpaceProfile(mid = keyIndex.toLong() + 1L, name = "up$keyIndex")
                            }
                            2 -> cache.getFavoriteFolders(keyIndex.toLong() + 1L) {
                                listOf(FavoriteFolder(id = keyIndex.toLong() + 1L, title = "f$keyIndex", mediaCount = step))
                            }
                            3 -> cache.getHotKeywords(forceRefresh = step % 21 == 3) {
                                listOf("kw-${seq.incrementAndGet()}")
                            }
                            4 -> cache.invalidateVideoDetail("BV$keyIndex")
                            5 -> cache.invalidateUpProfile(keyIndex.toLong() + 1L)
                            else -> if (worker % 6 == 0) cache.invalidateAll() else clock.advance(1_000L)
                        }
                        assertTrue("Cache size must stay bounded", cache.size() <= maxEntries)
                    }
                }
            }
            jobs.joinAll()
        }
        assertTrue(cache.size() <= maxEntries)
        cache.invalidateAll()
        assertEquals(0, cache.size())
    }

    @Test
    fun controllerRefreshAndAccountTransitionsRespectReadCacheGuardrails() {
        val clock = FakeClock(1_000L)
        val cache = BiliReadCache(clockMs = clock::current)
        var userMid = 42L
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        fun bump(key: String) = calls.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()

        val http = OkHttpClient.Builder().dispatcher(deferredMockDispatcher()).addInterceptor { chain ->
            val request = chain.request()
            val endpoint = request.url.pathSegments.last()
            val n = bump(endpoint)
            val data = when (endpoint) {
                "nav" -> """{"isLogin":true,"mid":$userMid,"wbi_img":{"img_url":"${"1".repeat(32)}","sub_url":"${"2".repeat(32)}"}}"""
                "square" -> """{"trending":{"list":[{"keyword":"热搜$n"}]}}"""
                "card" -> """{"card":{"mid":"99","name":"作者$n"},"follower":$n,"following":false}"""
                "search" -> """{"list":{"vlist":[{"bvid":"BVup1","title":"投稿"}]}}"""
                "list-all" -> """{"list":[{"id":7,"title":"收藏夹$n","media_count":$n}]}"""
                "list" -> """{"medias":[{"type":2,"bvid":"BVfav1","title":"fav"}]}"""
                "rcmd" -> """{"item":[{"bvid":"BVhome1","title":"home"}]}"""
                "toview" -> """{"list":[]}"""
                else -> "{}"
            }
            jsonResponse(request, """{"code":0,"data":$data}""")
        }.build()

        val app = RuntimeEnvironment.getApplication()
        BiliCookieStore(app).save(listOf("SESSDATA=user42", "DedeUserID=42", "bili_jct=csrf42"))
        val controller = BiliSpaceController(app) { cookies -> BiliApiClient(cookies, http, cache) }

        fun await(condition: () -> Boolean) {
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
            while (!condition()) {
                check(System.nanoTime() < end) { "Timed out, calls=$calls" }
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(2)
            }
        }

        // Wait for bootstrap & hot keywords
        await { controller.state.value.recommendItems.isNotEmpty() && controller.state.value.hotKeywords == listOf("热搜1") }
        assertEquals(1, calls["square"]?.get())

        // Refresh on Search tab (not submitted) forces fresh hot keywords
        controller.selectMainTab(MainNavTab.SEARCH)
        controller.refreshCurrentTab()
        await { controller.state.value.hotKeywords == listOf("热搜2") }
        assertEquals(2, calls["square"]?.get())

        // Open UP space -> caches profile; reopen within TTL hits cache; refreshCurrentTab forces network
        controller.openUpSpace(99L, "作者")
        await { controller.state.value.upSpaceProfile?.name == "作者1" }
        assertEquals(1, calls["card"]?.get())
        controller.closeUpSpace()
        controller.openUpSpace(99L, "作者")
        await { controller.state.value.upSpaceProfile?.name == "作者1" }
        assertEquals("Reopening within TTL should hit UP profile cache", 1, calls["card"]?.get())
        controller.refreshCurrentTab()
        await { controller.state.value.upSpaceProfile?.name == "作者2" }
        assertEquals("Explicit refresh must bypass UP profile cache", 2, calls["card"]?.get())
        controller.closeUpSpace()

        // Favorites tab caches folders; refreshCurrentTab forces fresh folder list
        controller.selectLibrarySubTab(LibrarySubTab.FAVORITES)
        await { controller.state.value.favoriteFolders.firstOrNull()?.title == "收藏夹1" }
        assertEquals(1, calls["list-all"]?.get())
        controller.refreshCurrentTab()
        await { controller.state.value.favoriteFolders.firstOrNull()?.title == "收藏夹2" }
        assertEquals(2, calls["list-all"]?.get())

        // Account switch invalidates all read caches
        assertTrue(cache.size() > 0)
        userMid = 84L
        controller.openQrLogin()
        controller.completeWebLoginFromCookies("SESSDATA=user84; DedeUserID=84; bili_jct=csrf84")
        await { controller.state.value.user?.mid == 84L && controller.state.value.favoriteFolders.firstOrNull()?.title == "收藏夹3" }
        assertEquals(3, calls["list-all"]?.get())

        // Logout clears read cache completely
        controller.logout()
        await { controller.state.value.user == null }
        assertEquals(0, cache.size())
    }

    @Test
    fun writeFailureOrCancellationStillInvalidatesCachedEntries() = runBlocking {
        val clock = FakeClock(1_000L)
        val cache = BiliReadCache(clockMs = clock::current)
        val calls = ConcurrentHashMap<String, AtomicInteger>()
        fun bump(key: String) = calls.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()

        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            val n = bump(path)
            when {
                path.endsWith("/web-interface/view") -> jsonResponse(
                    request,
                    """{"code":0,"data":{"bvid":"BVfail1","aid":901,"title":"视频$n","cid":11,"duration":60,"owner":{"mid":77,"name":"UP"},"stat":{"view":1,"danmaku":1,"like":$n,"coin":0,"favorite":0}}}"""
                )
                path.endsWith("/web-interface/card") -> jsonResponse(
                    request,
                    """{"code":0,"data":{"card":{"mid":"77","name":"UP$n"},"follower":$n,"following":false}}"""
                )
                path.endsWith("/web-interface/archive/like") || path.endsWith("/relation/modify") ->
                    throw java.io.IOException("timeout after server commit")
                else -> jsonResponse(request, """{"code":0,"data":{}}""")
            }
        }.build()

        val cookies = BiliCookieStore(RuntimeEnvironment.getApplication())
        cookies.save(listOf("SESSDATA=s1", "DedeUserID=1", "bili_jct=csrf1"))
        val client = BiliApiClient(cookies, http, cache)

        assertEquals("视频1", client.fetchVideoDetail("BVfail1").title)
        assertEquals("UP1", client.fetchUpProfile(77L)?.name)

        // Even when POST throws IOException/timeout, read cache must be invalidated so next read fetches fresh state.
        try {
            client.likeVideo("BVfail1", true)
        } catch (_: java.io.IOException) {
            // expected
        }
        try {
            client.followUp(77L, true)
        } catch (_: java.io.IOException) {
            // expected
        }

        assertEquals("视频2", client.fetchVideoDetail("BVfail1").title)
        assertEquals("UP2", client.fetchUpProfile(77L)?.name)
    }

    @Test
    fun inFlightFetchCannotRepopulateAfterAccountSwitchOrForceRefreshOrCancellation() = runBlocking {
        val clock = FakeClock(1_000L)
        val cache = BiliReadCache(clockMs = clock::current)

        // 1) In-flight fetch from account A must not repopulate after invalidateAll() (account switch)
        val started = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        val oldJob = async(Dispatchers.Default) {
            cache.getFavoriteFolders(100L) {
                started.complete(Unit)
                releaseOld.await()
                listOf(FavoriteFolder(1L, "账号A私密收藏", 5))
            }
        }
        started.await()
        cache.invalidateAll()
        releaseOld.complete(Unit)
        oldJob.await()
        assertEquals(0, cache.size())

        // 2) Slower normal fetch must not overwrite newer forceRefresh result
        val normalStarted = CompletableDeferred<Unit>()
        val releaseNormal = CompletableDeferred<Unit>()
        val normalJob = async(Dispatchers.Default) {
            cache.getVideoDetail("BVrace") {
                normalStarted.complete(Unit)
                releaseNormal.await()
                sampleDetail("BVrace", aid = 1L, title = "旧响应")
            }
        }
        normalStarted.await()
        val forced = cache.getVideoDetail("BVrace", forceRefresh = true) {
            sampleDetail("BVrace", aid = 1L, title = "新强刷")
        }
        assertEquals("新强刷", forced.title)
        releaseNormal.complete(Unit)
        normalJob.await()
        val after = cache.getVideoDetail("BVrace") { error("cache should hold newer forceRefresh value") }
        assertEquals("新强刷", after.title)

        // 3) Cancelling a key lock holder releases the lock cleanly so subsequent waiters succeed
        val holderStarted = CompletableDeferred<Unit>()
        val holderJob = launch(Dispatchers.Default) {
            cache.getUpProfile(888L) {
                holderStarted.complete(Unit)
                delay(10_000L)
                UpSpaceProfile(888L, "never")
            }
        }
        holderStarted.await()
        val waiter = async(Dispatchers.Default) {
            cache.getUpProfile(888L) { UpSpaceProfile(888L, "recovered") }
        }
        delay(20L)
        holderJob.cancelAndJoin()
        assertEquals("recovered", waiter.await()?.name)
    }
}
