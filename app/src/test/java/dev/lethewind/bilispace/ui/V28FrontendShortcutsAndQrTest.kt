package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import android.view.KeyEvent.*
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.CompanionTab
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.model.QrLoginState
import dev.lethewind.bilispace.model.QrLoginStatus
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val DEFAULT = "zh-rCN-w1360dp-h765dp-land-mdpi"
private const val NARROW = "zh-rCN-w600dp-h500dp-land-mdpi"
private const val PORTRAIT = "zh-rCN-w600dp-h800dp-port-mdpi"
private const val SHORT = "zh-rCN-w698dp-h393dp-land-mdpi"
private const val TINY = "zh-rCN-w600dp-h300dp-land-mdpi"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = DEFAULT)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V28FrontendShortcutsAndQrTest : VisualWindowTest() {
    private val modes = listOf(UiAppearanceMode.LIGHT, UiAppearanceMode.DARK)
    private val log = mutableListOf<String>()

    // ---- Player keys

    private val actions: BiliSpaceActions = object : BiliSpaceActions by data {
        override fun togglePlayPause() { log += "toggle"; data.togglePlayPause() }
        override fun seekRelative(deltaMs: Long) { log += "seek $deltaMs" }
        override fun toggleMute() { log += "mute"; data.player = data.player.copy(isMuted = !data.player.isMuted) }
        override fun setPlaybackSpeed(speed: Float) { log += "speed $speed"; data.player = data.player.copy(playbackSpeed = speed) }
        override fun updateDanmakuSettings(transform: (DanmakuSettings) -> DanmakuSettings) {
            data.player = data.player.copy(danmakuSettings = transform(data.player.danmakuSettings))
            log += "danmaku ${data.player.danmakuSettings.enabled}"
        }
        override fun closeCompanion() = toggleCompanion(null)
        // Same rule as PlayerControlsCoordinator.
        override fun toggleCompanion(tab: CompanionTab?) {
            log += "details"
            data.player = data.player.copy(
                companionOpen = !data.player.companionOpen || tab != null && tab != data.player.companionTab,
                companionTab = tab ?: data.player.companionTab,
            )
        }
    }
    private val letters = listOf(KEYCODE_K, KEYCODE_J, KEYCODE_L, KEYCODE_M, KEYCODE_D, KEYCODE_LEFT_BRACKET,
        KEYCODE_RIGHT_BRACKET, KEYCODE_C)

    private fun send(action: Int, code: Int, meta: Int = 0): Boolean {
        val event = KeyEvent(0, 0, action, code, 0, meta)
        val handled = if (targetView === view) (view.context as ComponentActivity).dispatchKeyEvent(event)
            else targetView.rootView.dispatchKeyEvent(event)
        settle(64)
        return handled
    }

    private fun press(code: Int, meta: Int = 0): List<String> {
        log.clear()
        send(ACTION_DOWN, code, meta)
        assertEquals("Acts on release only", emptyList<String>(), log)
        send(ACTION_UP, code, meta)
        return log.toList()
    }

    private fun assertLettersAreFree(why: String, meta: Int = 0) {
        for (code in letters) assertEquals("$why: ${keyCodeToString(code)}", emptyList<String>(), press(code, meta))
    }

    private fun player(mode: UiPlayerHostMode, verify: () -> Unit) {
        data.player = data.player.copy(isPlaying = false, companionOpen = false, inMainWindow = mode == UiPlayerHostMode.EMBEDDED)
        window({ PlayerCinemaWindow(data.player, actions, videoSurface = {}, v2 = data.cinema.copy(hostMode = mode)) }, verify)
    }

    private fun lettersAct(mode: UiPlayerHostMode) = player(mode) {
        assertEquals(listOf("toggle"), press(KEYCODE_K))
        assertEquals(listOf("toggle"), press(KEYCODE_K))
        assertEquals(listOf("seek -10000"), press(KEYCODE_J))
        assertEquals(listOf("seek 10000"), press(KEYCODE_L))
        assertEquals(listOf("mute"), press(KEYCODE_M))
        assertTrue(data.player.isMuted)
        assertEquals(listOf("mute"), press(KEYCODE_M))
        assertFalse(data.player.isMuted)

        icon("关闭弹幕")
        assertEquals(listOf("danmaku false"), press(KEYCODE_D))
        icon("开启弹幕")
        assertEquals(listOf("danmaku true"), press(KEYCODE_D))
        icon("关闭弹幕")

        for ((name, meta) in mapOf("Ctrl" to (META_CTRL_ON or META_CTRL_LEFT_ON), "Alt" to (META_ALT_ON or META_ALT_LEFT_ON),
            "Meta" to (META_META_ON or META_META_LEFT_ON))) assertLettersAreFree(name, meta)
        // Shift + bracket types a brace. It never changes the speed.
        for (code in listOf(KEYCODE_LEFT_BRACKET, KEYCODE_RIGHT_BRACKET)) {
            assertEquals(emptyList<String>(), press(code, META_SHIFT_ON or META_SHIFT_LEFT_ON))
        }

        data.player = data.player.copy(error = "网络异常")
        settle()
        assertLettersAreFree("Error card")
    }

    @Test fun lettersActInTheStandaloneWindow() = lettersAct(UiPlayerHostMode.STANDALONE)
    @Test fun lettersActInTheEmbeddedPlayer() = lettersAct(UiPlayerHostMode.EMBEDDED)

    @Test fun bracketsWalkTheSpeedListAndStopAtItsEnds() = player(UiPlayerHostMode.EMBEDDED) {
        for (speed in listOf(1.25f, 1.5f, 2.0f)) {
            assertEquals(listOf("speed $speed"), press(KEYCODE_RIGHT_BRACKET))
            text(formatSpeed(speed))
        }
        assertEquals("Already the fastest", emptyList<String>(), press(KEYCODE_RIGHT_BRACKET))
        assertEquals(2.0f, data.player.playbackSpeed)
        for (speed in listOf(1.5f, 1.25f, 1.0f, 0.75f, 0.5f)) assertEquals(listOf("speed $speed"), press(KEYCODE_LEFT_BRACKET))
        assertEquals("Already the slowest", emptyList<String>(), press(KEYCODE_LEFT_BRACKET))
        assertEquals(0.5f, data.player.playbackSpeed)
    }

    @Test fun speedsOutsideTheListMoveToTheirNeighbour() {
        assertEquals(1.5f, adjacentSpeed(1.75f, faster = false))
        assertEquals(2.0f, adjacentSpeed(1.75f, faster = true))
        assertNull("Faster must never slow down", adjacentSpeed(3f, faster = true))
        assertEquals(2.0f, adjacentSpeed(3f, faster = false))
        assertNull(adjacentSpeed(0.25f, faster = false))
        assertEquals(SpeedOptions, SpeedOptions.sorted())
    }

    @Test fun lettersStayWithMenusAndTheComposer() {
        for (mode in UiPlayerHostMode.entries) player(mode) {
            tap(icon("更多功能").boundsInRoot.center)
            assertLettersAreFree("Menu")
            text("画面与工具")
            tap("发弹幕")
            tap(field().boundsInRoot.center)
            assertLettersAreFree("Composer")
            assertTrue("Typing keeps the caret", field().config[SemanticsProperties.Focused])
        }
    }

    @Test fun cFoldsDetailsUntilTheyHoldTheFocus() = player(UiPlayerHostMode.EMBEDDED) {
        data.player = data.player.copy(companionTab = CompanionTab.DANMAKU)
        settle()
        assertEquals(listOf("details"), press(KEYCODE_C))
        assertTrue(data.player.companionOpen)
        settle()
        useCompanion()
        val search = field().boundsInRoot.center
        usePlayer()
        assertEquals(listOf("details"), press(KEYCODE_C))
        assertFalse(data.player.companionOpen)
        settle()

        assertEquals(listOf("details"), press(KEYCODE_C))
        assertTrue(data.player.companionOpen)
        settle()
        useCompanion()
        tap(search)
        assertTrue(field().config[SemanticsProperties.Focused])
        assertLettersAreFree("Details search")
        assertTrue(data.player.companionOpen)
        usePlayer()
        tap(Offset(view.width * .2f, view.height * .4f))
        assertEquals("The picture takes the keys back", listOf("details"), press(KEYCODE_C))
        assertFalse(data.player.companionOpen)
    }

    @Test fun activitiesNeverTakeLetters() {
        val open = data.browse.copy(player = data.player.copy(isOpen = true))
        for (code in letters) for (main in listOf(true, false)) {
            assertNull(keyCodeToString(code), hostShortcut(code, open.copy(player = open.player.copy(inMainWindow = main))))
        }
    }

    // ---- Login dialog

    private var login by mutableStateOf(QrLoginState())
    private var method by mutableStateOf(UiLoginMethod.HEADSET_QR)
    private var address by mutableStateOf("http://192.168.31.108:8080")

    private fun dialog(mode: UiAppearanceMode, verify: () -> Unit) {
        val backdrop = landscape(0, 1280, 800).asImageBitmap()
        window({
            BiliSpatialTheme(mode) {
                Box(Modifier.fillMaxSize()) {
                    Image(backdrop, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    // A control of the page underneath, right below the card.
                    BiliTextButton("底层按钮", { log += "underneath" })
                    QrLoginModal(
                        login, onRefresh = { log += "refresh" }, onDismiss = { log += "dismiss" }, loginMethod = method,
                        onLoginMethodChange = { method = it }, webLoginUrl = "about:blank",
                        lanCompanionUrl = address, onRefreshLanCompanion = { log += "refresh address" },
                    )
                }
            }
        }, verify)
    }

    private fun show(target: UiLoginMethod, status: QrLoginStatus, message: String = "") {
        method = target
        // The controller drops the code when a session ends.
        val code = if (status == QrLoginStatus.WAITING_SCAN || status == QrLoginStatus.SCANNED_CONFIRM) "https://example.invalid/demo" else ""
        login = QrLoginState(true, status, code, message = message)
        settle()
        if (target == UiLoginMethod.HEADSET_QR && status == QrLoginStatus.WAITING_SCAN) {
            // The code is encoded on a background thread.
            val deadline = System.nanoTime() + 10_000_000_000L
            while (nodes.none { it.describes("登录二维码") && !it.boundsInRoot.isEmpty } && System.nanoTime() < deadline) {
                Thread.sleep(10)
                settle(32)
            }
        }
    }

    /** [capture] expects a full page of colours. A small dialog over a scrim has far fewer. */
    private fun shot(name: String, mode: UiAppearanceMode) {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val colors = mutableSetOf<Int>()
        for (y in 0 until bitmap.height step 7) for (x in 0 until bitmap.width step 7) colors += bitmap.getPixel(x, y)
        assertTrue("Blank frame: $name", colors.size > 30)
        val file = File(System.getProperty("bilispace.visualDir", "build/visual-checks"),
            "v28_${name}_${view.width}x${view.height}_${mode.name.lowercase()}.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }

    private fun button(node: SemanticsNode) =
        generateSequence(node) { it.parent }.first { it.config.contains(SemanticsActions.OnClick) }

    private fun assertWhole(node: SemanticsNode, what: String) {
        assertEquals("$what is cut sideways", node.size.width.toFloat(), node.boundsInRoot.width, 1f)
        assertEquals("$what is cut vertically", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
    }

    private fun SemanticsNode.lines(): TextLayoutResult = mutableListOf<TextLayoutResult>().also {
        assertTrue(config[SemanticsActions.GetTextLayoutResult].action!!(it))
    }.single()

    private fun card() = nodes.single { it.config.getOrNull(SemanticsProperties.PaneTitle) == "登录哔哩哔哩" }

    /** Everything the dialog says fits, and every button is whole and large enough to hit. */
    private fun assertDialogFits(what: String) {
        val card = card()
        assertWhole(card, "$what: card")
        for (node in card.walk()) {
            val label = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
            if (label != null) {
                assertWhole(node, "$what: $label")
                val lines = node.lines()
                assertFalse("$what: $label is shortened", lines.isLineEllipsized(lines.lineCount - 1))
                assertTrue("$what: $label overflows", lines.size.height <= node.size.height + 1)
            }
            if (node.config.contains(SemanticsActions.OnClick)) {
                assertWhole(node, "$what: button")
                assertTrue("$what: button is only ${node.size}", node.size.height >= 56 && node.size.width >= 56)
            }
        }
        assertWhole(button(icon("关闭登录")), "$what: close")
    }

    private fun everyState() {
        for (mode in modes) {
            login = QrLoginState(true, QrLoginStatus.IDLE)
            dialog(mode) {
                fun check(name: String, target: UiLoginMethod, status: QrLoginStatus, message: String = "", verify: () -> Unit = {}) {
                    show(target, status, message)
                    assertDialogFits(name)
                    verify()
                    shot(name, mode)
                }
                val qr = UiLoginMethod.HEADSET_QR
                check("qr_waiting", qr, QrLoginStatus.WAITING_SCAN) {
                    val code = icon("登录二维码")
                    assertWhole(code, "QR code")
                    assertEquals(code.boundsInRoot.width, code.boundsInRoot.height, 1f)
                    assertTrue("QR code is only ${code.size}", code.size.width >= 200)
                    text("打开哔哩哔哩 App → 右上角「扫一扫」")
                }
                check("qr_scanned", qr, QrLoginStatus.SCANNED_CONFIRM) {
                    text("扫码成功")
                    assertTrue("A used code is not offered again", nodes.none { it.describes("登录二维码") })
                }
                check("qr_expired", qr, QrLoginStatus.EXPIRED) {
                    text("二维码已过期")
                    text("二维码已过期，刷新后重新扫码")
                    assertTrue("Nothing is loading any more", nodes.none { it.describes("加载中") })
                }
                check("qr_error", qr, QrLoginStatus.ERROR, "网络连接失败，请检查网络后重试") {
                    text("获取二维码失败")
                    assertEquals(1, texts("网络连接失败，请检查网络后重试").size)
                    assertTrue(nodes.none { it.describes("加载中") })
                }
                check("qr_loading", qr, QrLoginStatus.LOADING) { icon("加载中") }
                check("lan_address", UiLoginMethod.LAN_COMPANION, QrLoginStatus.WAITING_SCAN) {
                    assertEquals("The address must not break", 1, text(address).lines().lineCount)
                }
                check("lan_scanned", UiLoginMethod.LAN_COMPANION, QrLoginStatus.SCANNED_CONFIRM) { text("已扫码，请在手机上确认") }
                check("lan_expired", UiLoginMethod.LAN_COMPANION, QrLoginStatus.EXPIRED)
                check("web_browser", UiLoginMethod.WEB_LOGIN, QrLoginStatus.IDLE)
                check("web_verifying", UiLoginMethod.WEB_LOGIN, QrLoginStatus.LOADING)
                check("web_error", UiLoginMethod.WEB_LOGIN, QrLoginStatus.ERROR, "网络连接失败，请检查网络后重试网页登录") {
                    icon("重试网页登录")
                }
            }
        }
    }

    @Test fun loginInTheDefaultWindow() = everyState()
    @Test @Config(qualifiers = NARROW) fun loginInANarrowWindow() = everyState()
    @Test @Config(qualifiers = PORTRAIT) fun loginInAPortraitWindow() = everyState()
    @Test @Config(qualifiers = SHORT) fun loginInAShortWindow() = everyState()

    @Test @Config(qualifiers = PORTRAIT) fun longestAddressStaysOnOneLine() {
        address = "http://192.168.100.100:65535/abcdef"
        dialog(UiAppearanceMode.LIGHT) {
            show(UiLoginMethod.LAN_COMPANION, QrLoginStatus.WAITING_SCAN)
            assertDialogFits("Long address")
            assertEquals(1, text(address).lines().lineCount)
        }
    }

    @Test fun everyRecoveryButtonAsksOnce() = dialog(UiAppearanceMode.LIGHT) {
        fun check(target: UiLoginMethod, status: QrLoginStatus, label: String, expected: String) {
            show(target, status)
            log.clear()
            tap(label)
            assertEquals("$target $status", listOf(expected), log)
        }
        check(UiLoginMethod.HEADSET_QR, QrLoginStatus.EXPIRED, "刷新二维码", "refresh")
        check(UiLoginMethod.HEADSET_QR, QrLoginStatus.ERROR, "重新获取", "refresh")
        check(UiLoginMethod.WEB_LOGIN, QrLoginStatus.ERROR, "重试", "refresh")
        check(UiLoginMethod.LAN_COMPANION, QrLoginStatus.EXPIRED, "刷新地址", "refresh address")
    }

    @Test fun screenReadersHearTitleTabsAndStatus() = dialog(UiAppearanceMode.LIGHT) {
        show(UiLoginMethod.HEADSET_QR, QrLoginStatus.WAITING_SCAN)
        assertTrue(text("登录哔哩哔哩").config.contains(SemanticsProperties.Heading))
        fun selected() = UiLoginMethod.entries.filter { button(text(it.label)).config[SemanticsProperties.Selected] }
        assertEquals(listOf(UiLoginMethod.HEADSET_QR), selected())
        val status = generateSequence(text("打开哔哩哔哩 App → 右上角「扫一扫」")) { it.parent }
        assertTrue(status.any { it.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Polite })
        tap(UiLoginMethod.LAN_COMPANION.label)
        assertEquals(listOf(UiLoginMethod.LAN_COMPANION), selected())
    }

    private fun focused() = nodes.filter { it.config.getOrNull(SemanticsProperties.Focused) == true }

    @Test fun arrowsStartOnTheSelectedTabAndNeverLeaveTheDialog() = dialog(UiAppearanceMode.DARK) {
        show(UiLoginMethod.HEADSET_QR, QrLoginStatus.EXPIRED)
        // A device leaves touch mode on the first key. Events sent straight to the activity do not.
        view.requestFocusFromTouch()
        settle()
        send(ACTION_DOWN, KEYCODE_DPAD_DOWN)
        send(ACTION_UP, KEYCODE_DPAD_DOWN)
        assertEquals(listOf(button(text(UiLoginMethod.HEADSET_QR.label)).id), focused().map { it.id })
        val reached = mutableSetOf<Int>()
        for (code in listOf(KEYCODE_DPAD_DOWN, KEYCODE_DPAD_UP, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT, KEYCODE_TAB)) repeat(7) {
            send(ACTION_DOWN, code)
            send(ACTION_UP, code)
            val inside = card().walk().map { it.id }.toSet()
            for (node in focused()) {
                assertTrue("${keyCodeToString(code)} left the dialog", node.id in inside)
                reached += node.id
            }
        }
        assertTrue("The refresh button can be reached", button(text("刷新二维码")).id in reached)
        assertTrue("The close button can be reached", button(icon("关闭登录")).id in reached)

        // The focused button is gone after a refresh. The keys must still belong to the dialog.
        show(UiLoginMethod.HEADSET_QR, QrLoginStatus.LOADING)
        log.clear()
        send(ACTION_DOWN, KEYCODE_ESCAPE)
        assertEquals(emptyList<String>(), log)
        send(ACTION_UP, KEYCODE_ESCAPE)
        assertEquals(listOf("dismiss"), log)
    }

    private fun View.walkViews(): Sequence<View> = sequence {
        yield(this@walkViews)
        if (this@walkViews is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).walkViews())
    }

    @Test fun theLoginPageKeepsTheFocusItTakes() = dialog(UiAppearanceMode.LIGHT) {
        show(UiLoginMethod.WEB_LOGIN, QrLoginStatus.IDLE)
        val web = view.walkViews().filterIsInstance<WebView>().single()
        // The WebView stand-in never gets a size and so never the focus. A real field inside it plays the login form.
        val form = EditText(web.context)
        web.addView(form)
        form.layout(0, 0, 300, 60)
        assertTrue("The page can take the focus", form.requestFocus())
        settle(1_000)
        assertTrue("Typing in the page must not be interrupted", form.isFocused)
        send(ACTION_DOWN, KEYCODE_ESCAPE)
        send(ACTION_UP, KEYCODE_ESCAPE)
        assertEquals("Escape works from inside the page", listOf("dismiss"), log)
    }

    /** Lower than any supported window, or the usual one with a large font. */
    @Test @Config(qualifiers = TINY) fun arrowsScrollWhatDoesNotFit() = dialog(UiAppearanceMode.DARK) {
        show(UiLoginMethod.LAN_COMPANION, QrLoginStatus.WAITING_SCAN)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        fun scroll() = nodes.single { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
            .config[SemanticsProperties.VerticalScrollAxisRange]
        fun arrow(code: Int) {
            send(ACTION_DOWN, code)
            send(ACTION_UP, code)
            // A plain scroll only moves its content while drawing, as on a device.
            repeat(30) { settle(16); view.draw(Canvas(bitmap)) }
        }
        assertTrue("This window is meant to be too low", scroll().maxValue() > 0f)
        repeat(4) { arrow(KEYCODE_DPAD_DOWN) }
        assertEquals(scroll().maxValue(), scroll().value(), 1f)
        assertWhole(button(text("刷新地址")), "Refresh button")
        repeat(4) { arrow(KEYCODE_DPAD_UP) }
        assertEquals(0f, scroll().value(), 1f)
        assertWhole(text("用手机浏览器打开这个地址"), "First line")
        bitmap.recycle()
    }
}
