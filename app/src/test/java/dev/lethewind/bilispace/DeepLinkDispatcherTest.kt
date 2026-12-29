package dev.lethewind.bilispace

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.activity.ComponentActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DeepLinkDispatcherTest {
    private val first = "BV1xx411c7mD"
    private val second = "BV1Ab0123456"
    private val opened = mutableListOf<String>()
    private val calls = mutableListOf<FakeDeepLinkCall>()
    private val resolver = DeepLinkResolver { FakeDeepLinkCall(it).also(calls::add) }

    private fun view(uri: String) = Intent(Intent.ACTION_VIEW, Uri.parse(uri))

    @Test fun mergedManifestRoutesBrowsableLinksToThisVariantsLauncher() {
        val app = RuntimeEnvironment.getApplication()
        val pm = app.packageManager
        val launcher = requireNotNull(pm.getLaunchIntentForPackage(app.packageName)?.component)
        fun handlers(uri: String) = pm.queryIntentActivities(
            view(uri).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(app.packageName),
            PackageManager.MATCH_DEFAULT_ONLY,
        )
        for (uri in listOf(
            "bilispace://play?bvid=$first", "https://www.bilibili.com/video/$first",
            "https://m.bilibili.com/video/$first", "https://b23.tv/clip",
        )) {
            val target = handlers(uri).single().activityInfo
            assertEquals(uri, launcher.className, target.name)
            assertTrue(target.exported)
            assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, target.launchMode)
        }
        assertTrue(handlers("http://b23.tv/clip").isEmpty())
        assertTrue(handlers("https://www.bilibili.com/other").isEmpty())
        assertTrue(handlers("bilispace://b23.tv/clip").isEmpty())
    }

    @Test fun coldStartAndSingleTopUseTheSameDispatcherAndIgnoreOtherActions() {
        val cold = view("bilispace://play?bvid=$first")
        Robolectric.buildActivity(ComponentActivity::class.java, cold).setup().use { host ->
            host.get().bindVideoDeepLinks(null, { opened.add(it.bvid) }, resolver)
            assertEquals(listOf(first), opened)
            host.newIntent(Intent(Intent.ACTION_SEND, cold.data))
            host.newIntent(view("https://b23.tv/clip"))
            calls.single().respond(302, "https://m.bilibili.com/video/$second")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(first, second), opened)
            assertEquals("https://b23.tv/clip", host.get().intent.dataString)
        }
    }

    @Test fun newestViewCancelsInFlightResolutionEvenWhenTheNewLinkIsInvalid() {
        val short = view("https://b23.tv/slow")
        Robolectric.buildActivity(ComponentActivity::class.java, short).setup().use { host ->
            host.get().bindVideoDeepLinks(null, { opened.add(it.bvid) }, resolver)
            host.newIntent(view("https://www.bilibili.com/video/$second"))
            assertTrue(calls.single().isCanceled())
            calls.single().respond(302, "https://www.bilibili.com/video/$first")
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(second), opened)
            assertNull(ShadowToast.getTextOfLatestToast())

            host.newIntent(short)
            host.newIntent(Intent(Intent.ACTION_VIEW))
            assertTrue(calls.last().isCanceled())
            assertEquals("无法打开视频链接", ShadowToast.getTextOfLatestToast())
            assertEquals(listOf(second), opened)
        }
    }

    @Test fun restorationSkipsThePreviousLinkAndDestructionCancelsOutstandingWork() {
        val cold = view("bilispace://play?bvid=$first")
        Robolectric.buildActivity(ComponentActivity::class.java, cold).setup().use { host ->
            host.get().bindVideoDeepLinks(Bundle(), { opened.add(it.bvid) }, resolver)
            assertTrue(opened.isEmpty())
            host.newIntent(view("https://b23.tv/pending"))
            assertFalse(calls.single().isCanceled())
        }
        assertTrue(calls.single().isCanceled())
        calls.single().respond(302, "https://www.bilibili.com/video/$second")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(opened.isEmpty())
    }
}
