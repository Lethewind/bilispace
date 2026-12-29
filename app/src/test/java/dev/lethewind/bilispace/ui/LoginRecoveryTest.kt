package dev.lethewind.bilispace.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.core.view.descendants
import dev.lethewind.bilispace.model.QrLoginState
import dev.lethewind.bilispace.model.QrLoginStatus
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1360dp-h765dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoginRecoveryTest : VisualWindowTest() {
    // Exercise the real configuration and client callbacks without sending a request.
    private open class OfflineWebView(context: Context) : WebView(context) {
        var loads = 0
        override fun loadUrl(url: String) {
            loads++
        }
    }

    private val code = QrLoginState(true, QrLoginStatus.WAITING_SCAN, "offline-code", "session")
    private var login by mutableStateOf(QrLoginState(visible = true))
    private var method by mutableStateOf(UiLoginMethod.WEB_LOGIN)
    private var refreshes = 0

    private fun select(next: UiLoginMethod) {
        method = next
        login = if (next == UiLoginMethod.WEB_LOGIN) QrLoginState(visible = true) else code
    }

    private fun dialog(
        create: (Context) -> WebView = ::OfflineWebView,
        render: (String) -> ImageBitmap? = { generateBiliQrBitmap(it) },
        verify: () -> Unit,
    ) = window({
        CompositionLocalProvider(LocalLoginWebViewFactory provides create, LocalLoginQrRenderer provides render) {
            BiliSpatialTheme(UiAppearanceMode.LIGHT) {
                QrLoginModal(
                    state = login, onRefresh = { refreshes++ }, onDismiss = {},
                    loginMethod = method, onLoginMethodChange = ::select,
                    lanCompanionUrl = "http://phone.invalid",
                )
            }
        }
    }, verify)

    private fun browser() = view.descendants.filterIsInstance<OfflineWebView>().single()

    private fun assertWebFailure() {
        text("网页登录失败")
        icon("重试网页登录")
        assertTrue(view.descendants.none { it is WebView })
        assertTrue(nodes.none { it.describes("加载中") })
        UiLoginMethod.entries.forEach { text(it.label) }
    }

    private fun retry(): OfflineWebView {
        assertWebFailure()
        tap("重试")
        assertEquals(1, refreshes)
        assertTrue(texts("网页登录失败").isEmpty())
        return browser().also { assertEquals(1, it.loads) }
    }

    private fun request(mainFrame: Boolean) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse("https://login.invalid/page")
        override fun isForMainFrame() = mainFrame
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    private fun awaitImage(condition: () -> Boolean) {
        // The QR renderer runs on Dispatchers.Default, outside the test frame clock.
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!condition() && System.nanoTime() < deadline) {
            Thread.sleep(10)
            settle(32)
        }
        assertTrue("QR rendering did not settle", condition())
    }

    @Test fun missingWebViewKeepsPhoneAndHeadsetTabsAvailable() {
        var attempts = 0
        dialog(create = { context ->
            if (++attempts == 1) throw UnsatisfiedLinkError("missing provider")
            OfflineWebView(context)
        }) {
            assertWebFailure()
            tap(UiLoginMethod.LAN_COMPANION.label)
            text("用手机浏览器打开这个地址")
            tap(UiLoginMethod.HEADSET_QR.label)
            awaitImage { nodes.any { it.describes("登录二维码") } }
            assertEquals(1, attempts)
            tap(UiLoginMethod.WEB_LOGIN.label)
            assertEquals(1, browser().loads)
            assertEquals(2, attempts)
            assertEquals(0, refreshes)
        }
    }

    @Test fun configurationFailureReleasesPartialViewAndAllowsRetry() {
        var broken: WebView? = null
        dialog(create = { context ->
            if (broken == null) object : OfflineWebView(context) {
                override fun getSettings(): WebSettings = error("settings unavailable")
                override fun stopLoading() = error("not initialized")
            }.also { broken = it } else OfflineWebView(context)
        }) {
            assertTrue(shadowOf(requireNotNull(broken)).wasDestroyCalled())
            assertNotSame(broken, retry())
        }
    }

    @Test fun synchronousLoadFailureAllowsRetryAfterCookieRemoval() {
        var loadAttempts = 0
        dialog(create = { context ->
            object : OfflineWebView(context) {
                override fun loadUrl(url: String) {
                    super.loadUrl(url)
                    if (++loadAttempts == 1) error("load failed")
                }
            }
        }) {
            retry()
            assertEquals(2, loadAttempts)
        }
    }

    @Test fun mainFrameNetworkFailureIgnoresSubresourcesAndLateCallbacks() = dialog {
        val old = browser()
        val client = old.webViewClient
        client.onReceivedError(old, request(false), null)
        settle()
        assertSame(old, browser())
        client.onReceivedError(old, request(true), null)
        client.onPageFinished(old, "about:blank")
        settle()
        assertTrue(shadowOf(old).wasDestroyCalled())
        val replacement = retry()
        client.onReceivedError(old, request(true), null)
        replacement.webViewClient.onPageFinished(replacement, "about:blank")
        settle()
        assertSame(replacement, browser())
        assertTrue(nodes.none { it.describes("加载中") })
    }

    @Test fun onlyMainFrameHttpErrorsReplaceTheBrowser() = dialog {
        val web = browser()
        val response = WebResourceResponse("text/plain", "UTF-8", 503, "Unavailable", emptyMap(), null)
        web.webViewClient.onReceivedHttpError(web, request(false), response)
        settle()
        assertSame(web, browser())
        web.webViewClient.onReceivedHttpError(web, request(true), response)
        settle()
        assertNotSame(web, retry())
    }

    @Suppress("DEPRECATION")
    @Test fun certificateErrorsAreCancelledAndMainPageCanRetry() = dialog {
        val web = browser()
        val url = request(true).url.toString()
        val certificate = SslCertificate("CN=test", "CN=test", Date(0), Date(1))
        fun reject(failedUrl: String) {
            val handler = Shadow.newInstanceOf(SslErrorHandler::class.java)
            web.webViewClient.onReceivedSslError(web, handler, SslError(SslError.SSL_UNTRUSTED, certificate, failedUrl))
            assertTrue(shadowOf(handler).wasCancelCalled())
            assertFalse(shadowOf(handler).wasProceedCalled())
            settle()
        }
        web.webViewClient.onPageStarted(web, url, null)
        reject("$url/image")
        assertSame(web, browser())
        reject(url)
        assertNotSame(web, retry())
    }

    @Suppress("DEPRECATION")
    @Test fun rendererExitRetiresTheDeadBrowser() = dialog {
        val web = browser()
        val detail = object : RenderProcessGoneDetail() {
            override fun didCrash() = true
            override fun rendererPriorityAtExit() = WebView.RENDERER_PRIORITY_BOUND
        }
        assertTrue(web.webViewClient.onRenderProcessGone(web, detail))
        settle()
        assertTrue(shadowOf(web).wasDestroyCalled())
        assertNotSame(web, retry())
    }

    @Test fun failedQrImageRebuildsTheSameCodeWithoutRestartingLogin() {
        val attempts = CopyOnWriteArrayList<String>()
        select(UiLoginMethod.HEADSET_QR)
        dialog(render = { content ->
            attempts.add(content)
            // An invalid size makes the real encoder fail on the first render only.
            if (attempts.size == 1) generateBiliQrBitmap(content, sizePx = -1) else generateBiliQrBitmap(content)
        }) {
            awaitImage { texts("重新生成图片").isNotEmpty() }
            text("二维码图片生成失败")
            assertTrue(nodes.none { it.describes("加载中") || it.describes("登录二维码") })
            assertTrue(texts("打开哔哩哔哩 App → 右上角「扫一扫」").isEmpty())
            tap("重新生成图片")
            awaitImage { nodes.any { it.describes("登录二维码") } }
            text("打开哔哩哔哩 App → 右上角「扫一扫」")
            assertTrue(texts("二维码图片生成失败").isEmpty())
            assertEquals(listOf(code.qrUrl, code.qrUrl), attempts)
            assertEquals(0, refreshes)
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w698dp-h393dp-land-mdpi")
    fun expiredOrMissingQrDataRequiresRefreshInsteadOfRebuilding() {
        select(UiLoginMethod.HEADSET_QR)
        dialog(render = { null }) {
            awaitImage { texts("重新生成图片").isNotEmpty() }
            tap(UiLoginMethod.LAN_COMPANION.label)
            text("用手机浏览器打开这个地址")
            tap(UiLoginMethod.HEADSET_QR.label)
            awaitImage { texts("重新生成图片").isNotEmpty() }
            login = code.copy(status = QrLoginStatus.EXPIRED)
            settle()
            assertTrue(texts("重新生成图片").isEmpty())
            tap("刷新二维码")
            assertEquals(1, refreshes)
            login = code.copy(qrUrl = "")
            settle()
            text("获取二维码失败")
            assertTrue(nodes.none { it.describes("加载中") })
            tap("重新获取")
            assertEquals(2, refreshes)
        }
    }
}
