package dev.lethewind.bilispace

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.descendants
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
import java.io.File
import java.time.Duration

@Implements(className = "okhttp3.internal.connection.RealCall", isInAndroidSdk = false)
class MultiCardOfflineCall {
    @RealObject lateinit var call: Call

    @Implementation
    fun enqueue(callback: Callback) {
        val request = call.request()
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        val items = (1..8).joinToString(",") { i ->
            """{"bvid":"BV1grid0000$i","aid":$i,"cid":$i,"title":"空间比例实测视频 $i","duration":320,"owner":{"mid":100,"name":"测试UP$i"},"stat":{"view":125000,"danmaku":820}}"""
        }
        val data = when (request.url.encodedPath) {
            "/x/web-interface/nav" -> {
                val key = "a".repeat(32)
                """{"wbi_img":{"img_url":"$key.png","sub_url":"$key.png"}}"""
            }
            "/x/web-interface/wbi/index/top/feed/rcmd" -> """{"item":[$items]}"""
            else -> "{}"
        }
        callback.onResponse(call, response.body("""{"code":0,"data":$data}""".toResponseBody()).build())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    qualifiers = "zh-rCN-w698dp-h393dp-land-440dpi",
    shadows = [MultiCardOfflineCall::class, SpatialNavigationProbe::class],
    instrumentedPackages = ["okhttp3.internal.connection"],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Compat3dViewportVisualTest {
    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    @Test fun computeCompat3dDensityNormalizesHighDpi2dContainers() {
        // PICO OS 6.4 typical 2D compat window: 1920x1080 @ 440dpi (2.75x) -> raw 698x393dp.
        val fhd440 = computeCompat3dDensity(1920, 1080, 2.75f, 1.0f)
        val fhdWidthDp = 1920f / fhd440.density
        val fhdHeightDp = 1080f / fhd440.density
        assertEquals(1240f, fhdWidthDp, 4f)
        assertTrue("Expected comfortable height >= 680dp, got $fhdHeightDp", fhdHeightDp >= 680f)
        assertTrue("Density must stay sharp >= 1.5x, got ${fhd440.density}", fhd440.density >= 1.5f)

        // 1280x720 @ 320dpi (2.0x) -> raw 640x360dp.
        val hd320 = computeCompat3dDensity(1280, 720, 2.0f, 1.0f)
        assertEquals(1240f, 1280f / hd320.density, 4f)
        assertTrue(hd320.density >= 1.0f)

        // Low-res 960x540 @ 220dpi (1.375x) -> never drops below 1.0x pixel density.
        val qhd220 = computeCompat3dDensity(960, 540, 1.375f, 1.0f)
        assertEquals(1.0f, qhd220.density, 0.001f)
        assertEquals(960f, 960f / qhd220.density, 1f)

        // Portrait 1080x1920 @ 440dpi (2.75x) -> expands from cramped 393dp wide to ~760dp wide.
        val portrait = computeCompat3dDensity(1080, 1920, 2.75f, 1.0f)
        assertEquals(760f, 1080f / portrait.density, 4f)

        // Large spatial-sized window (2720x1640 @ 2.0x = 1360x820dp) -> left untouched.
        val large = computeCompat3dDensity(2720, 1640, 2.0f, 1.15f)
        assertEquals(2.0f, large.density, 0.001f)
        assertEquals(1.15f, large.fontScale, 0.001f)
    }

    @Test fun highDpiLandscapeCompatWindowRendersFourBalancedColumns() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        Robolectric.buildActivity(Compat3dActivity::class.java).setup().use { lifecycle ->
            val activity = lifecycle.get()
            val decor = activity.window.decorView as ViewGroup
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))

            val nodes = decor.descendants.filterIsInstance<RootForTest>().first()
                .semanticsOwner.unmergedRootSemanticsNode.walk()
            val covers = (1..8).mapNotNull { i ->
                nodes.firstOrNull { node ->
                    node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("空间比例实测视频 $i") == true &&
                        !node.boundsInRoot.isEmpty
                }?.boundsInRoot
            }
            assertTrue("Expected at least 4 visible covers, got ${covers.size}", covers.size >= 4)
            val firstRow = covers.groupBy { (it.top / 4f).toInt() }.toSortedMap().values.first()
            assertEquals("1920x1080@440dpi compat3d should render 4 balanced columns", 4, firstRow.size)

            val outDir = System.getProperty("bilispace.visualDir")
            if (!outDir.isNullOrBlank()) {
                val bitmap = Bitmap.createBitmap(decor.width.coerceAtLeast(1), decor.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                decor.draw(canvas)
                File(outDir).mkdirs()
                File(outDir, "compat3d_1920x1080_440dpi_browse.png").outputStream().use {
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                bitmap.recycle()
            }
        }
    }
}
