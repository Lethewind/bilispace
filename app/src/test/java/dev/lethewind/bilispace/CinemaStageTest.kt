package dev.lethewind.bilispace

import com.pico.spatial.core.ecs.video.VideoDimensionMode
import dev.lethewind.bilispace.cinema.*
import dev.lethewind.bilispace.model.*
import dev.lethewind.bilispace.state.BiliSettingsStore
import dev.lethewind.bilispace.state.newPlayer
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

@OptIn(ExperimentalCoroutinesApi::class)
class CinemaStageTest {
    @Test fun oldPreferencesAndUnknownEnvironmentsRemainUsable() {
        var data = """{"gridColumns":5,"subtitlesEnabled":false}"""
        val store = BiliSettingsStore({ data }, { data = it })
        val old = store.load()
        assertEquals(AppSettings(gridColumns = 5, subtitlesEnabled = false), old)
        assertFalse(old.alwaysShowPlayerControls)
        assertEquals(CinemaEnvironment.THEATER, old.cinemaEnvironment)
        assertEquals(1f, old.cinemaScreenScale)
        data = """{"cinemaEnvironment":"future","cinemaScreenScale":0.1,"gridColumns":3}"""
        assertEquals(AppSettings(gridColumns = 3, cinemaScreenScale = 0.75f), store.load())
        store.save(AppSettings(cinemaScreenScale = 2f))
        assertEquals(1.45f, store.load().cinemaScreenScale)
        store.save(AppSettings(cinemaScreenScale = Float.NaN))
        assertEquals(1f, store.load().cinemaScreenScale)
    }

    @Test fun screenScalingRequiresAdjustmentAndAccumulatesOnlyValidFactors() {
        val gesture = CinemaScaleGesture { 0L }
        gesture.begin(1f)
        gesture.adjust(1.2f)
        assertNull(gesture.preview)
        gesture.setAdjustmentMode(true)
        gesture.begin(Float.NaN)
        assertNull(gesture.preview)
        gesture.begin(1.2f)
        gesture.adjust(1.1f)
        gesture.adjust(0.9f)
        for (bad in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            gesture.adjust(bad)
        }
        assertEquals(1.188f, checkNotNull(gesture.preview), 0.00001f)
        gesture.adjust(Float.MAX_VALUE)
        assertEquals(1.45f, gesture.preview)
        gesture.adjust(0.9f)
        assertEquals(1.305f, checkNotNull(gesture.preview), 0.00001f)
        gesture.adjust(Float.MIN_VALUE)
        assertEquals(0.75f, gesture.preview)
    }

    @Test fun releaseSavesContinuousSizeOnceAndSuppressesResidualTaps() {
        var now = 100L
        var writes = 0
        var data = """{"cinemaScreenScale":1.2,"gridColumns":5}"""
        val store = BiliSettingsStore({ data }, { data = it; writes++ })
        val gesture = CinemaScaleGesture { now }
        gesture.setAdjustmentMode(true)
        gesture.begin(store.load().cinemaScreenScale)
        gesture.adjust(1.19f)
        assertFalse(gesture.canTap())
        assertEquals(0, writes)
        assertEquals(1.2f, store.load().cinemaScreenScale)
        repeat(2) {
            gesture.finish { scale -> store.save(store.load().copy(cinemaScreenScale = scale)) }
        }
        gesture.cancel()
        assertEquals(1, writes)
        assertNull(gesture.preview)
        assertEquals(1.428f, store.load().newPlayer().cinemaScreenScale, 0.00001f)
        assertEquals(5, store.load().gridColumns)
        assertEquals(143, gesture.savedPercent)
        now += 299
        assertFalse(gesture.canTap())
        now++
        assertTrue(gesture.canTap())
    }

    @Test fun cancellationModeExitAndUnchangedReleaseNeverWrite() {
        val gesture = CinemaScaleGesture { 50L }
        gesture.setAdjustmentMode(true)
        gesture.begin(1.13f)
        gesture.adjust(1.1f)
        gesture.cancel()
        gesture.cancel()
        gesture.finish { fail("late release after cancel") }
        assertNull(gesture.preview)
        assertFalse(gesture.canTap())
        gesture.begin(1.13f)
        assertEquals(1.13f, gesture.preview)
        gesture.finish { fail("no movement") }
        gesture.begin(1.13f)
        gesture.adjust(0.5f)
        gesture.setAdjustmentMode(false)
        gesture.adjust(1.1f)
        gesture.finish { fail("mode closed") }
        assertNull(gesture.preview)
        assertNull(gesture.savedPercent)
    }

