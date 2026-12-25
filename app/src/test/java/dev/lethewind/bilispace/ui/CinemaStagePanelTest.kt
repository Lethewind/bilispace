package dev.lethewind.bilispace.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.lethewind.bilispace.cinema.CinemaControls
import dev.lethewind.bilispace.cinema.CinemaDanmaku
import dev.lethewind.bilispace.cinema.trackFraction
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.Video3dMode
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1360dp-h910dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CinemaStagePanelTest : VisualWindowTest() {
    private val live = MutableStateFlow(180_000L)
    private val seeks = mutableListOf<Long>()
    private val actions = object : BiliSpaceActions by data {
        override fun seekTo(positionMs: Long) {
            seeks += positionMs
            live.value = positionMs
        }
    }

    private fun stage(mode: UiAppearanceMode = UiAppearanceMode.DARK, verify: () -> Unit) {
        val wake = mutableIntStateOf(0)
        window({
            CompositionLocalProvider(LocalPlaybackPositionMs provides live) {
                BiliSpatialTheme(mode) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column {
                            CinemaDanmaku(data.player)
                            CinemaControls(data.player, false, actions, wake)
                        }
                    }
                }
            }
        }, verify)
    }

    private fun button(node: SemanticsNode) =
        generateSequence(node) { it.parent }.first { it.config.contains(SemanticsActions.OnClick) }

    private fun pixels(area: Rect): IntArray {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xff566478.toInt())
        view.draw(Canvas(bitmap))
        val w = area.width.toInt()
        val h = area.height.toInt()
        return IntArray(w * h).also {
            bitmap.getPixels(it, 0, w, area.left.toInt(), area.top.toInt(), w, h)
            bitmap.recycle()
        }
    }

    private fun Rect.at(fraction: Float) = Offset(left + 24f + (width - 48f) * fraction, center.y)

    @Test fun touchesMapToTheInsetTrack() {
        assertEquals(0f, trackFraction(-50f, 1000, 24f), 0f)
        assertEquals(0f, trackFraction(24f, 1000, 24f), 0f)
        assertEquals(.5f, trackFraction(500f, 1000, 24f), 1e-6f)
        assertEquals(1f, trackFraction(976f, 1000, 24f), 0f)
        assertEquals(1f, trackFraction(4000f, 1000, 24f), 0f)
        assertTrue(trackFraction(10f, 0, 24f) in 0f..1f)
    }

    @Test fun dragPreviewsTheTargetAndSeeksOnceOnRelease() {
        data.player = data.player.copy(subtitlesEnabled = true, subtitleText = "当第一缕阳光越过山脊")
        stage {
            val bar = icon("播放进度条").boundsInRoot
            val cue = text("当第一缕阳光越过山脊").boundsInRoot
            text("03:00")
            val start = SystemClock.uptimeMillis()
            touch(start, MotionEvent.ACTION_DOWN, bar.at(.3f))
            for (fraction in listOf(.35f, .4f, .45f, .5f)) touch(start, MotionEvent.ACTION_MOVE, bar.at(fraction))
            assertTrue("Dragging must not seek: $seeks", seeks.isEmpty())
            // The label and the bubble agree on the target.
            assertEquals(2, texts("05:00").size)
            // The clock keeps running underneath and must not pull the preview back.
            live.value = 181_000L
            settle(64)
            assertEquals(2, texts("05:00").size)
            assertEquals("The track must not move while dragging", bar, icon("播放进度条").boundsInRoot)
            val bubble = texts("05:00").maxBy { it.boundsInRoot.left }.boundsInRoot
            assertEquals(bar.at(.5f).x, bubble.center.x, 2f)
            assertTrue("Bubble $bubble covers the thumb", bubble.bottom <= bar.center.y - 24f)
            assertTrue("Bubble $bubble covers the subtitle $cue", bubble.top >= cue.bottom)
            capture("25_stage_scrub_dark")
            // Holding still must not let the controls fold away under the finger.
            settle(5_000)
            assertEquals(2, texts("05:00").size)
            touch(start, MotionEvent.ACTION_UP, bar.at(.5f))
            settle()
            assertEquals(1, seeks.size)
            assertEquals(300_000.0, seeks.single().toDouble(), 600.0)
            assertEquals(1, texts("05:00").size)
            settle(5_000)
            assertTrue("Auto-hide resumes after the drag", texts("退出影院").isEmpty())
        }
    }

    @Test fun cancelledDragAndNextVideoNeverSeek() = stage {
        val bar = icon("播放进度条").boundsInRoot
        var start = SystemClock.uptimeMillis()
        touch(start, MotionEvent.ACTION_DOWN, bar.at(.3f))
        touch(start, MotionEvent.ACTION_MOVE, bar.at(.5f))
        assertEquals(2, texts("05:00").size)
        touch(start, MotionEvent.ACTION_CANCEL, bar.at(.5f))
        settle()
        assertTrue(texts("05:00").isEmpty())
        text("03:00")

        start = SystemClock.uptimeMillis()
        touch(start, MotionEvent.ACTION_DOWN, bar.at(.3f))
        touch(start, MotionEvent.ACTION_MOVE, bar.at(.5f))
        // Autoplay moves on while the finger is still down. The old target means nothing there.
        data.player = data.player.copy(currentPartIndex = 1)
        settle()
        assertTrue(texts("05:00").isEmpty())
        touch(start, MotionEvent.ACTION_UP, bar.at(.5f))
        settle()
        assertTrue(seeks.toString(), seeks.isEmpty())
    }

    @Test fun tapAndAccessibilityStillSeek() = stage {
        tap(icon("播放进度条").boundsInRoot.at(.75f))
        assertEquals(450_000.0, seeks.single().toDouble(), 600.0)
        assertTrue(icon("播放进度条").config[SemanticsActions.SetProgress].action!!(.25f))
        assertEquals(150_000L, seeks.last())
    }

    @Test fun unknownDurationIgnoresTheTrack() {
        data.player = data.player.copy(durationMs = 0)
        stage {
            val bar = icon("播放进度条").boundsInRoot
            tap(bar.at(.5f))
            val start = SystemClock.uptimeMillis()
            touch(start, MotionEvent.ACTION_DOWN, bar.at(.3f))
            touch(start, MotionEvent.ACTION_MOVE, bar.at(.7f))
            touch(start, MotionEvent.ACTION_UP, bar.at(.7f))
            assertTrue(seeks.toString(), seeks.isEmpty())
            assertFalse(icon("播放进度条").config.contains(SemanticsActions.SetProgress))
        }
    }

    @Test fun clockTicksMoveTheBarWithoutRecomposing() {
        assertTrue(data.player.danmakuList.isNotEmpty())
        stage {
            val bar = icon("播放进度条").boundsInRoot
            val rest = pixels(bar)
            val before = recompositions
            for (ms in 180_060L..180_960L step 60L) {
                live.value = ms
                settle(16)
            }
            assertEquals("Playback clock leaked into composition", before, recompositions)
            assertFalse("The bar must still follow the clock", rest.contentEquals(pixels(bar)))
            live.value = 181_000L
            settle(32)
            text("03:01")
            assertEquals("Only the elapsed label may recompose, once per second", before + 1, recompositions)
        }
    }

    @Test fun keysShareTheThemeAndTheHoverFeedback() {
        data.player = data.player.copy(isPlaying = false) // Paused controls never fold away.
        for (mode in listOf(UiAppearanceMode.LIGHT, UiAppearanceMode.DARK)) stage(mode) {
            for (label in listOf("2D", "退出影院", "播放", "常驻播控")) {
                val key = button(text(label))
                assertTrue("$label is too small", key.boundsInRoot.height / view.resources.displayMetrics.density >= 60f)
                val rest = pixels(key.boundsInRoot)
                hover(MotionEvent.ACTION_HOVER_ENTER, key.boundsInRoot.center)
                val hovered = pixels(key.boundsInRoot)
                assertTrue("$mode $label hover", rest.indices.count { rest[it] != hovered[it] } > 100)
                hover(MotionEvent.ACTION_HOVER_EXIT, Offset(4f, 4f))
            }
            val selected = Video3dMode.entries.filter { mode3d ->
                button(text(mode3d.label)).config.getOrNull(SemanticsProperties.Selected) == true
            }
            assertEquals(listOf(data.player.video3dMode), selected)
            capture("26_stage_${mode.name.lowercase()}")
        }
    }
}
