package dev.lethewind.bilispace

import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Looper
import android.view.KeyEvent
import android.view.TextureView
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.*
import androidx.core.view.descendants
import com.pico.spatial.ui.platform.ability.UpperLimbRenderMode
import com.pico.spatial.ui.platform.containers.OpenStageResult
import com.pico.spatial.ui.platform.containers.StageStyle
import dev.lethewind.bilispace.model.CinemaEnvironment
import dev.lethewind.bilispace.model.Video3dMode
import dev.lethewind.bilispace.ui.UiPlayerHostMode
import dev.lethewind.bilispace.ui.UiVideo3dMode
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import kotlin.coroutines.Continuation

// Exercise the real application, pager, controller, player and Compose tree offline.
@Implements(className = "okhttp3.internal.connection.RealCall", isInAndroidSdk = false)
class OfflineCall {
    @RealObject lateinit var call: Call

    @Implementation
    fun enqueue(callback: Callback) {
        val request = call.request()
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        if (request.url.encodedPath == "/gray.mp4") {
            // A 24 s silent gray frame sequence, 32x18 at 1 fps, generated locally with ffmpeg.
            val bytes = checkNotNull(javaClass.getResourceAsStream("/gray.mp4")).use { it.readBytes() }
            callback.onResponse(call, response.body(bytes.toResponseBody()).build())
            return
        }
        val card = """{"bvid":"BV1test","aid":1,"cid":2,"title":"离线测试视频"}"""
        val data = when (request.url.encodedPath) {
            "/x/web-interface/nav" -> {
                val key = "a".repeat(32)
                """{"wbi_img":{"img_url":"$key.png","sub_url":"$key.png"}}"""
            }
            "/x/web-interface/wbi/index/top/feed/rcmd" -> """{"item":[$card]}"""
            "/x/web-interface/view" -> card
            "/x/player/wbi/playurl" -> """{"quality":80,"durl":[{"url":"https://offline.invalid/gray.mp4"}]}"""
            else -> "{}"
        }
        callback.onResponse(call, response.body("""{"code":0,"data":$data}""".toResponseBody()).build())
    }
}