    @Test fun cinemaPreferencesPersistButStereoAndStageArePerVideo() {
        var data = ""
        val store = BiliSettingsStore({ data }, { data = it })
        for (env in CinemaEnvironment.entries) {
            val next = AppSettings(cinemaEnvironment = env, cinemaScreenScale = 1.2f, alwaysShowPlayerControls = true)
            store.save(next)
            assertEquals(next, store.load())
            val player = store.load().newPlayer()
            assertEquals(env, player.cinemaEnvironment)
            assertEquals(1.2f, player.cinemaScreenScale)
            assertFalse(player.theaterStageActive)
            assertEquals(Video3dMode.MONO, player.video3dMode)
        }
    }

    @Test fun sdkDimensionsAndPerEyeAspect() {
        assertEquals(VideoDimensionMode.MONO, Video3dMode.MONO.dimension())
        assertEquals(VideoDimensionMode.SIDE_BY_SIDE, Video3dMode.SIDE_BY_SIDE.dimension())
        assertEquals(VideoDimensionMode.TOP_AND_DOWN, Video3dMode.TOP_AND_DOWN.dimension())
        for (mode in Video3dMode.entries) {
            assertEquals(DEFAULT_ASPECT, screenAspect(0, 0, 1f, mode))
            assertEquals(DEFAULT_ASPECT, screenAspect(1920, 1080, 1f, mode))
        }
        assertEquals(DEFAULT_ASPECT, screenAspect(3840, 1080, 1f, Video3dMode.SIDE_BY_SIDE))
        assertEquals(DEFAULT_ASPECT, screenAspect(1920, 2160, 1f, Video3dMode.TOP_AND_DOWN))
        assertEquals(4f / 3f, screenAspect(320, 480, 2f, Video3dMode.MONO))
    }

    @Test fun rawVertexBufferHasPositionNormalAndUvAtDeclaredByteOffsets() {
        val mesh = CurvedScreenMesh(DEFAULT_ASPECT, 1f)
        val count = mesh.positions.size / 3
        val bytes = ByteBuffer.allocateDirect(count * 32)
        mesh.writeVertices(bytes)
        bytes.order(ByteOrder.nativeOrder())
        repeat(count) { i ->
            repeat(3) { j ->
                assertEquals(mesh.positions[i * 3 + j], bytes.getFloat(i * 32 + j * 4))
                assertEquals(mesh.normals[i * 3 + j], bytes.getFloat(i * 32 + 12 + j * 4))
            }
            repeat(2) { j -> assertEquals(mesh.uv[i * 2 + j], bytes.getFloat(i * 32 + 24 + j * 4)) }
        }
    }

    @Test fun stageReopensOnlyAfterOldSurfaceIsDisposed() = runTest {
        val events = mutableListOf<String>()
        val host = CinemaStageHost(this, { events.add("finish $it") },
            { events.add("mixed $it"); true }, { events.add("close") })
        host.show(false)
        host.show(false)
        host.show(true)
        runCurrent()
        assertEquals(listOf("mixed false", "close"), events)
        host.onDisposed()
        runCurrent()
        assertTrue(host.active)
        host.exit()
        runCurrent()
        host.onDisposed()
        advanceUntilIdle()
        assertFalse(host.active)
        assertEquals(listOf("mixed false", "close", "mixed true", "close", "finish false"), events)
    }

    @Test fun systemBackAndDeniedEntryResetWithoutDoubleClose() = runTest {
        val results = mutableListOf<Boolean>()
        val host = CinemaStageHost(this, { results.add(it) }, { !it }, { fail("extra close") })
        host.show(false)
        host.onDisposed()
        advanceUntilIdle()
        assertFalse(host.active)
        host.show(true)
        advanceUntilIdle()
        assertFalse(host.active)
        assertEquals(listOf(false, true), results)
    }

