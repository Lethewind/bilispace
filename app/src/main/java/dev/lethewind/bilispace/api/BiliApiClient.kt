package dev.lethewind.bilispace.api

import dev.lethewind.bilispace.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val API = "https://api.bilibili.com/x/"
private const val QR = "https://passport.bilibili.com/x/passport-login/web/qrcode/"
private const val CHROME_MAJOR_VERSION = 131
const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
    "(KHTML, like Gecko) Chrome/$CHROME_MAJOR_VERSION.0.0.0 Safari/537.36"
const val REFERER = "https://www.bilibili.com/"

private object AnonymousRequest
private const val SPACE_ORIGIN = "https://space.bilibili.com"
private data class SpaceRequest(val mid: Long)

internal fun biliHttp(cookies: BiliCookieStore) = OkHttpClient.Builder()
    .connectTimeout(12, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS)
    .addNetworkInterceptor { chain -> chain.proceed(chain.request().withBiliHeaders(cookies)) }
    .build()

// Re-evaluate on every redirect. Login cookies stay on Bilibili's HTTPS origin.
internal fun Request.withBiliHeaders(cookies: BiliCookieStore): Request {
    val cookieHeader = when {
        tag(AnonymousRequest::class.java) != null || !url.isHttps || url.host == "bvc.bilivideo.com" -> ""
        url.host == "bilibili.com" || url.host.endsWith(".bilibili.com") -> cookies.header()
        url.host.endsWith(".bilivideo.com") || url.host.endsWith(".bilivideo.cn") -> cookies.header(true)
        else -> ""
    }
    val space = tag(SpaceRequest::class.java)?.takeIf { url.isHttps && url.host == "api.bilibili.com" }
    return newBuilder().header("User-Agent", USER_AGENT)
        .header("Referer", space?.let { "$SPACE_ORIGIN/${it.mid}/video" } ?: REFERER)
        .removeHeader("Cookie").removeHeader("Origin").apply {
            if (space != null) header("Origin", SPACE_ORIGIN)
            if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
        }.build()
}

data class DynamicPage(val items: List<VideoCard>, val offset: String)
data class HistoryPage(val items: List<VideoCard>, val max: Long, val viewAt: Long)

