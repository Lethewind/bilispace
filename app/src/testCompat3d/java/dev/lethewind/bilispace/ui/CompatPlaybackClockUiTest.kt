package dev.lethewind.bilispace.ui

import dev.lethewind.bilispace.Compat3dActions
import dev.lethewind.bilispace.Compat3dApp
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CompatPlaybackClockUiTest {
    @Test fun wrappedActionsReuseTheApplicationClock() {
        val app = RuntimeEnvironment.getApplication() as Compat3dApp
        val controller = app.controller
        assertSame(controller.playbackPositionMs, hostPlaybackClock(Compat3dActions(controller), app))
    }
}
