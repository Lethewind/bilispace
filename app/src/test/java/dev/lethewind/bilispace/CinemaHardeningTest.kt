package dev.lethewind.bilispace

import dev.lethewind.bilispace.cinema.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CinemaHardeningTest {
    @Test fun windowsStayVisibleUntilStageOwnsOutputAndReturnBeforeCloseEvenWhilePaused() = runTest {
        for (detached in listOf(false, true)) {
            val changes = mutableListOf<String>()
            lateinit var host: CinemaStageHost
            host = CinemaStageHost(this, {}, { CinemaOpenResult.Allowed }, {
                changes += "close"
                checkNotNull(host.current).onDisposed()
            })
            host.show(false)
            val session = checkNotNull(host.current)
            host.claimSession(session.requestId, false, Any())
            session.windows = CinemaWindows(detached, { window, visible ->
                changes += "$window=$visible"
                true
            }, { changes += "hidden=$it" }, { fail("unexpected relaunch") })
            runCurrent()
            assertTrue(changes.isEmpty())
            var sample = CinemaVideoSample(CinemaVideoStatus.Detached)
            session.onSceneReady { sample }
            advanceTimeBy(500)
            assertTrue(changes.isEmpty())
            sample = CinemaVideoSample(CinemaVideoStatus.Waiting)
            advanceTimeBy(750)
            assertEquals(CinemaStageHost.State.SceneReady, host.state)
            val expected = mutableListOf<String>()
            if (detached) expected += "Player=false"
            expected += listOf("Main=false", "hidden=true")
            assertEquals(expected, changes)
            sample = CinemaVideoSample(CinemaVideoStatus.VideoReady)
            advanceTimeBy(500)
            assertEquals(CinemaStageHost.State.Presenting, host.state)
            session.releaseScene = { changes += "detach" }
            host.exit()
            runCurrent()
            expected += listOf("detach", "hidden=false", "Main=true")
            if (detached) expected += "Player=true"
            assertEquals(expected + "close", changes)
        }
    }

    @Test fun rejectedMainHideRollsBackThePlayerAndFailedRestoresAreReportedIndividually() {
        val calls = mutableListOf<Pair<CinemaWindow, Boolean>>()
        val failed = mutableListOf<CinemaWindow>()
        val windows = CinemaWindows(true, { window, visible ->
            calls += window to visible
            !visible && window == CinemaWindow.Player
        }, {}, failed::add)
        assertThrows(IllegalStateException::class.java) { windows.takeOver() }
        windows.restore()
        assertEquals(listOf(
            CinemaWindow.Player to false, CinemaWindow.Main to false, CinemaWindow.Player to true,
        ), calls)
        assertEquals(listOf(CinemaWindow.Player), failed)
    }

    @Test fun systemExitAndHostRecreationEachRestoreOnlyTheirOwnWindows() {
        val session = StageSession(false, 4)
        val changes = mutableListOf<Boolean>()
        for (recreate in listOf(true, false)) {
            val owner = Any()
            assertTrue(session.claim(session.requestId, false, owner))
            session.windows = CinemaWindows(false, { _, visible -> changes.add(visible) }, {}, {})
            session.windows!!.takeOver()
            session.releaseOwner(owner, recreate)
            session.releaseOwner(owner, recreate)
        }
        assertTrue(session.systemBack)
        assertEquals(listOf(false, true, false, true), changes)
    }

    @Test fun siblingCameraTransformNormalizesBothYawDirectionsAndKeepsPitch() {
        fun yaw(x: Float, y: Float, z: Float, w: Float) =
            cinemaAnchorPose(0.1f, 1.6f, -0.2f, x, y, z, w)?.halfYaw
        assertEquals(0f, yaw(0f, 0f, 0f, 1f)!!, 1e-5f)
        assertEquals((Math.PI / 4).toFloat(), yaw(0f, 2f, 0f, 2f)!!, 1e-5f)
        assertEquals((-Math.PI / 4).toFloat(), yaw(0f, -2f, 0f, 2f)!!, 1e-5f)
        assertEquals(yaw(0f, 2f, 0f, 2f), yaw(0f, -2f, 0f, -2f))
        val up = cinemaAnchorPose(0.1f, 1.6f, -0.2f, 1f, 0f, 0f, 1f)!!
        assertEquals((Math.PI / 4).toFloat(), up.halfPitch, 1e-5f)
        assertNull(yaw(0f, 0f, 0f, 0f))
        assertNull(yaw(Float.NaN, 0f, 0f, 1f))
        assertNull(yaw(0f, 1f, Float.POSITIVE_INFINITY, 1f))
        assertNull(cinemaAnchorPose(0f, 0f, 0f, 0f, 0f, 0f, 1f))
    }

    @Test fun neverReturningOpenIsCancelledImmediatelyByExitAndFailure() = runTest {
        for (failScene in listOf(false, true)) {
            var cancelled = false
            var closed = false
            val results = mutableListOf<Boolean>()
            lateinit var host: CinemaStageHost
            host = CinemaStageHost(this, { results.add(it) }, {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }, {
                closed = true
                checkNotNull(host.current).onDisposed()
            })
            host.show(false)
            val pending = checkNotNull(host.current)
            assertSame(pending, host.claimSession(pending.requestId, false, Any()))
            if (failScene) pending.onFailed() else host.exit()
            runCurrent()
            assertEquals(0L, currentTime)
            assertTrue(cancelled && closed)
            assertEquals(listOf(failScene), results)
            assertFalse(host.active)
        }
    }

    @Test fun lateSameStyleMissingOrDuplicateOwnerCannotClaimOrDisposeCurrentSession() = runTest {
        val host = CinemaStageHost(this, {}, { awaitCancellation() }, { fail("Cannot close an unowned Activity") })
        host.show(false)
        val first = checkNotNull(host.current)
        host.exit()
        runCurrent()
        host.show(false)
        val next = checkNotNull(host.current)
        assertNotEquals(first.requestId, next.requestId)
        val owner = Any()
        assertNull(host.claimSession(first.requestId, false, owner))
        assertNull(host.claimSession(null, false, owner))
        assertNull(host.claimSession(next.requestId, true, owner))
        assertSame(next, host.claimSession(next.requestId, false, owner))
        val duplicate = Any()
        assertNull(host.claimSession(next.requestId, false, duplicate))
        next.releaseOwner(duplicate, recreating = false)
        assertTrue(next.claimed)
        next.releaseOwner(owner, recreating = true)
        assertSame(next, host.claimSession(next.requestId, false, duplicate))
        next.releaseOwner(owner, recreating = false)
        assertFalse(next.owns(owner))
        assertTrue(next.owns(duplicate))
        assertFalse(next.disposed.isCompleted)
        next.releaseOwner(duplicate, recreating = false)
        runCurrent()
        assertFalse(host.active)
    }

    @Test fun rejectionAndErrorNeverPresentOrCloseAnUnrelatedStage() = runTest {
        for (result in listOf(CinemaOpenResult.NotAllowed, CinemaOpenResult.Error(73, "test"))) {
            val states = mutableListOf<CinemaStageHost.State>()
            val failures = mutableListOf<Boolean>()
            val host = CinemaStageHost(this, { failures.add(it) }, { result }, { fail("Unexpected close") })
            host.onStateChanged = { states.add(it) }
            host.show(true)
            advanceUntilIdle()
            assertEquals(listOf(true), failures)
            assertFalse(CinemaStageHost.State.Presenting in states)
        }
    }

    @Test fun sceneCannotPresentBeforeOpenAndMatchingFrameAndWaitingDoesNotTimeOut() = runTest {
        val gate = CompletableDeferred<CinemaOpenResult>()
        val host = CinemaStageHost(this, {}, { gate.await() }, {})
        host.show(true)
        val session = checkNotNull(host.current)
        var sample = CinemaVideoSample(CinemaVideoStatus.Waiting, 1)
        session.onSceneReady { sample }
        runCurrent()
        assertEquals(CinemaStageHost.State.Opening, host.state)
        gate.complete(CinemaOpenResult.Allowed)
        advanceTimeBy(60_000)
        assertEquals(CinemaStageHost.State.SceneReady, host.state)
        sample = CinemaVideoSample(CinemaVideoStatus.VideoReady, 1)
        advanceTimeBy(251)
        assertEquals(CinemaStageHost.State.Presenting, host.state)
        sample = CinemaVideoSample(CinemaVideoStatus.Background)
        advanceTimeBy(30_000)
        assertTrue(host.active)
        sample = CinemaVideoSample(CinemaVideoStatus.PlayingWithoutFrame, 2)
        advanceTimeBy(5_000)
        assertEquals(CinemaStageHost.State.SceneReady, host.state)
        sample = CinemaVideoSample(CinemaVideoStatus.PlayingWithoutFrame, 3)
        advanceTimeBy(5_000)
        assertTrue(host.active)
        sample = CinemaVideoSample(CinemaVideoStatus.Waiting, 3)
        advanceTimeBy(60_000)
        assertTrue(host.active)
        sample = CinemaVideoSample(CinemaVideoStatus.PlayingWithoutFrame, 3)
        advanceTimeBy(6_501)
        assertTrue(session.failed)
        assertFalse(host.active)
    }

    @Test fun noCloseAcknowledgementKeepsOwnerUntilRetryIsAcknowledged() = runTest {
        var attempts = 0
        lateinit var host: CinemaStageHost
        host = CinemaStageHost(this, {}, { CinemaOpenResult.Allowed }, {
            if (++attempts == 2) checkNotNull(host.current).onDisposed()
        })
        host.show(false)
        val session = checkNotNull(host.current)
        host.claimSession(session.requestId, false, Any())
        host.exit()
        advanceTimeBy(3_001)
        assertEquals(CinemaStageHost.State.Recovery, session.phase.value)
        assertNull(host.claimSession(session.requestId, false, Any()))
        host.show(true)
        assertSame(session, host.current)
        host.exit()
        runCurrent()
        assertEquals(2, attempts)
        assertFalse(host.active)
    }

    @Test fun invalidOrTransientCameraPoseCannotPartiallyCommit() = runTest {
        assertNull(cinemaAnchorPose(Float.NaN, 1f, 0f, 0f, 0f, 0f, 1f))
        val cold = cinemaAnchorPose(0f, 0f, 0f, 0f, 0f, 0f, 1f)
        assertNull(resolveCinemaPose(cold, 999_999_999))
        val fallback = resolveCinemaPose(cold, 1_000_000_000)!!
        assertEquals(1.5f, fallback.eyeY, 0f)
        assertEquals(0f, fallback.halfPitch, 0f)
        val tracked = cinemaAnchorPose(1f, 1.72f, -3f, 0f, -1f, 0f, 1f)!!
        assertSame(tracked, resolveCinemaPose(tracked, 0L))
        assertSame(tracked, resolveCinemaPose(tracked, 1_100_000_000))
        assertEquals(1.72f, tracked.eyeY, 0f)
        assertEquals((-Math.PI / 4).toFloat(), tracked.halfYaw, 0.0001f)
        var frame = 0L
        var attempts = 0
        assertTrue(awaitCinemaPose({ frame++ * 100_000_000L }) {
            if (++attempts == 1) error("not tracked")
            it >= 1_000_000_000L
        })
        assertFalse(awaitCinemaPose({ frame++ * 100_000_000L }) { false })
        assertFalse(awaitCinemaPose({ awaitCancellation() }) { true })
    }

    @Test fun completeScreenAndTiltedBarFitTheLowerFieldAtEveryPreset() {
        for (scale in listOf(.75f, .8f, 1f, 1.2f, 1.4f, 1.45f)) {
            for (aspect in listOf(.4f, 4f / 3, DEFAULT_ASPECT, 21f / 9)) {
                val panel = computeCinemaControlsPose(scale, aspect)
                val layout = computeCinemaDanmakuLayout(scale, aspect)
                val height = CINEMA_SCREEN_BASE_WIDTH_M * scale / maxOf(aspect, DEFAULT_ASPECT)
                val slope = kotlin.math.tan(Math.toRadians(27.0))
                // The solid bar sits lower than the picture, and lower still when the eye height is a guess.
                val barSlope = kotlin.math.tan(Math.toRadians(36.0))
                assertTrue(height / 2 < -layout.screenFrontZ * slope)
                val tilt = panel.pitchHalfRad * 2
                val depth = controlsDepth(panel, layout, 0f)
                val barTop = CINEMA_CONTROLS_BAR_HEIGHT_M - CINEMA_CONTROLS_HALF_HEIGHT_M
                for (dy in listOf(-CINEMA_CONTROLS_HALF_HEIGHT_M, barTop)) {
                    val edgeY = panel.positionY + dy * kotlin.math.cos(tilt)
                    val edgeZ = depth + dy * kotlin.math.sin(tilt)
                    assertTrue(edgeY < 0f && edgeY > edgeZ * barSlope)
                }
            }
        }
    }

    @Test fun failedOptionalLayersCleanUpIndividuallyWithoutLosingVideo() {
        val layers = mutableListOf("video")
        for (failed in listOf("danmaku", "backdrop", "tap targets")) {
            val result = cinemaOptional<Boolean>(failed, { layers.remove(failed) }) {
                layers.add(failed)
                error("resource unavailable")
            }
            assertNull(result)
            assertEquals(listOf("video"), layers)
        }
        assertEquals(true, cinemaOptional("controls") { layers.add("controls") })
        assertEquals(listOf("video", "controls"), layers)
    }

    @Test fun passiveDanmakuCanWakeLikeScreenAndBackgroundAndYawedPanelKeepsDepthClearance() {
        assertEquals(listOf(CinemaHit.Screen, CinemaHit.Background, CinemaHit.Danmaku),
            CinemaHit.entries.filter { it.canWake })
        for (scale in listOf(0.75f, 1f, 1.45f)) {
            val controls = computeCinemaControlsPose(scale, DEFAULT_ASPECT)
            val overlay = computeCinemaDanmakuLayout(scale, DEFAULT_ASPECT)
            for (degrees in listOf(-25, 0, 25)) {
                val yaw = Math.toRadians(degrees.toDouble()).toFloat()
                val depth = controlsDepth(controls, overlay, yaw / 2f)
                val edge = depth - 640f * CINEMA_PANEL_METERS_PER_DP * kotlin.math.abs(kotlin.math.sin(yaw)) -
                    CINEMA_CONTROLS_HALF_HEIGHT_M * kotlin.math.abs(kotlin.math.sin(controls.pitchHalfRad * 2))
                assertTrue(edge > overlay.positionZ)
            }
        }
    }
}
