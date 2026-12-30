@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import com.sun.management.ThreadMXBean
import dev.lethewind.bilispace.model.AppSettings
import dev.lethewind.bilispace.state.BiliSettingsStore
import dev.lethewind.vibewindow.audio.PicoBridge
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.management.ManagementFactory
import java.lang.reflect.Modifier
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

/** Default-off, runtime switching, the playback-thread budget and screen placement. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SpatialSwitchTest {
    private val withJni = java.lang.Boolean.getBoolean("bilispace.testPicoJni")
    private val format = AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT)
    private val input: ByteBuffer = ByteBuffer.allocateDirect(128 * 8).order(ByteOrder.nativeOrder())
    private val block = FloatArray(256)
    private var frame = 0
    private var lastLeft = 0f
    private var lastRight = 0f

    private fun processor(enabled: Boolean, ready: () -> Boolean = { true }) =
        SpatialBinauralAudioProcessor(PicoBridge.ROUTE_B, 0f, enabled, true, { ready() }).also {
            assertEquals(format.sampleRate, it.configure(format).sampleRate)
            it.flush()
        }

    private fun SpatialBinauralAudioProcessor.feed() {
        input.clear()
        for (i in 0 until 128) {
            val x = 0.4f * sin(0.03f * frame++)
            input.putFloat(x).putFloat(x)
        }
        input.flip()
        queueInput(input)
        val output = output
        check(output.remaining() == 128 * 8) // no boxing: this helper is inside the measurement
        for (i in 0 until 256) block[i] = output.getFloat()
    }

    private fun SpatialBinauralAudioProcessor.step(blocks: Int): Float {
        var worst = 0f
        repeat(blocks) {
            feed()
            for (i in 0 until 256 step 2) {
                worst = max(worst, max(abs(block[i] - lastLeft), abs(block[i + 1] - lastRight)))
                lastLeft = block[i]
                lastRight = block[i + 1]
            }
        }
        return worst
    }

    @Test fun offByDefaultAndStoredAcrossRestarts() {
        assertFalse(SpatialAudioSettings().enabled)
        assertFalse(AppSettings().spatialAudio)
        var stored: String? = null
        val store = BiliSettingsStore({ stored }, { stored = it })
        assertFalse(store.load().spatialAudio)
        store.save(store.load().copy(spatialAudio = true))
        assertTrue(BiliSettingsStore({ stored }, { stored = it }).load().spatialAudio)
    }

    @Test fun switchedOffNeverTouchesTheEngineAndPassesPcmThroughDelayed() {
        processor(false) { error("tables must not be checked while off") }.use { p ->
            val heard = FloatArray(256 * 10)
            repeat(10) { p.feed(); block.copyInto(heard, it * 256) }
            assertEquals(48, p.kernelLatencyFrames)
            // Skip the 256-frame start fade, then compare with the input 48 frames earlier.
            for (f in 400 until 1280) assertEquals(0.4f * sin(0.03f * (f - 48)), heard[2 * f], 0f)
        }
    }

    @Test fun unreadyTablesDegradeToTheUntouchedStream() {
        val p = SpatialBinauralAudioProcessor(PicoBridge.ROUTE_B, 0f, true, true, { false })
        assertEquals(AudioFormat.NOT_SET, p.configure(format))
        p.close()
    }

    @Test fun switchingWhilePlayingCrossfadesWithoutAStep() {
        assumeTrue(withJni)
        processor(false).use { p ->
            p.step(20)
            val dry = p.step(100)
            p.setEnabled(true)
            val on = p.step(10)
            p.step(20)
            val wet = p.step(100)
            p.setEnabled(false)
            val off = p.step(10)
            val steady = max(dry, wet)
            println("steadyDry=$dry steadyWet=$wet switchOn=$on switchOff=$off")
            assertTrue("switch on $on vs $steady", on <= 2 * steady)
            assertTrue("switch off $off vs $steady", off <= 2 * steady)
            assertEquals(0, p.takeFailures())
        }
    }

    @Test fun playbackThreadAllocatesNothingAndNeverWaitsForAMonitor() {
        assumeTrue(withJni)
        assertTrue(SpatialBinauralAudioProcessor::class.java.declaredMethods.none {
            Modifier.isSynchronized(it.modifiers)
        })
        val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
        if (!bean.isThreadAllocatedMemoryEnabled) bean.isThreadAllocatedMemoryEnabled = true
        for (enabled in listOf(false, true)) processor(enabled).use { p ->
            repeat(3000) { p.feed() }
            val before = bean.currentThreadAllocatedBytes
            repeat(1000) { p.feed() }
            val allocated = bean.currentThreadAllocatedBytes - before
            println("enabled=$enabled blocks=1000 allocatedBytes=$allocated")
            assertEquals(0L, allocated)
            // Another thread owning the object's monitor must not stall playback.
            val held = CountDownLatch(1)
            val release = CountDownLatch(1)
            val holder = thread { synchronized(p) { held.countDown(); release.await(5, TimeUnit.SECONDS) } }
            assertTrue(held.await(5, TimeUnit.SECONDS))
            val started = System.nanoTime()
            p.feed()
            assertTrue(System.nanoTime() - started < 2_000_000_000L)
            release.countDown()
            holder.join()
        }
    }

    @Test fun releaseDuringPlaybackIsDeferredToThePlaybackThread() {
        assumeTrue(withJni)
        repeat(30) {
            val p = processor(true)
            val running = CountDownLatch(1)
            var failure: Throwable? = null
            val playback = thread {
                try {
                    val source = ByteBuffer.allocateDirect(128 * 8).order(ByteOrder.nativeOrder())
                    repeat(2000) {
                        source.clear()
                        p.queueInput(source)
                        p.output
                        running.countDown()
                    }
                } catch (error: Throwable) {
                    failure = error
                }
            }
            assertTrue(running.await(5, TimeUnit.SECONDS))
            p.close()
            playback.join()
            assertNull(failure)
            assertEquals(0, p.latencyFrames)
        }
    }

    private fun closes() = org.robolectric.shadows.ShadowLog.getLogsForTag("PicoAcoustics")
        .count { "event=close pending=false" in it.msg }

    @Test fun switchingOnSurvivesAFlushBeforeTheNextBlock() {
        assumeTrue(withJni)
        // Once between flush and the next block (a seek while paused), once between configure and flush.
        for (beforeFirstFlush in listOf(false, true)) {
            SpatialBinauralAudioProcessor(PicoBridge.ROUTE_B, 0f, false, true, { true }).use { p ->
                p.configure(format)
                if (beforeFirstFlush) p.setEnabled(true)
                p.flush()
                if (!beforeFirstFlush) {
                    p.feed()
                    p.setEnabled(true)
                    p.flush()
                }
                val heard = FloatArray(256 * 10)
                frame = 0
                repeat(10) { p.feed(); block.copyInto(heard, it * 256) }
                // The engine renders: the output is no longer the delayed input.
                assertTrue((400 until 1280).any { abs(heard[2 * it] - 0.4f * sin(0.03f * (it - 48))) > 0.01f })
            }
        }
    }

    @Test fun reEnablingReusesTheHeldEngine() {
        assumeTrue(withJni)
        processor(true).use { p ->
            p.step(10)
            val before = closes()
            repeat(5) {
                p.setEnabled(false)
                p.step(10)
                p.setEnabled(true)
                p.step(10)
            }
            assertEquals(before, closes())
        }
    }

    @Test fun aNonFinalDrainKeepsTheDelayedFramesWhileOff() {
        processor(false) { true }.use { p ->
            p.setFinalStream(false)
            repeat(10) { p.feed() }
            p.queueEndOfStream()
            while (!p.isEnded) p.output
            p.flush()
            val resumed = frame
            p.feed()
            // Past the start fade, the first 48 frames are the ones queued before the drain.
            for (f in 0 until 48) {
                val expected = 0.4f * sin(0.03f * (resumed - 48 + f))
                val blend = 1f - (256 - (f + 1)) / 256f
                val held = 0.4f * sin(0.03f * (resumed - 49))
                assertEquals(held + (expected - held) * blend, block[2 * f], 1e-4f)
            }
        }
    }

    @Test fun screenDirectionMovesTheVirtualSpeakers() {
        assumeTrue(withJni)
        fun ears(azimuth: Float): Pair<Double, Double> = processor(true).use { p ->
            p.offerScreen(azimuth, 1f)
            var left = 0.0
            var right = 0.0
            repeat(200) {
                p.feed()
                if (it >= 100) for (i in 0 until 256 step 2) {
                    left += block[i] * block[i]
                    right += block[i + 1] * block[i + 1]
                }
            }
            left to right
        }
        val toTheRight = ears(1.5f)
        val toTheLeft = ears(-1.5f)
        assertTrue(toTheRight.second > toTheRight.first)
        assertTrue(toTheLeft.first > toTheLeft.second)
    }
}