class BiliApiClient(
    private val cookies: BiliCookieStore,
    private val http: OkHttpClient = biliHttp(cookies),
    internal val readCache: BiliReadCache = BiliReadCache(),
) {
    private val lock = Mutex()
    private val accountLock = Any()
    private var lastAccountSessionKey: String = cookies.accountSessionKey()
    private var spaceGeneration = 0L
    private var cached: Pair<Long, WbiSigner>? = null

    private fun syncAccountCache() {
        val current = cookies.accountSessionKey()
        synchronized(accountLock) {
            if (current != lastAccountSessionKey) {
                lastAccountSessionKey = current
                readCache.invalidateAll()
            }
        }
    }

    fun invalidateReadCache() {
        synchronized(accountLock) {
            lastAccountSessionKey = cookies.accountSessionKey()
            readCache.invalidateAll()
        }
    }

    fun invalidateUpProfileCache(mid: Long) = readCache.invalidateUpProfile(mid)

    fun invalidateVideoDetailCache(bvid: String) = readCache.invalidateVideoDetail(bvid)

    fun invalidateFavoriteFoldersCache(mid: Long? = null) {
        if (mid != null) readCache.invalidateFavoriteFolders(mid) else readCache.invalidateAllFavoriteFolders()
    }

    // Never transparently repeat a write (in particular, spending coins).
    private val writes = http.newBuilder().retryOnConnectionFailure(false).followRedirects(false).build()

    private val community = http.newBuilder().callTimeout(3, TimeUnit.SECONDS)
        .followRedirects(false).retryOnConnectionFailure(false).build()

    private suspend fun <T> execute(request: Request, client: OkHttpClient = http, decode: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = (if (request.method == "POST") writes else client).newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching {
                        response.use {
                            if (!it.isSuccessful) throw BiliApiException(it.code, "网络请求失败 (${it.code})")
                            decode(it)
                        }
                    })
                }
            })
        }

    private suspend fun get(
        path: String, vararg params: Pair<String, Any>, signed: Boolean = false,
        refresh: Boolean = false, spaceMid: Long? = null,
    ): JsonElement {
        val base = if (path.startsWith("https://")) path else API + path
        val args = params.associate { it.first to it.second.toString() }
        val url = if (signed) {
            val signer = lock.withLock {
                val day = System.currentTimeMillis() / 86_400_000
                if (refresh || cached?.first != day) nav()
                cached?.second ?: throw BiliApiException(-1, "未获取到签名参数")
            }
            (base + "?" + signer.sign(args)).toHttpUrl()
        } else base.toHttpUrl().newBuilder().apply {
            args.forEach { (key, value) -> addQueryParameter(key, value) }
        }.build()
        return try {
            val request = Request.Builder().url(url).apply {
                if (spaceMid != null) tag(SpaceRequest::class.java, SpaceRequest(spaceMid))
            }.build()
            execute(request, if (path == "web-interface/card") community else http) {
                BiliApiParser.data(it.body!!.string(), allowGuest = path == "web-interface/nav")
            }
        } catch (e: BiliApiException) {
            if (spaceMid != null || !signed || refresh || e.code != -403) throw e
            get(path, *params, signed = true, refresh = true)
        }
    }

    private suspend fun nav(): UserProfile? {
        val data = get("web-interface/nav").obj()
        val image = data["wbi_img"].obj()
        fun key(name: String) = image.s(name).substringBefore('?').substringAfterLast('/').substringBefore('.')
        val img = key("img_url")
        val sub = key("sub_url")
        if (img.length == 32 && sub.length == 32) {
            cached = System.currentTimeMillis() / 86_400_000 to WbiSigner(img, sub)
        }
        return BiliApiParser.user(data)
    }

    suspend fun fetchUserProfile() = lock.withLock { nav() }

    // Serialized with nav so startup, card and archive requests share one device bootstrap.
    private suspend fun warmDevice(force: Boolean = false) {
        if (!force && cookies.hasDeviceCookies()) return
        optional {
            val request = Request.Builder().url("${API}frontend/finger/spi").build()
            val headers = execute(request, community) { response ->
                val spi = BiliApiParser.data(response.body!!.string()).obj()
                val nut = Cookie.parseAll(response.request.url, response.headers)
                    .firstOrNull { it.name == "b_nut" }?.value?.toLongOrNull()
                buildList {
                    for (id in 3..4) {
                        spi.s("b_$id").takeIf(String::isNotBlank)?.let { add("buvid$id=$it") }
                    }
                    if (isNotEmpty()) add("b_nut=${nut ?: System.currentTimeMillis() / 1000}")
                }
            }
            if (headers.isNotEmpty()) cookies.save(headers)
        }
    }

    suspend fun bootstrapAnonymous(): UserProfile? = lock.withLock {
        warmDevice()
        nav()
    }

    private suspend fun spaceGet(
        mid: Long, path: String, vararg params: Pair<String, Any>, signed: Boolean = false,
    ): JsonElement {
        val generation = lock.withLock {
            warmDevice()
            spaceGeneration
        }
        suspend fun request() = get(path, "mid" to mid, *params, signed = signed, spaceMid = mid)
        return try {
            request()
        } catch (e: BiliApiException) {
            val refreshDevice = e.code == 412 || e.code == -412 || e.code == -352
            val rejectedSignature = signed && e.code == -403
            if (!refreshDevice && !rejectedSignature) throw e
            delay(350)
            lock.withLock {
                // A concurrent card/list rejection can reuse the same refreshed session.
                if (!refreshDevice || generation == spaceGeneration) {
                    if (refreshDevice) warmDevice(force = true)
                    cached = null
                    nav()
                    if (signed && cached == null) throw BiliApiException(-1, "未获取到签名参数")
                    if (refreshDevice) spaceGeneration++
                }
            }
            request()
        }
    }

    suspend fun generateQrCode(): QrLoginState {
        val data = get(QR + "generate").obj()
        val key = data.s("qrcode_key")
        val url = data.s("url")
        if (key.isBlank() || url.isBlank()) throw BiliApiException(-1, "二维码生成失败")
        return QrLoginState(true, QrLoginStatus.WAITING_SCAN, url, key)
    }

    suspend fun pollQrCode(qrcodeKey: String): QrLoginStatus {
        val url = (QR + "poll").toHttpUrl().newBuilder().addQueryParameter("qrcode_key", qrcodeKey).build()
        val (status, headers) = execute(Request.Builder().url(url).build()) {
            val data = BiliApiParser.data(it.body!!.string()).obj()
            val status = when (data.s("code")) {
                "86101" -> QrLoginStatus.WAITING_SCAN
                "86090" -> QrLoginStatus.SCANNED_CONFIRM
                "86038" -> QrLoginStatus.EXPIRED
                "0" -> QrLoginStatus.SUCCESS
                else -> throw BiliApiException(-1, data.s("message").ifBlank { "扫码失败" })
            }
            status to it.headers("Set-Cookie")
        }
        if (status == QrLoginStatus.SUCCESS) {
            currentCoroutineContext().ensureActive()
            if ("SESSDATA" !in BiliCookies.merge(emptyMap(), headers)) throw BiliApiException(-1, "登录信息缺失")
            cookies.save(headers)
            invalidateReadCache()
        }
        return status
    }

    suspend fun fetchRecommend(freshIdx: Int = 1) = BiliApiParser.cards(
        get("web-interface/wbi/index/top/feed/rcmd", "fresh_idx" to freshIdx,
            "fresh_idx_1h" to freshIdx, "ps" to 20, "feed_version" to "V8", signed = true).obj()["item"]
    )

    suspend fun fetchPopular(page: Int = 1) = BiliApiParser.cards(
        get("web-interface/popular", "pn" to page, "ps" to 20).obj()["list"]
    )

    suspend fun fetchHotKeywords(forceRefresh: Boolean = false): List<String> {
        syncAccountCache()
        return readCache.getHotKeywords(forceRefresh) {
            get("web-interface/wbi/search/square", "limit" to 10, signed = true)
                .obj()["trending"].obj()["list"].array().map { it.obj().s("keyword", "show_name") }
                .filter(String::isNotBlank)
        }
    }

    suspend fun fetchSearchSuggestions(term: String): List<String> {
        if (term.isBlank()) return emptyList()
        val url = "https://s.search.bilibili.com/main/suggest".toHttpUrl().newBuilder()
            .addQueryParameter("term", term.trim()).addQueryParameter("main_ver", "v1").build()
        return execute(Request.Builder().url(url).build()) { suggestions(it.body!!.string()) }
    }

    suspend fun fetchRanking(category: VideoCategory) = BiliApiParser.cards(
        get("web-interface/ranking/v2", "rid" to category.rid, "type" to "all").obj()["list"]
    )

    suspend fun fetchUpProfile(mid: Long, forceRefresh: Boolean = false): UpSpaceProfile? {
        syncAccountCache()
        return readCache.getUpProfile(mid, forceRefresh) {
            optional {
                // Keep the normal Bilibili login headers for the viewer-specific following flag.
                withTimeoutOrNull(3_000) {
                    BiliApiParser.upProfile(mid, spaceGet(mid, "web-interface/card", "photo" to false).obj())
                }
            }
        }
    }

    suspend fun fetchUpSpace(
        mid: Long, page: Int = 1, keyword: String = "", order: UpSpaceOrder = UpSpaceOrder.PUBDATE,
    ) = BiliApiParser.cards(
        spaceGet(mid, "space/wbi/arc/search", "pn" to page, "ps" to 30,
            "order" to order.apiValue,
            "platform" to "web",
            "web_location" to "1550101",
            "dm_img_list" to "[]",
            "dm_img_str" to "V2ViR0wgMS4wIChPcGVuR0wgRVMgMi4wIENocm9taXVtKQ",
            "dm_cover_img_str" to "QU5HTEUgKE5WSURJQSwgTlZJRElBIEdlRm9yY2UgUlRYIDMwOTAgRGlyZWN0M0QxMSB2c181XzAgcHNfNV8wLCBEM0QxMSlHb29nbGUgSW5jLiAoTlZJRElBKQ",
            "dm_img_inter" to """{"ds":[],"wh":[0,0,0],"of":[0,0,0]}""",
            *if (keyword.isNotBlank()) arrayOf("keyword" to keyword.trim()) else emptyArray(),
            signed = true).obj()["list"].obj()["vlist"]
    )

    suspend fun fetchUpVideos(mid: Long, page: Int = 1, keyword: String = "") = fetchUpSpace(mid, page, keyword)

    suspend fun searchVideos(
        keyword: String, page: Int = 1, order: SearchOrder = SearchOrder.TOTALRANK,
        duration: SearchDuration = SearchDuration.ALL,
    ) = BiliApiParser.cards(
        get("web-interface/wbi/search/type", "search_type" to "video", "keyword" to keyword,
            "page" to page, "order" to order.name.lowercase(), "duration" to duration.apiValue, signed = true).obj()["result"]
    )

    suspend fun fetchDynamicVideos(offset: String = ""): DynamicPage {
        val data = get("polymer/web-dynamic/v1/feed/all", "type" to "video", "offset" to offset).obj()
        return DynamicPage(BiliApiParser.cards(data["items"]), data.s("offset").takeUnless {
            data.s("has_more") in listOf("0", "false")
        }.orEmpty())
    }

    suspend fun fetchHistory(max: Long = 0, viewAt: Long = 0): HistoryPage {
        val data = get("web-interface/history/cursor", "type" to "archive", "max" to max,
            "view_at" to viewAt, "business" to "archive").obj()
        val cursor = data["cursor"].obj()
        return HistoryPage(BiliApiParser.cards(data["list"]), cursor.n("max"), cursor.n("view_at"))
    }

    suspend fun fetchWatchLater() = BiliApiParser.cards(get("v2/history/toview").obj()["list"])

    suspend fun fetchFollowings(mid: Long, page: Int = 1): List<FollowedUploader> = BiliApiParser.followings(
        get("relation/followings", "vmid" to mid, "pn" to page, "ps" to 30, "order" to "desc").obj()
    )

    suspend fun fetchFavoriteFolders(mid: Long, forceRefresh: Boolean = false): List<FavoriteFolder> {
        syncAccountCache()
        return readCache.getFavoriteFolders(mid, forceRefresh) {
            BiliApiParser.favoriteFolders(
                get("v3/fav/folder/created/list-all", "up_mid" to mid).obj()
            )
        }
    }

    suspend fun fetchFavoritePickerFolders(aid: Long, mid: Long): List<FavoriteFolderOption> =
        BiliApiParser.favoritePickerFolders(
            get("v3/fav/folder/created/list-all", "up_mid" to mid, "rid" to aid, "type" to 2).obj()
        )

    suspend fun updateVideoFavorites(aid: Long, addIds: Collection<Long>, delIds: Collection<Long>) {
        if (addIds.isEmpty() && delIds.isEmpty()) return
        val fields = buildList {
            if (addIds.isNotEmpty()) add("add_media_ids" to addIds.joinToString(","))
            if (delIds.isNotEmpty()) add("del_media_ids" to delIds.joinToString(","))
        }
        try {
            post("v3/fav/resource/deal", "rid" to aid, "type" to 2, *fields.toTypedArray())
        } finally {
            readCache.invalidateAllFavoriteFolders()
            readCache.invalidateVideoDetailByAid(aid)
        }
    }

    suspend fun fetchFavoriteFolderItems(mediaId: Long, pn: Int = 1, ps: Int = 20) =
        BiliApiParser.favoriteFolderItems(
            get("v3/fav/resource/list", "media_id" to mediaId, "pn" to pn, "ps" to ps).obj()
        )

    suspend fun fetchFavFolders(mid: Long, forceRefresh: Boolean = false) =
        fetchFavoriteFolders(mid, forceRefresh)
    suspend fun fetchFavResources(mediaId: Long, page: Int = 1) = fetchFavoriteFolderItems(mediaId, page)

    suspend fun fetchVideoDetail(bvid: String, forceRefresh: Boolean = false): VideoDetail {
        syncAccountCache()
        return readCache.getVideoDetail(bvid, forceRefresh) {
            BiliApiParser.detail(get("web-interface/view", "bvid" to bvid).obj())
        }
    }

    suspend fun fetchVideoTags(bvid: String): List<String> = optional {
        val url = (API + "web-interface/view/detail/tag").toHttpUrl().newBuilder()
            .addQueryParameter("bvid", bvid).build()
        val request = Request.Builder().url(url).tag(AnonymousRequest::class.java, AnonymousRequest).build()
        withTimeoutOrNull(3000) {
            execute(request, community) { BiliApiParser.tags(BiliApiParser.data(it.body!!.string())) }
        }
    }.orEmpty()

    suspend fun fetchRelated(bvid: String) =
        BiliApiParser.cards(get("web-interface/archive/related", "bvid" to bvid))

    suspend fun fetchPlayUrl(bvid: String, cid: Long, qn: Int): PlayStreamInfo {
        suspend fun request(fnval: Int) = BiliApiParser.streams(
            get("player/wbi/playurl", "bvid" to bvid, "cid" to cid, "qn" to qn, "fnval" to fnval,
                "fnver" to 0, "fourk" to 1, signed = true).obj(), bvid, cid,
        )
        val info = request(4048)
        if (info.videoStreams.isNotEmpty() || info.fallbackMp4Url != null) return info
        return request(1).also {
            if (it.fallbackMp4Url == null && it.videoStreams.isEmpty()) throw BiliApiException(-1, "没有可用播放源")
        }
    }

    suspend fun fetchVideoshot(bvid: String, cid: Long): VideoshotInfo? = optional {
        videoshot(get("player/videoshot", "bvid" to bvid, "cid" to cid, "index" to 1).obj())
    }

    internal suspend fun fetchPlayerMetadata(bvid: String, cid: Long) = BiliApiParser.playerMetadata(
        get("player/wbi/v2", "bvid" to bvid, "cid" to cid, signed = true).obj(), cid
    )

    suspend fun fetchSubtitles(bvid: String, cid: Long) = fetchSubtitles(fetchPlayerMetadata(bvid, cid).subtitleUrls)

    internal suspend fun fetchSubtitles(tracks: List<HttpUrl>): List<SubtitleCue> {
        if (tracks.isEmpty()) return emptyList()
        var lastFailure: Exception? = null
        var anySucceeded = false
        for (url in tracks.take(3)) {
            try {
                val cues = execute(Request.Builder().url(url).build()) { subtitleCues(it.body!!.string()) }
                anySucceeded = true
                if (cues.isNotEmpty()) return cues
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastFailure = e
            }
        }
        if (!anySucceeded && lastFailure != null) throw lastFailure
        return emptyList()
    }

    suspend fun fetchSponsorSegments(bvid: String, cid: Long): List<SponsorSegment> = optional {
        val url = "https://bsbsb.top/api/skipSegments".toHttpUrl().newBuilder()
            .addQueryParameter("videoID", bvid).build()
        withTimeoutOrNull(3000) {
            execute(Request.Builder().url(url).build(), community) { sponsorSegments(it.body!!.string(), cid) }
        }
    }.orEmpty()

    private suspend fun <T> optional(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    suspend fun fetchRelation(bvid: String) = relation(get("web-interface/archive/relation", "bvid" to bvid).obj())

    suspend fun toggleDefaultFavorite(aid: Long, mid: Long, favorited: Boolean): Boolean {
        val folders = get("v3/fav/folder/created/list-all", "up_mid" to mid, "rid" to aid, "type" to 2)
            .obj()["list"].array().map { it.obj() }.filter { it.n("id") > 0 }
        val folder = folders.firstOrNull { it.flag("is_default") || it.s("title") == "默认收藏夹" }
            ?: folders.firstOrNull() ?: throw BiliApiException(-1, "未找到默认收藏夹")
        // Archive relation covers all folders. A video may only be in a custom folder.
        val add = if ("fav_state" in folder) !folder.flag("fav_state") else !favorited
        try {
            post("v3/fav/resource/deal", "rid" to aid, "type" to 2,
                (if (add) "add_media_ids" else "del_media_ids") to folder.n("id"))
        } finally {
            readCache.invalidateFavoriteFolders(mid)
            readCache.invalidateVideoDetailByAid(aid)
        }
        return add
    }

    suspend fun followUp(mid: Long, follow: Boolean) {
        try {
            post("relation/modify", "fid" to mid, "act" to if (follow) 1 else 2, "re_src" to 11)
        } finally {
            readCache.invalidateUpProfile(mid)
        }
    }

    suspend fun fetchDanmaku(cid: Long) =
        execute(Request.Builder().url("https://comment.bilibili.com/$cid.xml").build()) {
            DanmakuXmlParser.parse(it.body!!.bytes())
        }

    suspend fun fetchHighEnergyGraph(bvid: String, cid: Long): List<Float> = optional {
        val url = "https://bvc.bilivideo.com/pbp/data".toHttpUrl().newBuilder()
            .addQueryParameter("bvid", bvid).addQueryParameter("cid", cid.toString()).build()
        execute(Request.Builder().url(url).build(), community) {
            HighEnergyCurve.fromPbp(org.json.JSONObject(it.body!!.string()))
        }
    }.orEmpty()

    suspend fun postDanmaku(cid: Long, progressMs: Long, message: String, mode: DanmakuMode, colorRgb: Int) {
        val code = when (mode) {
            DanmakuMode.SCROLL -> 1
            DanmakuMode.BOTTOM -> 4
            DanmakuMode.TOP -> 5
        }
        post("v2/dm/post", "type" to 1, "oid" to cid, "msg" to message.trim(),
            "progress" to progressMs.coerceAtLeast(0), "mode" to code, "fontsize" to 25,
            "color" to (colorRgb and 0xFFFFFF), "pool" to 0, "rnd" to System.currentTimeMillis() * 1000)
    }

    suspend fun fetchComments(aid: Long, next: Int = 0) = fetchCommentsPage(aid, next).items

    suspend fun fetchCommentsPage(aid: Long, next: Int = 0, mode: CommentSortMode = CommentSortMode.HOT): CommentPage =
        BiliApiParser.commentPage(
            get("v2/reply/wbi/main", "oid" to aid, "type" to 1, "mode" to mode.apiMode, "next" to next, signed = true).obj()
        )

    suspend fun fetchCommentReplies(aid: Long, rootRpid: Long, page: Int = 1): CommentReplyPage =
        BiliApiParser.commentReplyPage(
            get("v2/reply/reply", "oid" to aid, "type" to 1, "root" to rootRpid, "pn" to page, "ps" to 10).obj(), page
        )

    suspend fun likeComment(aid: Long, rpid: Long, like: Boolean) =
        post("v2/reply/action", "oid" to aid, "type" to 1, "rpid" to rpid, "action" to if (like) 1 else 0)

    suspend fun postComment(aid: Long, message: String, rootRpid: Long? = null): CommentItem? {
        val thread = if (rootRpid == null) emptyArray() else arrayOf("root" to rootRpid, "parent" to rootRpid)
        val data = postData("v2/reply/add", "oid" to aid, "type" to 1, "message" to message.trim(), *thread)
        return BiliApiParser.postedComment(data.obj())
    }

    private suspend fun post(path: String, vararg params: Pair<String, Any>) {
        postData(path, *params)
    }

    private suspend fun postData(path: String, vararg params: Pair<String, Any>): JsonElement {
        val csrf = cookies.csrf.ifBlank { throw BiliApiException(-101, "请先登录") }
        val form = FormBody.Builder().add("csrf", csrf).apply {
            params.forEach { (key, value) -> add(key, value.toString()) }
        }.build()
        return execute(Request.Builder().url(API + path).post(form).build()) {
            BiliApiParser.data(it.body!!.string())
        }
    }

    suspend fun likeVideo(bvid: String, like: Boolean) {
        try {
            post("web-interface/archive/like", "bvid" to bvid, "like" to if (like) 1 else 2)
        } finally {
            readCache.invalidateVideoDetail(bvid)
        }
    }

    suspend fun giveCoin(bvid: String, multiply: Int = 1) {
        require(multiply in 1..2)
        try {
            post("web-interface/coin/add", "bvid" to bvid, "multiply" to multiply)
        } finally {
            readCache.invalidateVideoDetail(bvid)
        }
    }

    suspend fun addToWatchLater(bvid: String) = post("v2/history/toview/add", "bvid" to bvid)
    suspend fun removeFromWatchLater(aid: Long) = post("v2/history/toview/del", "aid" to aid)
    suspend fun clearWatchedFromWatchLater() = post("v2/history/toview/del", "viewed" to true)
    suspend fun removeHistoryItem(aid: Long) = post("v2/history/delete", "kid" to "archive_$aid")
    suspend fun tripleVideo(bvid: String) {
        try {
            post("web-interface/archive/like/triple", "bvid" to bvid)
        } finally {
            readCache.invalidateVideoDetail(bvid)
            readCache.invalidateAllFavoriteFolders()
        }
    }

    suspend fun reportHeartbeat(aid: Long, cid: Long, playedTimeSec: Long) =
        post("click-interface/web/heartbeat", "aid" to aid, "cid" to cid, "played_time" to playedTimeSec,
            "type" to 3, "play_type" to 0)
}