    @Test fun persistedRoundingOutsideScaleRangeStillAllowsAdjustment() {
        val gesture = CinemaScaleGesture { 0L }
        gesture.setAdjustmentMode(true)
        gesture.begin(1.450001f)
        assertEquals(1.45f, gesture.preview)
        gesture.adjust(0.9f)
        assertEquals(1.305f, gesture.preview!!, 0.00001f)
        gesture.cancel()
        gesture.begin(0.749999f)
        assertEquals(0.75f, gesture.preview)
        gesture.finish { fail("rounding alone must not write preferences") }
    }

    @Test fun subtitleSafetyNeverExpandsUserAreaOrChangesPreferences() {
        val original = DanmakuSettings(displayAreaFraction = 1f, showBottom = true)
        val player = PlayerUiState(subtitleAvailable = true, danmakuSettings = original)
        assertEquals(original.copy(displayAreaFraction = 0.75f, showBottom = false), player.cinemaDanmaku())
        assertSame(original, player.copy(subtitlesEnabled = false).cinemaDanmaku())
        assertSame(original, player.copy(subtitleAvailable = false).cinemaDanmaku())
        val narrow = player.copy(danmakuSettings = original.copy(displayAreaFraction = 0.4f))
        assertEquals(0.4f, narrow.cinemaDanmaku().displayAreaFraction)
    }

    @Test fun danmakuLayoutStaysInFrontOfCurvedScreenAndScalesAcrossPresetsAndAspects() {
        val standard = computeCinemaDanmakuLayout(screenScale = 1.0f, aspect = DEFAULT_ASPECT)
        val giant = computeCinemaDanmakuLayout(screenScale = 1.2f, aspect = DEFAULT_ASPECT)
        val imax = computeCinemaDanmakuLayout(screenScale = 1.4f, aspect = DEFAULT_ASPECT)

        for (layout in listOf(standard, giant, imax)) {
            assertEquals(0f, layout.positionX, 0f)
            assertTrue("Danmaku must sit in front of curved screen edges", layout.positionZ > layout.screenFrontZ)
            assertTrue("Danmaku must stay behind the floating controls bar", layout.positionZ < CINEMA_CONTROLS_Z)
            assertTrue("Danmaku covers the upper/main viewing area", layout.positionY > 0f)
            assertEquals(layout.scaleX, layout.scaleY, 1e-6f)
            assertEquals(layout.scaleX, layout.scaleZ, 1e-6f)
            assertTrue(layout.scaleX > 0f && layout.scaleX.isFinite())
            assertTrue(layout.panelWidthDp in 320..2048)
            assertTrue(layout.panelHeightDp in 320..2048)
            assertTrue("Landscape danmaku panel should be wider than tall", layout.panelWidthDp > layout.panelHeightDp)
        }

        // Larger screen presets protrude further forward (+Z) and expand both scale and vertical lift.
        assertTrue(standard.positionZ < giant.positionZ && giant.positionZ < imax.positionZ)
        assertTrue(standard.scaleX < giant.scaleX && giant.scaleX < imax.scaleX)
        assertTrue(standard.positionY < giant.positionY && giant.positionY < imax.positionY)

        // Portrait 9:16 caps screen height and narrows width without stretching danmaku glyphs.
        val portrait = computeCinemaDanmakuLayout(screenScale = 1.0f, aspect = 9f / 16f)
        assertTrue(portrait.positionZ > portrait.screenFrontZ)
        assertTrue(portrait.positionZ < standard.positionZ)
        assertEquals(portrait.scaleX, portrait.scaleY, 1e-6f)
        assertTrue("Portrait danmaku panel should be taller than wide", portrait.panelHeightDp > portrait.panelWidthDp)
        assertTrue(portrait.scaleX < standard.scaleX)

        // Ultrawide 21:9 keeps uniform glyph scale and a lower vertical height than 16:9.
        val ultrawide = computeCinemaDanmakuLayout(screenScale = 1.0f, aspect = 21f / 9f)
        assertTrue(ultrawide.positionZ > ultrawide.screenFrontZ)
        assertEquals(ultrawide.scaleX, ultrawide.scaleY, 1e-6f)
        assertTrue(ultrawide.panelHeightDp < standard.panelHeightDp)
        assertTrue(ultrawide.positionY < standard.positionY)

        // Degenerate values fall back cleanly to valid finite geometry.
        val fallback = computeCinemaDanmakuLayout(screenScale = Float.NaN, aspect = -1f)
        assertEquals(standard, fallback)
    }

