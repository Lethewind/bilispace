package dev.lethewind.bilispace

import android.app.Application
import android.graphics.SurfaceTexture
import android.view.Surface
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import dev.lethewind.bilispace.player.CinemaView
import dev.lethewind.bilispace.player.VideoOutput
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class VideoOutputTest {
    @Test fun handoffOnlyChangesVideoTargetAndIgnoresStaleDetach() {
        val calls = mutableListOf<Any?>()
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getVideoSize" -> VideoSize(1920, 1080)
                "setVideoSurface", "setVideoTextureView" -> calls.add(args.single())
                else -> error("Unexpected playback operation ${method.name}")
            }
        } as Player
        val first = CinemaView(RuntimeEnvironment.getApplication())
        val second = CinemaView(RuntimeEnvironment.getApplication())
        val texture = SurfaceTexture(0)
        val stage = Surface(texture)
        val replacement = Surface(texture)
        try {
            val output = VideoOutput()
            output.attach(player, first)
            output.attachSurface(player, stage)
            output.attachSurface(player, stage)
            output.attach(player, second)
            output.detach(player, first)
            output.attachSurface(player, replacement)
            output.detachSurface(player, stage)
            output.detachSurface(player, replacement)
            output.detachSurface(player, replacement)
            assertEquals(listOf(first.texture, stage, replacement, second.texture), calls)
            output.attachSurface(player, stage)
            output.detach(player, second)
            output.detachSurface(player, stage)
            assertNull(calls.last())
            output.attach(player, first)
            assertSame(first.texture, calls.last())
        } finally {
            replacement.release()
            stage.release()
            texture.release()
        }
    }
}
