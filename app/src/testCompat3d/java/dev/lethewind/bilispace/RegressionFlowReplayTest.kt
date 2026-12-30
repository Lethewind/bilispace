package dev.lethewind.bilispace

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.descendants
import dev.lethewind.bilispace.qa.regressionFlow
import java.time.Duration
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowChoreographer

/** A feed with a duration on every card, as the live service returns. Records each request path. */
@Implements(className = "okhttp3.internal.connection.RealCall", isInAndroidSdk = false)
class FlowCall {
    @RealObject lateinit var call: Call

    @Implementation
    fun enqueue(callback: Callback) {
        val request = call.request()
        requests += request.method to request.url.encodedPath
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        if (request.url.encodedPath == "/gray.mp4") {
            val bytes = checkNotNull(javaClass.getResourceAsStream("/gray.mp4")).use { it.readBytes() }
            callback.onResponse(call, response.body(bytes.toResponseBody()).build())
            return
        }
        val card = """{"bvid":"BV1test","aid":1,"cid":2,"title":"离线测试视频","duration":24,"owner":{"mid":7,"name":"作者"}}"""
        val data = when (request.url.encodedPath) {
            "/x/web-interface/nav" -> {
                val key = "a".repeat(32)
                """{"wbi_img":{"img_url":"$key.png","sub_url":"$key.png"}}"""
            }
            "/x/web-interface/wbi/index/top/feed/rcmd" -> """{"item":[$card]}"""
            "/x/web-interface/popular" -> """{"list":[$card]}"""
            "/x/web-interface/view" -> card
            "/x/player/wbi/playurl" -> """{"quality":80,"accept_quality":[80,64],"accept_description":["1080P 高清","720P 高清"],"durl":[{"url":"https://offline.invalid/gray.mp4"}]}"""
            else -> "{}"
        }
        callback.onResponse(call, response.body("""{"code":0,"data":$data}""".toResponseBody()).build())
    }

    companion object {
        val requests = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())
    }
}

/** Runs qa/bilispace_regression_flow.json against the real app offline, with PicoCU's selector rules. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], qualifiers = "zh-rCN-w1320dp-h800dp-land-xhdpi",
    shadows = [FlowCall::class],
    // The extra package gives this class its own sandbox. Compose keeps its snapshot notifier in a static bound to
    // the first test's looper, so two Activity tests sharing a sandbox can stop each other from recomposing.
    instrumentedPackages = ["okhttp3.internal.connection", "dev.lethewind.bilispace.qa"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RegressionFlowReplayTest {
    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun SemanticsNode.walk(): List<SemanticsNode> = children.flatMap { it.walk() } + this

    @Test fun everyStepPassesForAGuest() {
        FlowCall.requests.clear()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val skipped = mutableListOf<String>()
        Robolectric.buildActivity(Compat3dActivity::class.java).setup().use { lifecycle ->
            val activity = lifecycle.get()
            val controller = (activity.application as Compat3dApp).controller
            val decor = activity.window.decorView as ViewGroup
            idle(400)
            lifecycle.windowFocusChanged(true)
            idle(400)

            // Children before parents, like PicoCU's @ref order. Nodes without bounds are not on screen.
            fun nodes() = WindowInspector.getGlobalWindowViews().filterIsInstance<ViewGroup>()
                .flatMap { window ->
                    window.descendants.filterIsInstance<RootForTest>().flatMap { owner ->
                        owner.measureAndLayoutForTest()
                        owner.semanticsOwner.unmergedRootSemanticsNode.walk()
                    }.toList()
                }.filter { it.layoutInfo.isPlaced && !it.boundsInRoot.isEmpty }
            fun find(selector: JsonObject): SemanticsNode? {
                val (kind, value) = selector.entries.single().let { it.key to it.value.jsonPrimitive.content }
                return nodes().firstOrNull { node ->
                    val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                    when (kind) {
                        "text" -> value in texts
                        "contains" -> texts.any { it.contains(value, ignoreCase = true) }
                        "desc" -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(value) == true
                        else -> error("Unsupported selector $kind")
                    }
                }
            }
            fun await(selector: JsonObject, gone: Boolean, timeoutMs: Long): Boolean {
                var waited = 0L
                while ((find(selector) == null) != gone) {
                    if (waited >= timeoutMs) return false
                    idle(100)
                    waited += 100
                }
                return true
            }
            fun touch(vararg points: Pair<Float, Float>) {
                val down = SystemClock.uptimeMillis()
                fun send(action: Int, at: Pair<Float, Float>) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at.first * decor.width, at.second * decor.height, 0)
                    decor.dispatchTouchEvent(event)
                    event.recycle()
                    idle(16)
                }
                send(MotionEvent.ACTION_DOWN, points.first())
                points.drop(1).forEach { send(MotionEvent.ACTION_MOVE, it) }
                send(MotionEvent.ACTION_UP, points.last())
            }

            for (step in regressionFlow().getValue("steps").jsonArray.map { it.jsonObject }) {
                fun text(key: String) = step.getValue(key).jsonPrimitive.content
                val id = text("id")
                val timeout = step["timeout_ms"]?.jsonPrimitive?.long ?: 5_000L
                val ok = when (val action = text("action")) {
                    "launch", "snapshot" -> true
                    "sleep" -> true.also { idle(step.getValue("ms").jsonPrimitive.long) }
                    "click" -> {
                        val selector = step.getValue("selector").jsonObject
                        await(selector, gone = false, timeout) && generateSequence(find(selector)) { it.parent }
                            .firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.OnClick)?.action }?.invoke() == true
                    }
                    "wait", "assert_exists", "assert_gone" -> await(step.getValue("selector").jsonObject,
                        action == "assert_gone" || step["gone"]?.jsonPrimitive?.boolean == true, timeout)
                    "scroll" -> true.also {
                        assertEquals("forward", text("direction"))
                        touch(*Array(11) { 0.5f to 0.75f - it * 0.05f })
                    }
                    "gesture" -> true.also {
                        val at = step.getValue("rel_x").jsonPrimitive.float to step.getValue("rel_y").jsonPrimitive.float
                        repeat(if (text("kind") == "double_tap") 2 else 1) {
                            touch(at)
                            idle(80)
                        }
                    }
                    "global" -> true.also {
                        assertEquals("back", text("name"))
                        activity.onBackPressedDispatcher.onBackPressed()
                    }
                    else -> error("Unsupported action $action")
                }
                idle(400)
                assertFalse("$id closed the app", activity.isFinishing)
                if (!ok) {
                    val visible = nodes().flatMap { node ->
                        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                    }
                    check(step["optional"]?.jsonPrimitive?.boolean == true) { "$id failed. On screen: $visible" }
                    skipped += id
                }
                if (id == "player_paused") assertFalse(controller.state.value.player.isPlaying)
            }
            assertFalse(controller.state.value.player.isOpen)
        }
        assertEquals("Guest-only and wide-window steps must run too",
            emptyList<String>(), skipped - setOf("search_clear_leftover", "search_hot", "player_pause_fallback"))
        val writes = FlowCall.requests.filter { (method, path) -> method != "GET" && "/x/internal/gaia" !in path }
        assertEquals("The flow must not write to the account", emptyList<Pair<String, String>>(), writes)
    }
}