    @Test fun readyAndRapidStyleChangesAreScopedToOneOpening() = runTest {
        val styles = mutableListOf<Boolean>()
        val result = mutableListOf<Boolean>()
        val host = CinemaStageHost(this, { result.add(it) }, { styles.add(it); true }, {})
        host.show(false)
        assertEquals(CinemaStageHost.State.Opening, host.state)
        val first = checkNotNull(CinemaStageHost.sceneSession(false))
        first.onReady()
        runCurrent()
        assertEquals(CinemaStageHost.State.Open, host.state)
        host.show(true)
        runCurrent()
        assertEquals(CinemaStageHost.State.Closing, host.state)
        host.show(false)
        host.show(true)
        first.onDisposed()
        runCurrent()
        val second = checkNotNull(CinemaStageHost.sceneSession(true))
        first.onFailed()
        first.onDisposed()
        second.onReady()
        runCurrent()
        assertEquals(CinemaStageHost.State.Open, host.state)
        assertEquals(listOf(false, true), styles)
        second.onDisposed()
        advanceUntilIdle()
        assertEquals(listOf(false), result)
        assertEquals(CinemaStageHost.State.Idle, host.state)
    }

    @Test fun openingTimeoutAndMissingReadyForceCloseAndClearActive() = runTest {
        for (hang in listOf(true, false)) {
            var closes = 0
            val results = mutableListOf<Boolean>()
            lateinit var host: CinemaStageHost
            host = CinemaStageHost(this, { results.add(it) }, { if (hang) awaitCancellation() else true },
                { closes++; host.onDisposed() })
            host.show(false)
            advanceUntilIdle()
            assertFalse(host.active)
            assertEquals(1, closes)
            assertEquals(listOf(true), results)
        }
    }

    @Test fun silentStageStaysOpenOnlyWhileItsSceneIsLive() = runTest {
        var live = true
        val results = mutableListOf<Boolean>()
        lateinit var host: CinemaStageHost
        host = CinemaStageHost(this, { results.add(it) }, { true }, { host.onDisposed() })
        host.show(false)
        checkNotNull(CinemaStageHost.sceneSession(false)).onReady { live }
        advanceTimeBy(90_001)
        assertEquals(CinemaStageHost.State.Open, host.state)
        live = false
        advanceUntilIdle()
        assertEquals(listOf(true), results)
        assertFalse(host.active)
    }

    @Test fun sceneFailureRetriesCloseThenReturnsToWindow() = runTest {
        var closes = 0
        val results = mutableListOf<Boolean>()
        lateinit var host: CinemaStageHost
        host = CinemaStageHost(this, { results.add(it) }, { true }, {
            if (++closes == 1) error("busy")
            host.onDisposed()
        })
        host.show(false)
        checkNotNull(CinemaStageHost.sceneSession(false)).onFailed()
        advanceUntilIdle()
        assertEquals(2, closes)
        assertEquals(listOf(true), results)
        assertFalse(host.active)
    }

    @Test fun stuckCloseOrMissingDisposeForcesReleaseWithoutReopening() = runTest {
        for (hang in listOf(true, false)) {
            var opens = 0
            var closes = 0
            var releases = 0
            val results = mutableListOf<Boolean>()
            val host = CinemaStageHost(this, { results.add(it) }, { opens++; true }, {
                closes++
                if (hang) awaitCancellation()
            })
            host.show(false)
            val scene = checkNotNull(CinemaStageHost.sceneSession(false))
            scene.releaseScene = { releases++ }
            scene.onReady()
            runCurrent()
            host.show(true)
            advanceUntilIdle()
            assertEquals(1, opens)
            assertEquals(2, closes)
            assertEquals(1, releases)
            assertEquals(listOf(true), results)
            assertFalse(host.active)
            assertNull(CinemaStageHost.sceneSession(false))
        }
    }
}
