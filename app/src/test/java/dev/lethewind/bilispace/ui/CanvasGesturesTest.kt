package dev.lethewind.bilispace.ui

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import java.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CanvasGesturesTest : VisualWindowTest() {
    private var player by mutableStateOf(PlayerUiState(isPlaying = true, durationMs = 180_000L))
    private var visible by mutableStateOf(true)
    private val position = MutableStateFlow(60_000L)
    private val speeds = mutableListOf<Float?>()
    private val seeks = mutableListOf<Long>()
    private val volume = mutableListOf<Pair<Float, Boolean>>()
    private val brightness = mutableListOf<Float>()
    private var taps = 0
    private var toggles = 0
    private var drags = 0
    private val center get() = Offset(view.width / 2f, view.height / 2f)
    private val actions = object : BiliSpaceActions by data {
        override fun setPlayerVolume(level: Float, preview: Boolean) { volume += level to preview }
        override fun setTemporarySpeed(speed: Float?) { speeds += speed }
        override fun seekTo(positionMs: Long) { seeks += positionMs }
        override fun togglePlayPause() { toggles++ }
    }

    private fun canvas(verify: () -> Unit) = window({
        CompositionLocalProvider(LocalPlaybackPositionMs provides position) {
            Box(Modifier.fillMaxSize()) {
                if (visible) {
                    CanvasGestures(player, actions, null, .5f, { brightness += it }, { taps++ }, { drags++ })
                }
            }
        }
    }, verify)

    private fun down(point: Offset = center) = SystemClock.uptimeMillis().also {
        touch(it, MotionEvent.ACTION_DOWN, point)
    }

    private fun doubleTap(point: Offset = center) {
        touch(down(point), MotionEvent.ACTION_UP, point)
        settle(64)
        touch(down(point), MotionEvent.ACTION_UP, point)
    }

    private fun idleUntil(deadline: Long) {
        val remaining = deadline - SystemClock.uptimeMillis()
        assertTrue("Missed deadline by ${-remaining} ms", remaining >= 0)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(remaining))
    }

    @Test fun stationaryHoldBoostsAt420AndConsumesReleaseAndFollowingTaps() = canvas {
        val start = down()
        idleUntil(start + 419)
        assertTrue(speeds.isEmpty())
        idleUntil(start + 420)
        assertEquals(listOf(2f), speeds)
        settle(400)
        val label = text("▶▶ 2.0x 倍速播放中").boundsInRoot
        assertEquals(center.x, label.center.x, 1f)
        assertTrue(label.center.y < center.y)
        val release = SystemClock.uptimeMillis()
        touch(start, MotionEvent.ACTION_UP, center)
        assertEquals(listOf(2f, null), speeds)
        assertTrue(texts("▶▶ 2.0x 倍速播放中").isEmpty())
        doubleTap()
        idleUntil(release + 299)
        touch(down(), MotionEvent.ACTION_UP, center)
        settle()
        assertEquals(0, taps)
        assertEquals(0, toggles)
        tap(center)
        assertEquals(1, taps)
        doubleTap()
        settle()
        assertEquals(1, toggles)
        assertEquals(1, taps)
    }

    @Test fun doubleTapAt300AfterReleaseUsesLatestLocalPosition() = canvas {
        player = player.copy(playbackSpeed = 1.75f)
        settle(64)
        val start = down()
        settle()
        assertEquals(listOf(2f), speeds)
        val release = SystemClock.uptimeMillis()
        touch(start, MotionEvent.ACTION_UP, center)
        position.value = 83_000L
        idleUntil(release + 300)
        doubleTap(Offset(view.width / 6f, center.y))
        settle()
        assertEquals(listOf(73_000L), seeks)
        assertEquals(0, position.subscriptionCount.value)
        assertEquals(0, taps)
    }

    @Test fun jitterKeepsDeadlineAndBoostOwnsMotionUntilCancel() = canvas {
        val start = down()
        player = player.copy(playbackSpeed = 2f)
        settle(240)
        touch(start, MotionEvent.ACTION_MOVE, center + Offset(2f, 1f))
        idleUntil(start + 420)
        assertEquals(listOf(3f), speeds)
        val end = center + Offset(view.width / 4f, 0f)
        touch(start, MotionEvent.ACTION_MOVE, end)
        text("▶▶ 3.0x 倍速播放中")
        touch(start, MotionEvent.ACTION_CANCEL, end)
        assertEquals(listOf(3f, null), speeds)
        assertTrue(texts("▶▶ 3.0x 倍速播放中").isEmpty())
        assertEquals(0, drags)
        assertTrue(seeks.isEmpty())
    }

    @Test fun shortPressAndPauseBeforeDeadlineNeverBoost() = canvas {
        val start = down()
        idleUntil(start + 419)
        touch(start, MotionEvent.ACTION_UP, center)
        settle()
        assertEquals(1, taps)
        val next = down()
        player = player.copy(isPlaying = false)
        settle(560)
        touch(next, MotionEvent.ACTION_UP, center)
        assertEquals(listOf(null, null), speeds)
    }

    @Test fun cancelBeforeDeadlineDisarmsHoldAndPausedCanvasNeverBoosts() = canvas {
        val start = down()
        settle(160)
        touch(start, MotionEvent.ACTION_CANCEL, center)
        player = player.copy(isPlaying = false)
        settle()
        val paused = down()
        settle()
        touch(paused, MotionEvent.ACTION_UP, center)
        assertEquals(listOf(null, null), speeds)
    }

    @Test fun secondFingerRestoresBeforeEitherFingerLifts() = canvas {
        val start = down()
        settle()
        assertEquals(listOf(2f), speeds)
        val event = MotionEvent.obtain(
            start, SystemClock.uptimeMillis(),
            MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2,
            Array(2) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } },
            Array(2) { MotionEvent.PointerCoords().apply { x = center.x + it * 40f; y = center.y } },
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        try {
            assertTrue(view.dispatchTouchEvent(event))
        } finally {
            event.recycle()
        }
        settle(64)
        assertEquals(listOf(2f, null), speeds)
        assertTrue(texts("▶▶ 2.0x 倍速播放中").isEmpty())
        touch(start, MotionEvent.ACTION_CANCEL, center)
    }

    @Test fun removingCanvasRestoresWithoutRelease() = canvas {
        player = player.copy(playbackSpeed = 2.5f)
        settle(64)
        down()
        settle()
        assertEquals(listOf(3f), speeds)
        visible = false
        settle(64)
        assertEquals(null, speeds.last())
        assertTrue(texts("▶▶ 2.0x 倍速播放中").isEmpty())
    }

    @Test fun volumePreviewRollbackAndSingleCommit() = canvas {
        val right = Offset(view.width * .85f, center.y)
        val lower = right + Offset(0f, view.height * .35f)
        val start = down(right)
        touch(start, MotionEvent.ACTION_MOVE, lower)
        assertEquals(.5f, volume.last().first, .001f)
        assertTrue(volume.all { it.second })
        settle(200)
        text("播放器音量  50%")
        touch(start, MotionEvent.ACTION_CANCEL, lower)
        assertEquals(1f to true, volume.last())
        settle()
        val next = down(right)
        touch(next, MotionEvent.ACTION_MOVE, lower)
        touch(next, MotionEvent.ACTION_UP, lower)
        assertEquals(.5f, volume.single { !it.second }.first, .001f)
        assertTrue(seeks.isEmpty())
    }

    @Test fun holdUsesTwoOrThreeTimesAndReleasesBackToTheConfiguredSpeed() = canvas {
        for ((base, temporary) in listOf(1f to 2f, 1.5f to 2f, 2f to 3f)) {
            player = player.copy(playbackSpeed = base)
            settle()
            speeds.clear()
            val start = down()
            idleUntil(start + 420)
            touch(start, MotionEvent.ACTION_UP, center)
            assertEquals(listOf(temporary, null), speeds)
            assertEquals(base, player.playbackSpeed, 0f)
        }
    }

    @Test fun boostVerticalStepsRestoreOnReleaseAndNeverSeek() = canvas {
        val start = down()
        settle()
        val up = center - Offset(0f, view.height / 8f)
        touch(start, MotionEvent.ACTION_MOVE, up)
        touch(start, MotionEvent.ACTION_UP, up)
        assertEquals(listOf(2f, 2.25f, null), speeds)
        assertTrue(seeks.isEmpty())
        assertTrue(volume.isEmpty())
    }

    @Test fun earlyDragsKeepLiveDownAnchorAndBrightnessRollback() = canvas {
        val start = down()
        position.value += 5_000L
        val end = center + Offset(view.width / 4f, 0f)
        touch(start, MotionEvent.ACTION_MOVE, end)
        settle()
        touch(start, MotionEvent.ACTION_UP, end)
        assertEquals(listOf(90_000L), seeks)
        settle()
        val left = Offset(view.width / 6f, center.y)
        val second = down(left)
        val higher = left - Offset(0f, view.height / 4f)
        touch(second, MotionEvent.ACTION_MOVE, higher)
        settle()
        assertTrue(brightness.last() > .5f)
        touch(second, MotionEvent.ACTION_CANCEL, higher)
        assertEquals(.5f, brightness.last())
        assertEquals(2, drags)
        assertEquals(listOf(null, null), speeds)
    }
}
