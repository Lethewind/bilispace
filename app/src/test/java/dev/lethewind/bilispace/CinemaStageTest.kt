package dev.lethewind.bilispace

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
    private fun CinemaStageHost.mount(mixed: Boolean = false): StageSession {
        val session = checkNotNull(current)
        return checkNotNull(claimSession(session.requestId, mixed, Any()))
    }

    private fun StageSession.onReady(live: () -> Boolean = { true }) = onSceneReady {
        CinemaVideoSample(if (live()) CinemaVideoStatus.VideoReady else CinemaVideoStatus.Detached)
    }

    @Test fun panelAndScreenAreExclusiveAndInterruptedHandsRestoreTheirOwnSnapshot() {
        var now = 0L
        val g = CinemaScaleGesture { now }
        g.beginPanel(PanelHandle.MOVE)
        g.movePanel(100f, 100f)
        assertEquals(PanelPose(), g.panel)
        g.setAdjustmentMode(true)
        g.beginPanel(PanelHandle.MOVE)
        g.begin(1f)
        assertNull(g.preview)
        g.beginPanel(PanelHandle.ROTATE)
        g.finishPanel(commit = false, target = PanelHandle.ROTATE)
        g.movePanel(1_000f, -500f)
        g.movePanel(Float.NaN, 2f)
        g.rotatePanel(8f)
        assertEquals(PanelPose(.4f, .25f), g.panel)
        g.finishPanel(true)
        g.finishPanel(false)
        now = 299
        assertFalse(g.canTap())
        now++
        assertTrue(g.canTap())
        g.beginPanel(PanelHandle.ROTATE)
        g.rotatePanel(-28f)
        g.rotatePanel(Float.POSITIVE_INFINITY)
        assertEquals(-25f, g.panel.yaw)
        g.finishPanel(false)
        assertEquals(0f, g.panel.yaw)
        g.beginPanel(PanelHandle.ROTATE)
        g.rotatePanel(3f)
        g.finishPanel(true)
        assertEquals(0f, g.panel.yaw)
        now += 300
        repeat(9) { g.nudge(5f) }
        assertEquals(25f, g.panel.yaw)
        g.beginPanel(PanelHandle.MOVE)
        g.movePanel(-1000f, 1000f)
        assertEquals(PanelPose(-.4f, -.25f, 25f), g.panel)
        g.setAdjustmentMode(false)
        assertEquals(PanelPose(.4f, .25f, 25f), g.panel)
        g.centerPanel()
        assertEquals(PanelPose(), g.panel)
    }

    @Test fun pinchDeadZoneAccumulatesAndSnapsOnlyOnce() {
        val g = CinemaScaleGesture { 0L }
        g.setAdjustmentMode(true)
        g.begin(1f)
        g.adjust(1.049f)
        assertEquals(1f, g.preview)
        g.finish { fail("jitter committed") }
        for (legacy in listOf(.75f, 1.45f)) {
            g.begin(legacy)
            g.adjust(1.01f)
            g.adjust(.99f)
            assertEquals(legacy, g.preview)
            g.finish { fail("stationary old preference changed") }
        }
        g.begin(1f)
        g.adjust(1.05f)
        assertEquals(1.05f, g.preview)
        g.adjust(1.1f)
        g.beginPanel(PanelHandle.MOVE)
        g.movePanel(100f, 100f)
        assertEquals(PanelPose(), g.panel)
        val saved = mutableListOf<Float>()
        repeat(2) { g.finish { saved += it } }
        assertEquals(listOf(1.2f), saved)
    }

    @Test fun oldPreferencesAndUnknownEnvironmentsRemainUsable() {
        var data = """{"gridColumns":5,"subtitlesEnabled":false}"""
        val store = BiliSettingsStore({ data }, { data = it })
        val old = store.load()
        assertEquals(AppSettings(gridColumns = 5, subtitlesEnabled = false), old)
        assertFalse(old.alwaysShowPlayerControls)
        assertFalse(old.danmakuSettings.protectPicture)
        store.save(old.copy(danmakuSettings = old.danmakuSettings.copy(protectPicture = true)))
        assertTrue(store.load().newPlayer().danmakuSettings.protectPicture)
        // Settings saved before 1.5.1 have no such key and keep the curve.
        assertTrue(old.danmakuSettings.curved)
        store.save(old.copy(danmakuSettings = old.danmakuSettings.copy(curved = false, fontScale = 1.25f, opacity = 0.55f)))
        with(store.load().newPlayer().danmakuSettings) {
            assertFalse(curved)
            assertEquals(1.25f, fontScale, 0f)
            assertEquals(0.55f, opacity, 0f)
        }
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
        assertEquals(1.4f, gesture.preview)
        gesture.adjust(0.9f)
        assertEquals(1.26f, checkNotNull(gesture.preview), 0.00001f)
        gesture.adjust(Float.MIN_VALUE)
        assertEquals(0.8f, gesture.preview)
    }

    @Test fun releaseSavesSnappedSizeOnceAndSuppressesResidualTaps() {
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
        assertEquals(1.4f, store.load().newPlayer().cinemaScreenScale, 0.00001f)
        assertEquals(5, store.load().gridColumns)
        assertEquals(140, gesture.savedPercent)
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

    @Test fun perEyeAspect() {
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
            { events.add("mixed ${it.mixed}"); CinemaOpenResult.Allowed }, { events.add("close") })
        host.show(false)
        host.mount()
        host.show(false)
        host.show(true)
        runCurrent()
        assertEquals(listOf("mixed false", "close"), events)
        checkNotNull(host.current).onDisposed()
        runCurrent()
        assertTrue(host.active)
        host.mount(true)
        host.exit()
        runCurrent()
        checkNotNull(host.current).onDisposed()
        advanceUntilIdle()
        assertFalse(host.active)
        assertEquals(listOf("mixed false", "close", "mixed true", "close", "finish false"), events)
    }

    @Test fun systemBackAndDeniedEntryResetWithoutDoubleClose() = runTest {
        val results = mutableListOf<Boolean>()
        val host = CinemaStageHost(this, { results.add(it) }, { if (it.mixed) CinemaOpenResult.NotAllowed else CinemaOpenResult.Allowed }, { fail("extra close") })
        host.show(false)
        checkNotNull(host.current).onDisposed()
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
        val host = CinemaStageHost(this, { result.add(it) }, { styles.add(it.mixed); CinemaOpenResult.Allowed }, {})
        host.show(false)
        assertEquals(CinemaStageHost.State.Opening, host.state)
        val first = host.mount()
        first.onReady()
        runCurrent()
        assertEquals(CinemaStageHost.State.Presenting, host.state)
        host.show(true)
        runCurrent()
        assertEquals(CinemaStageHost.State.Closing, host.state)
        host.show(false)
        host.show(true)
        first.onDisposed()
        runCurrent()
        val second = host.mount(true)
        first.onFailed()
        first.onDisposed()
        second.onReady()
        runCurrent()
        assertEquals(CinemaStageHost.State.Presenting, host.state)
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
            host = CinemaStageHost(this, { results.add(it) }, { if (hang) awaitCancellation() else CinemaOpenResult.Allowed },
                { closes++; checkNotNull(host.current).onDisposed() })
            host.show(false)
            host.mount()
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
        host = CinemaStageHost(this, { results.add(it) }, { CinemaOpenResult.Allowed }, { checkNotNull(host.current).onDisposed() })
        host.show(false)
        host.mount().onReady { live }
        advanceTimeBy(90_001)
        assertEquals(CinemaStageHost.State.Presenting, host.state)
        live = false
        advanceUntilIdle()
        assertEquals(listOf(true), results)
        assertFalse(host.active)
    }

    @Test fun sceneFailureRetriesCloseThenReturnsToWindow() = runTest {
        var closes = 0
        val results = mutableListOf<Boolean>()
        lateinit var host: CinemaStageHost
        host = CinemaStageHost(this, { results.add(it) }, { CinemaOpenResult.Allowed }, {
            if (++closes == 1) error("busy")
            checkNotNull(host.current).onDisposed()
        })
        host.show(false)
        host.mount().onFailed()
        advanceUntilIdle()
        assertEquals(2, closes)
        assertEquals(listOf(true), results)
        assertFalse(host.active)
    }

    @Test fun stuckCloseOrMissingDisposeKeepsRecoveryOwnerWithoutReopening() = runTest {
        for (hang in listOf(true, false)) {
            var opens = 0
            var closes = 0
            var releases = 0
            val results = mutableListOf<Boolean>()
            val host = CinemaStageHost(this, { results.add(it) }, { opens++; CinemaOpenResult.Allowed }, {
                closes++
                if (hang) awaitCancellation()
            })
            host.show(false)
            val scene = host.mount()
            scene.releaseScene = { releases++ }
            scene.onReady()
            runCurrent()
            host.show(true)
            advanceUntilIdle()
            assertEquals(1, opens)
            assertEquals(1, closes)
            assertEquals(1, releases)
            assertEquals(CinemaStageHost.State.Recovery, host.state)
            assertTrue(host.active)
            assertSame(scene, host.current)
            assertTrue(results.isEmpty())
            host.exit()
            runCurrent()
            assertEquals(2, closes)
            scene.onDisposed()
            advanceUntilIdle()
            assertEquals(listOf(false), results)
            assertFalse(host.active)
            assertNull(host.current)
        }
    }

    @Test fun stageCloseDetachesPanelsSynchronouslyAndAwaitsPanelDisposalBeforeCloseStage() = runTest {
        val events = mutableListOf<String>()
        lateinit var host: CinemaStageHost
        host = CinemaStageHost(this, { events.add("finish $it") }, { CinemaOpenResult.Allowed }, {
            events.add("closeStage")
            checkNotNull(host.current).onDisposed()
        })
        host.show(false)
        val session = host.mount()
        session.retirePanels = { events.add("retirePanels") }
        session.onReady()
        runCurrent()

        // Calling exit() retires the AttachmentPanels immediately on Main, before closeStage().
        host.exit()
        assertEquals(listOf("retirePanels"), events)
        runCurrent()
        // closeStage() waits until the Compose release pass acknowledges panel detachment.
        assertEquals(listOf("retirePanels"), events)

        session.onPanelsDetached()
        advanceUntilIdle()
        assertEquals(listOf("retirePanels", "closeStage", "finish false"), events)
        assertFalse(host.active)
    }

    @Test fun environmentSwitchDetachesOldPanelsBeforeClosingAndReopeningStage() = runTest {
        val events = mutableListOf<String>()
        lateinit var host: CinemaStageHost
        host = CinemaStageHost(this, { events.add("finish $it") }, { session ->
            events.add("open:${session.mixed}")
            CinemaOpenResult.Allowed
        }, {
            events.add("closeStage")
            checkNotNull(host.current).onDisposed()
        })
        host.show(false)
        val first = host.mount()
        first.retirePanels = {
            events.add("retire:false")
            first.onPanelsDetached()
        }
        first.onReady()
        runCurrent()

        // Switch from full theater to passthrough mixed mode.
        host.show(true)
        runCurrent()
        val second = host.mount(true)
        second.retirePanels = {
            events.add("retire:true")
            second.onPanelsDetached()
        }
        second.onReady()
        runCurrent()
        host.exit()
        advanceUntilIdle()

        assertEquals(
            listOf("open:false", "retire:false", "closeStage", "open:true", "retire:true", "closeStage", "finish false"),
            events,
        )
        assertFalse(host.active)
    }

    @Test fun earlyExitDuringOpeningDoesNotLatchAndRetiresPanelsOnMount() = runTest {
        val events = mutableListOf<String>()
        val openGate = CompletableDeferred<CinemaOpenResult>()
        lateinit var host: CinemaStageHost
        host = CinemaStageHost(this, { events.add("finish $it") }, { openGate.await() }, {
            events.add("closeStage")
            checkNotNull(host.current).onDisposed()
        })

        host.show(false)
        val session = host.mount()

        // Exit while stage is still opening and before CinemaStageScene has registered retirePanels.
        host.exit()
        assertTrue(session.exitRequested)
        assertFalse(session.panelsDetached.isCompleted)

        // Stage finishes opening and scene mounts; registering callbacks must immediately retire panels.
        openGate.complete(CinemaOpenResult.Allowed)
        session.releaseScene = { events.add("releaseScene") }
        session.retirePanels = { events.add("retirePanels") }
        assertEquals(listOf("retirePanels"), events)

        // closeAndAwait must still wait for panelsDetached before destroying scene root or calling closeStage.
        runCurrent()
        assertEquals(listOf("retirePanels"), events)

        session.onPanelsDetached()
        advanceUntilIdle()
        assertEquals(listOf("retirePanels", "releaseScene", "closeStage", "finish false"), events)
        assertFalse(host.active)
    }

    @Test fun stageCloseDetachesPanelsBeforeDestroyingSceneRootAndClosingStage() = runTest {
        val events = mutableListOf<String>()
        lateinit var host: CinemaStageHost
        host = CinemaStageHost(this, { events.add("finish $it") }, { CinemaOpenResult.Allowed }, {
            events.add("closeStage")
            checkNotNull(host.current).onDisposed()
        })

        host.show(false)
        val session = host.mount()
        session.releaseScene = { events.add("releaseScene") }
        session.retirePanels = { events.add("retirePanels") }
        session.onReady()
        runCurrent()

        host.exit()
        runCurrent()
        // Only panel retirement has run; scene root destroy and closeStage wait for panelsDetached.
        assertEquals(listOf("retirePanels"), events)

        session.onPanelsDetached()
        advanceUntilIdle()
        assertEquals(listOf("retirePanels", "releaseScene", "closeStage", "finish false"), events)
        assertFalse(host.active)
    }

    @Test fun activeOpeningFailureExitsImmediatelyWithoutWaitingForOpeningTimeout() = runTest {
        var closes = 0
        val results = mutableListOf<Boolean>()
        lateinit var host: CinemaStageHost
        host = CinemaStageHost(this, { results.add(it) }, { CinemaOpenResult.Allowed }, {
            closes++
            checkNotNull(host.current).onDisposed()
        })

        host.show(false)
        val session = host.mount()
        // Simulate active opening encountering null media and calling onFailed() immediately.
        assertFalse(session.exitRequested)
        session.onFailed()
        advanceUntilIdle()

        assertTrue("Failure must abort opening immediately without hitting 15s timeout", currentTime < 15_000L)
        assertEquals(1, closes)
        assertEquals(listOf(true), results)
        assertFalse(host.active)
    }

    @Test fun controlsPoseStaysAboveTheaterFloorAcrossAllPresetsAndAspects() {
        val scales = listOf(0.75f, 1.0f, 1.2f, 1.4f, 1.45f, Float.NaN, -2f, 9f)
        val aspects = listOf(9f / 16f, 4f / 3f, DEFAULT_ASPECT, 21f / 9f, 0.2f, 5.0f, Float.NaN)
        for (scale in scales) {
            for (aspect in aspects) {
                val pose = computeCinemaControlsPose(scale, aspect)
                assertTrue("positionY must be finite for scale=$scale aspect=$aspect", pose.positionY.isFinite())
                assertTrue("pitchHalfRad must be finite", pose.pitchHalfRad.isFinite())
                assertTrue("Controls must tilt upward toward viewer", pose.pitchHalfRad < 0f)
                val panelBottomY = pose.positionY - CINEMA_CONTROLS_HALF_HEIGHT_M
                assertTrue(
                    "Controls panel bottom ($panelBottomY) clipped into/below theater floor ($CINEMA_FLOOR_Y) at scale=$scale aspect=$aspect",
                    panelBottomY > CINEMA_FLOOR_Y + 0.15f,
                )
            }
        }
    }

    @Test fun screenAspectHonorsForcedVideoAspectModes() {
        assertEquals(16f / 9f, screenAspect(1080, 1920, 1f, Video3dMode.MONO, VideoAspectMode.RATIO_16_9), 1e-5f)
        assertEquals(21f / 9f, screenAspect(1920, 1080, 1f, Video3dMode.MONO, VideoAspectMode.RATIO_21_9), 1e-5f)
        assertEquals(9f / 16f, screenAspect(1080, 1920, 1f, Video3dMode.MONO, VideoAspectMode.FIT), 1e-5f)
        assertEquals(9f / 16f, screenAspect(1080, 1920, 1f, Video3dMode.MONO, VideoAspectMode.FILL), 1e-5f)
    }

    @Test fun disposedSessionIsNeverReturnedBySceneSessionAndSwitchStyleRespectsExit() = runTest {
        val events = mutableListOf<String>()
        lateinit var host: CinemaStageHost
        host = CinemaStageHost(
            this,
            { events.add("finish $it") },
            { session -> events.add("open:${session.mixed}"); CinemaOpenResult.Allowed },
            { events.add("close"); checkNotNull(host.current).onDisposed() },
        )
        host.show(false)
        val session = host.mount()
        session.retirePanels = { events.add("retire") }
        session.onReady()
        runCurrent()

        // Begin exit while panel detach is still pending, then receive a late style switch.
        host.exit()
        assertTrue(host.isExiting)
        host.switchStyle(true)
        assertTrue("switchStyle must not abort an in-flight exit", host.isExiting)
        runCurrent()

        session.onPanelsDetached()
        advanceUntilIdle()

        assertFalse(host.active)
        assertNull("Disposed session must not be exposed via sceneSession", host.current)
        assertEquals(listOf("open:false", "retire", "close", "finish false"), events)
    }
}
