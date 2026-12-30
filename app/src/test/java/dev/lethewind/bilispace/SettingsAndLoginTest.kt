package dev.lethewind.bilispace

import dev.lethewind.bilispace.api.*
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.player.isLoginOrigin
import dev.lethewind.bilispace.state.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsAndLoginTest {
    private var stored: String? = null
    private fun store() = BiliSettingsStore({ stored }, { stored = it })

    @Test fun spatialDanmakuRoundTripsAndMigratesTheLegacyCurveSwitch() {
        assertEquals(SpatialDanmakuMode.RIBBONS, store().load().danmakuSettings.spatialMode)
        for (curved in listOf(false, true)) {
            stored = """{"danmakuSettings":{"curved":$curved,"opacity":0.55}}"""
            val legacy = store().load().newPlayer().danmakuSettings
            assertEquals(if (curved) SpatialDanmakuMode.RIBBONS else SpatialDanmakuMode.FLAT, legacy.spatialMode)
            for (mode in SpatialDanmakuMode.entries) {
                val style = legacy.withSpatialMode(mode)
                store().save(AppSettings(danmakuSettings = style))
                val restored = store().load().newPlayer().danmakuSettings
                assertEquals(mode, restored.spatialMode)
                assertEquals(0.55f, restored.opacity)
                assertEquals(mode != SpatialDanmakuMode.FLAT, restored.curved)
                assertTrue(restored.enabled)
                if (restored.curved) assertEquals(mode, restored.copy(curved = false).copy(curved = true).spatialMode)
            }
        }
    }

    @Test fun firstLaunchUsesEmbeddedAndProductDefaults() {
        val settings = store().load()
        assertEquals(AppearanceMode.DARK, settings.appearanceMode)
        assertEquals(4, settings.gridColumns)
        assertTrue(settings.autoPlayNextPart && settings.preferHevc)
        val player = settings.newPlayer()
        assertTrue(player.inMainWindow && player.isOpen && player.loading)
        assertEquals(80, player.selectedQn)
        assertEquals(1f, player.playbackSpeed)
        assertTrue(player.subtitlesEnabled && player.sponsorBlockEnabled)
        assertFalse(MainBrowseUiState().settingsOpen)
    }

    @Test fun preferencesRoundTripAndInitializeDetachedCinema() {
        for (columns in 3..5) for (mode in AppearanceMode.entries) {
            val settings = AppSettings(mode, columns, true, 116, false, false, 1.75f,
                DanmakuSettings(false, 0.3f, 1.5f, 0.25f, 1.35f, false, false, 16), false, false)
            store().save(settings)
            assertEquals(settings, store().load())
            val player = store().load().newPlayer()
            assertEquals(116, player.selectedQn)
            assertEquals(1.75f, player.playbackSpeed)
            assertEquals(settings.danmakuSettings, player.danmakuSettings)
            assertFalse(player.inMainWindow || player.subtitlesEnabled || player.sponsorBlockEnabled)
        }
    }

    @Test fun oldFollowSystemDefaultMovesToSmokedGlassOnce() {
        // 1.1 wrote its default out with every save, so SYSTEM without a marker was not a choice.
        stored = """{"appearanceMode":"SYSTEM","gridColumns":5}"""
        assertEquals(AppSettings(AppearanceMode.DARK, 5), store().load())
        // An explicit light choice survives the upgrade.
        stored = """{"appearanceMode":"LIGHT"}"""
        assertEquals(AppearanceMode.LIGHT, store().load().appearanceMode)
        // Following the system stays available from now on.
        store().save(AppSettings(AppearanceMode.SYSTEM))
        assertEquals(AppearanceMode.SYSTEM, store().load().appearanceMode)
    }

    @Test fun invalidAndFutureSettingsHaveSafeDefaults() {
        stored = "broken"
        assertEquals(AppSettings(), store().load())
        stored = """{"future":42,"gridColumns":99,"defaultSpeed":0,"appearanceMode":"UNKNOWN","preferHevc":false}"""
        assertEquals(AppSettings(preferHevc = false), store().load())
        store().save(AppSettings(defaultSpeed = Float.NaN, defaultQualityQn = -1))
        assertEquals(AppSettings(), store().load())
    }

    @Test fun webLoginOnlyAcceptsExpectedOrigins() {
        assertTrue(isLoginOrigin("https://passport.bilibili.com/login"))
        assertTrue(isLoginOrigin("https://www.bilibili.com/"))
        assertFalse(isLoginOrigin("https://passport.bilibili.com.example.com"))
        assertFalse(isLoginOrigin("http://www.bilibili.com"))
        assertFalse(isLoginOrigin("file:///test"))
    }

    @Test fun importsOnlyAccountCookiesAndPreservesDevice() {
        var saved = emptyMap<String, String>()
        val cookies = BiliCookieStore(mapOf("buvid3" to "original")) { saved = it }
        assertFalse(cookies.importWebLogin("SESSDATA=partial"))
        assertFalse(cookies.importWebLogin("SESSDATA=bad\r\n; bili_jct=fake"))
        assertTrue(saved.isEmpty())
        assertTrue(cookies.importWebLogin("SESSDATA=a=b; bili_jct=b; DedeUserID=123; DedeUserID__ckMd5=c; extra=z; buvid3=new"))
        assertEquals(setOf("buvid3", "SESSDATA", "bili_jct", "DedeUserID", "DedeUserID__ckMd5"), saved.keys)
        assertEquals("original", saved["buvid3"])
        assertEquals("a=b", saved["SESSDATA"])
    }

    @Test fun loginCommitsOnlyAfterProfileValidationAndIgnoresDismissedBrowser() = runBlocking {
        val state = MutableStateFlow(MainBrowseUiState())
        val cookies = BiliCookieStore(emptyMap()) {}
        var accepted = false
        var signedIn = 0L
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val body = """{"code":0,"data":{"isLogin":$accepted,"mid":9,"uname":"test"}}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("ok").body(body.toResponseBody()).build()
        }.build()
        val login = LoginSession(this, state, cookies, { error("web must not start LAN") },
            { BiliApiClient(it, http) }, { signedIn = it.mid })
        val header = "SESSDATA=fake; bili_jct=example"
        login.select(LoginMethod.WEB_LOGIN)
        login.dismiss()
        login.webLogin(header)
        assertFalse(state.value.qrLogin.visible)
        login.select(LoginMethod.WEB_LOGIN)
        login.webLogin("SESSDATA=partial")
        coroutineContext.job.children.toList().joinAll()
        assertEquals(QrLoginStatus.ERROR, state.value.qrLogin.status)
        assertTrue(state.value.qrLogin.message.contains("凭证不完整"))
        assertTrue(cookies.header().isBlank())
        login.webLogin(header)
        coroutineContext.job.children.toList().joinAll()
        assertTrue(state.value.qrLogin.message.contains("验证失败"))
        assertTrue(cookies.header().isBlank())
        assertEquals(QrLoginStatus.ERROR, state.value.qrLogin.status)
        accepted = true
        login.select(LoginMethod.WEB_LOGIN)
        login.webLogin(header)
        coroutineContext.job.children.toList().joinAll()
        assertEquals(9L, signedIn)
        assertEquals("example", cookies.csrf)
    }

    @Test fun webNetworkFailureLeavesPreviousAccountAndOffersRetry() = runBlocking {
        val state = MutableStateFlow(MainBrowseUiState())
        val cookies = BiliCookieStore(mapOf("SESSDATA" to "previous")) {}
        val http = OkHttpClient.Builder().addInterceptor { throw java.io.IOException("private") }.build()
        val login = LoginSession(this, state, cookies, { error("unexpected LAN server") },
            { BiliApiClient(it, http) }, { error("unexpected sign in") })
        login.select(LoginMethod.WEB_LOGIN)
        login.webLogin("SESSDATA=fake; bili_jct=example")
        coroutineContext.job.children.toList().joinAll()
        assertEquals(QrLoginStatus.ERROR, state.value.qrLogin.status)
        assertTrue(state.value.qrLogin.message.contains("网络"))
        assertFalse(state.value.qrLogin.message.contains("private"))
        assertEquals("SESSDATA=previous", cookies.header())
    }

    @Test fun suggestionsWait250msCancelStaleInputAndClearOnSubmit() = runTest {
        val requests = mutableListOf<String>()
        var output = emptyList<String>()
        val suggestions = SearchSuggestions(this, { requests.add(it); listOf(it) }, { output = it })
        suggestions.update("a")
        advanceTimeBy(249)
        suggestions.update(" ab ")
        advanceTimeBy(249)
        assertTrue(requests.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("ab"), output)
        suggestions.update("")
        assertTrue(output.isEmpty())
        suggestions.update("abc")
        suggestions.cancel()
        advanceUntilIdle()
        assertEquals(listOf("ab"), requests)
    }

    @Test fun switchingHostsOnlyOpensAndClosesOneDetachedWindow() {
        val actions = mutableListOf<String>()
        val windows = PlayerWindows({ actions.add("open") }, { actions.add("close") })
        val embedded = AppSettings().newPlayer().copy(positionMs = 12_345)
        windows.sync(embedded)
        assertTrue(actions.isEmpty())
        val detached = embedded.copy(inMainWindow = false)
        windows.sync(detached)
        windows.sync(detached.copy(loading = false))
        windows.sync(embedded)
        windows.sync(PlayerUiState())
        assertEquals(listOf("open", "close"), actions)
        windows.sync(detached)
        windows.disposed()
        windows.sync(PlayerUiState())
        assertEquals(listOf("open", "close", "open"), actions)
    }

    @Test fun failedWindowOpenCanRetryWithoutClosingMainWindow() {
        var opens = 0
        val windows = PlayerWindows({ check(++opens > 1) }, { error("unexpected close") })
        val player = AppSettings(detachedPlayerWindow = true).newPlayer()
        assertTrue(runCatching { windows.sync(player) }.isFailure)
        windows.sync(PlayerUiState())
        windows.sync(player)
        assertEquals(2, opens)
    }

    @Test fun autoplayHonorsPreferenceAndEndOfList() {
        val detail = BiliApiParser.detail(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"bvid":"BV1","title":"系列","pages":[{"cid":1},{"cid":2}]}"""
        ).obj())
        val player = PlayerUiState(detail = detail)
        assertEquals(1, player.nextPart(AppSettings()))
        assertNull(player.nextPart(AppSettings(autoPlayNextPart = false)))
        assertNull(player.copy(currentPartIndex = 1).nextPart(AppSettings()))
    }

    @Test fun switchingLoginMethodReleasesOnlyLanListener() = runBlocking {
        var starts = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val body = """{"code":0,"data":{"qrcode_key":"test","url":"https://passport.bilibili.com/login"}}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("ok").body(body.toResponseBody()).build()
        }.build()
        val state = MutableStateFlow(MainBrowseUiState())
        val login = LoginSession(this, state, BiliCookieStore(emptyMap()) {}, {
            starts++
            LanLoginCompanionServer {
                WifiSubnet(java.net.InetAddress.getByName("127.0.0.1") as java.net.Inet4Address, 8)
            }
        }, { BiliApiClient(it, http) }, { error("unexpected login") })
        login.select(LoginMethod.HEADSET_QR)
        withTimeout(3000) { while (state.value.qrLogin.qrUrl.isEmpty()) delay(10) }
        assertEquals(0, starts)
        login.select(LoginMethod.LAN_COMPANION)
        withTimeout(3000) { while (state.value.qrLogin.lanUrl.isEmpty()) delay(10) }
        val uri = java.net.URI(state.value.qrLogin.lanUrl)
        assertEquals(1, starts)
        login.select(LoginMethod.WEB_LOGIN)
        coroutineContext.job.children.toList().joinAll()
        assertEquals(LoginMethod.WEB_LOGIN, state.value.qrLogin.method)
        assertTrue(state.value.qrLogin.lanUrl.isEmpty())
        assertTrue(runCatching { java.net.Socket(uri.host, uri.port).close() }.isFailure)
        login.dismiss()
        assertFalse(state.value.qrLogin.visible)
    }

    @Test fun diagnosticsNeverIncludeExceptionMessageOrCause() {
        val failure = java.io.IOException("private URL", IllegalArgumentException("sensitive"))
        assertEquals("request error=IOException", diagnosticLine("request", failure))
    }
}