// Count at the SDK boundary so a caught exception or a subsequent fallback cannot mask a call.
@Implements(className = "com.pico.spatial.ui.platform.containers.SpatialNavigatorKt", isInAndroidSdk = false)
@Suppress("UNUSED_PARAMETER")
class SpatialNavigationProbe {
    companion object {
        val calls = mutableListOf<String>()

        @JvmStatic @Resetter fun reset() = calls.clear()

        @JvmStatic @Implementation
        fun openWindowContainer(context: Context, id: String, tag: String?, extras: Bundle?) {
            calls += "openWindowContainer"
        }

        @JvmStatic @Implementation
        fun closeWindowContainer(context: Context, id: String, tag: String?) {
            calls += "closeWindowContainer"
        }

        @JvmStatic @Implementation
        fun openStage(
            context: Context, id: String, style: StageStyle?, extras: Bundle?,
            limbs: UpperLimbRenderMode?, continuation: Continuation<OpenStageResult>,
        ): Any {
            calls += "openStage"
            return OpenStageResult.Allowed
        }

        @JvmStatic @Implementation
        fun closeStage(continuation: Continuation<Unit>): Any {
            calls += "closeStage"
            return Unit
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], qualifiers = "zh-rCN-w1360dp-h820dp-land-xhdpi",
    shadows = [OfflineCall::class, SpatialNavigationProbe::class], instrumentedPackages = ["okhttp3.internal.connection"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Compat3dActivityTest {
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))

    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    @Test fun mergedManifestHandlesWindowChangesWithoutSpatialMetadata() {
        val app = RuntimeEnvironment.getApplication()
        val pm = app.packageManager
        val flags = PackageManager.GET_META_DATA
        val info = pm.getActivityInfo(ComponentName(app, Compat3dActivity::class.java), flags)
        val required = ActivityInfo.CONFIG_ORIENTATION or ActivityInfo.CONFIG_SCREEN_SIZE or
            ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE or ActivityInfo.CONFIG_SCREEN_LAYOUT or
            ActivityInfo.CONFIG_KEYBOARD or ActivityInfo.CONFIG_KEYBOARD_HIDDEN or
            ActivityInfo.CONFIG_DENSITY or ActivityInfo.CONFIG_UI_MODE or
            ActivityInfo.CONFIG_LOCALE or ActivityInfo.CONFIG_LAYOUT_DIRECTION
        assertEquals(required, info.configChanges and required)
        val application = pm.getApplicationInfo(app.packageName, flags)
        for (metadata in listOf(application.metaData, info.metaData)) {
            assertTrue(metadata?.keySet().orEmpty().none { it.startsWith("pico.spatial.") })
        }
    }

    @Test fun launchBrowsePlayAndReturn() {
        // Advance vsync with the test looper, including indefinitely repeating animations.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        Robolectric.buildActivity(Compat3dActivity::class.java).setup().use { lifecycle ->
            val activity = lifecycle.get()
            val controller = (activity.application as Compat3dApp).controller
            val decor = activity.window.decorView as ViewGroup
            assertEquals("dev.lethewind.bilispace.compat3d", activity.packageName)
            assertEquals("哔哩空间 3D版", activity.getString(R.string.app_name))

            fun nodes() = decor.descendants.filterIsInstance<RootForTest>().first()
                .semanticsOwner.unmergedRootSemanticsNode.walk()
            fun click(label: String) {
                val node = nodes().firstOrNull {
                    !it.boundsInRoot.isEmpty && (it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == label } == true ||
                        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true)
                } ?: error("Missing $label")
                val action = generateSequence(node) { it.parent }
                    .firstNotNullOf { it.config.getOrNull(SemanticsActions.OnClick)?.action }
                assertTrue(action())
                settle()
            }
            fun key(code: Int) {
                assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)))
                assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)))
                settle()
            }

            fun openVideo() {
                click("设置")
                // Compat3d hides the spatial-only independent cinema window switch.
                assertTrue(nodes().none { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == "独立巨幕窗口播放" } == true })
                assertFalse(controller.state.value.settings.detachedPlayerWindow)
                android.view.SpaceFlingCheckerProxy.onFling()
                android.view.SpaceFlingCheckerProxy.setFlingFlag(3)
                android.view.SpaceFlingCheckerProxy.requestFlingStatusReport(decor)
                click("推荐")
                click("离线测试视频")
                assertTrue(decor.descendants.any { it is TextureView && it.width > 0 && it.height > 0 })
            }

            settle()
            lifecycle.windowFocusChanged(true) // Only a focused window receives keys.
            settle()
            openVideo() // Expanded, still in the same Activity.
            val actions = Compat3dActions(controller)
            actions.updateSettings { it.copy(detachedPlayerWindow = true) }
            assertFalse(controller.state.value.settings.detachedPlayerWindow)
            assertTrue(controller.state.value.player.inMainWindow)
            val extra = controller.state.value.compatExtra(expanded = true).player
            assertEquals(UiPlayerHostMode.EMBEDDED, extra.hostMode)
            assertEquals(UiVideo3dMode.MONO, extra.video3dMode)
            assertFalse(extra.theaterStageActive)
            val settings = controller.state.value.settings
            actions.setVideo3dMode(Video3dMode.SIDE_BY_SIDE)
            actions.setCinemaEnvironment(CinemaEnvironment.PASSTHROUGH_DIM)
            actions.setCinemaScreenScale(1.5f)
            assertEquals(settings, controller.state.value.settings)
            actions.enterCinemaStage()
            actions.exitCinemaStage()
            assertFalse(controller.state.value.player.theaterStageActive)
            assertFalse(controller.state.value.player.theaterDimming)
            click("更多功能")
            click("画面与工具")
            assertTrue(
                "Flat compat3d must not expose dead spatial 3D mode picker",
                nodes().none { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text.startsWith("3D ·") } == true },
            )
            click("关闭更多功能")
            assertEquals(Video3dMode.MONO, controller.state.value.player.video3dMode)
            click("全屏影院环境")
            assertTrue(controller.state.value.player.theaterDimming)
            assertFalse(controller.state.value.player.theaterStageActive)
            key(KeyEvent.KEYCODE_BUTTON_B)
            assertNull(controller.media)
            assertEquals(0, activity.window.attributes.flags and FLAG_DIM_BEHIND)
            openVideo() // Embedded in MainBrowseWindow.
            val player = controller.state.value.player
            assertTrue(player.isOpen && player.inMainWindow)
            assertEquals("BV1test", player.detail?.bvid)
            assertNotNull(player.streamInfo)
            assertNull(player.error)
            // Even if Compose leaves the event unconsumed, the Activity must not turn it into playback.
            for (code in listOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER)) {
                assertFalse(activity.onKeyDown(code, KeyEvent(KeyEvent.ACTION_DOWN, code)))
                assertFalse(activity.onKeyUp(code, KeyEvent(KeyEvent.ACTION_UP, code)))
            }
            key(KeyEvent.KEYCODE_SPACE)
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertTrue(controller.state.value.player.positionMs >= 10_000L)
            assertTrue("One press must not seek twice", controller.state.value.player.positionMs < 20_000L)
            val media = checkNotNull(controller.media)
            click("更多功能")
            click("画面与工具")
            click("扫码接力")
            fun sharing() = nodes().any {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("关闭分享") == true
            }
            assertTrue(sharing())
            key(KeyEvent.KEYCODE_BUTTON_B)
            assertFalse(sharing())
            assertSame(media, controller.media)
            assertTrue(controller.state.value.player.positionMs >= 10_000L)
            key(KeyEvent.KEYCODE_DPAD_LEFT)
            assertTrue(controller.state.value.player.positionMs < 2_000L)
            key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            click("全屏影院环境")
            assertFalse(controller.state.value.player.theaterStageActive)
            assertTrue(activity.window.attributes.flags and FLAG_DIM_BEHIND != 0)
            click("更多功能")
            click("画面与工具")
            click("退出影院调暗")
            assertEquals(0, activity.window.attributes.flags and FLAG_DIM_BEHIND)
            click("影院调暗")
            assertTrue(activity.window.attributes.flags and FLAG_DIM_BEHIND != 0)
            click("关闭更多功能")
            click("详情 / 评论")
            click("选集")
            assertTrue(controller.state.value.player.companionOpen)
            key(KeyEvent.KEYCODE_BUTTON_B)
            assertFalse(controller.state.value.player.companionOpen)
            activity.onBackPressedDispatcher.onBackPressed()
            settle()
            assertFalse(controller.state.value.player.isOpen)
            assertNull(controller.media)
            assertEquals(0, activity.window.attributes.flags and FLAG_DIM_BEHIND)
            assertFalse(activity.isFinishing)
        }
        assertEquals(emptyList<String>(), SpatialNavigationProbe.calls)
    }
}
