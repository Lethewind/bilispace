package dev.lethewind.bilispace.ui

import android.app.Application
import androidx.compose.ui.unit.IntSize
import dev.lethewind.bilispace.model.DanmakuItem
import dev.lethewind.bilispace.model.DanmakuMode
import dev.lethewind.bilispace.model.DanmakuSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DanmakuSelfEchoTest {

    private fun newEngine(startMs: Long): DanmakuEngine = DanmakuEngine().apply {
        viewport = IntSize(1920, 1080)
        onPositionReported(startMs, 1_000_000_000L)
        clock.setPlayback(playing = true, playbackSpeed = 1f, nowNanos = 1_000_000_000L)
    }

    @Test
    fun selfDanmakuAppendedAfterNetworkDelayEchoesImmediatelyWithoutClearingFlyingItems() {
        val engine = newEngine(startMs = 5_000L)
        val settings = DanmakuSettings(enabled = true, maxOnScreen = 48)
        val flying = DanmakuItem(1L, 5_000L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "前排打卡")
        val future = DanmakuItem(2L, 8_000L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "高能预警")

        engine.setSource(listOf(flying, future))
        engine.step(1_000_000_000L, settings, density = 2f, fontScale = 1f)
        assertEquals(listOf(1L), engine.activeItems.map { it.id })

        // Simulate 650ms network round-trip during playback: playback moved to 5650ms,
        // while the self item carries an older timestamp (5000ms) > 200ms behind displayMs.
        engine.step(1_650_000_000L, settings, density = 2f, fontScale = 1f)
        val selfPost = DanmakuItem(-99L, 5_000L, DanmakuMode.TOP, 25, 0xFB7299, "刚发的弹幕", isSelf = true)
        engine.setSource(listOf(flying, selfPost, future))
        engine.step(1_680_000_000L, settings, density = 2f, fontScale = 1f)

        val ids = engine.activeItems.map { it.id }
        assertTrue("Existing flying danmaku must not be cleared on append", 1L in ids)
        assertTrue("Self danmaku must appear immediately even after >200ms round-trip", -99L in ids)
        assertEquals("Self danmaku must not be duplicated", 1, ids.count { it == -99L })

        // Next frame must not duplicate either item.
        engine.step(1_750_000_000L, settings, density = 2f, fontScale = 1f)
        assertEquals(1, engine.activeItems.count { it.id == 1L })
        assertEquals(1, engine.activeItems.count { it.id == -99L })
    }

    @Test
    fun selfDanmakuOnPreviouslyEmptyVideoAppearsImmediately() {
        val engine = newEngine(startMs = 3_000L)
        val settings = DanmakuSettings(enabled = true)
        engine.setSource(emptyList())
        engine.step(1_000_000_000L, settings, density = 2f, fontScale = 1f)

        val selfPost = DanmakuItem(-101L, 3_000L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "第一条弹幕", isSelf = true)
        engine.setSource(listOf(selfPost))
        engine.step(1_050_000_000L, settings, density = 2f, fontScale = 1f)

        assertEquals(listOf(-101L), engine.activeItems.map { it.id })
    }

    @Test
    fun filterUpdateKeepsSurvivingFlyingItemsAndDropsRemovedOnes() {
        val engine = newEngine(startMs = 4_000L)
        val settings = DanmakuSettings(enabled = true)
        val kept = DanmakuItem(10L, 4_000L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "留下来")
        val blocked = DanmakuItem(11L, 4_000L, DanmakuMode.TOP, 25, 0xFFFFFF, "剧透警告")

        engine.setSource(listOf(kept, blocked))
        engine.step(1_000_000_000L, settings, density = 2f, fontScale = 1f)
        assertEquals(setOf(10L, 11L), engine.activeItems.map { it.id }.toSet())

        engine.setSource(listOf(kept))
        engine.step(1_100_000_000L, settings, density = 2f, fontScale = 1f)
        assertEquals(listOf(10L), engine.activeItems.map { it.id })
    }

    @Test
    fun switchingVideoSourceClearsOldFlyingDanmaku() {
        val engine = newEngine(startMs = 2_000L)
        val settings = DanmakuSettings(enabled = true)
        val videoA = DanmakuItem(20L, 2_000L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "视频A弹幕")
        val videoB = DanmakuItem(30L, 2_000L, DanmakuMode.SCROLL, 25, 0xFFFFFF, "视频B弹幕")

        engine.setSource(listOf(videoA))
        engine.step(1_000_000_000L, settings, density = 2f, fontScale = 1f)
        assertTrue(engine.activeItems.any { it.id == 20L })

        engine.setSource(listOf(videoB))
        engine.step(1_050_000_000L, settings, density = 2f, fontScale = 1f)
        assertFalse(engine.activeItems.any { it.id == 20L })
        assertTrue(engine.activeItems.any { it.id == 30L })
    }
}
