package dev.lethewind.bilispace

import android.os.Bundle
import android.view.KeyEvent
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity
import dev.lethewind.bilispace.state.trimImageCache
import dev.lethewind.bilispace.ui.PlayerHostKeys

class LaunchActivity : SpatialLaunchActivity() {
    private val controller get() = (application as BiliSpaceApp).controller
    private val launchOwner = Any()
    private val keys by lazy {
        PlayerHostKeys({ controller.state.value }, controller) { onBackPressedDispatcher.onBackPressed() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller.launchCreated(launchOwner)
        controller.backLayers.attach(this)
        bindVideoDeepLinks(savedInstanceState, controller::openLink)
    }

    override fun onStart() {
        super.onStart()
        controller.logCinemaLifecycle("launch start")
    }

    override fun onStop() {
        controller.logCinemaLifecycle("launch stop finishing=$isFinishing")
        keys.clear()
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        trimImageCache(level)
    }

    override fun onDestroy() {
        if (isFinishing) {
            controller.dismissQrLogin()
            controller.launchFinished(launchOwner)
        }
        super.onDestroy()
    }

    // Compose consumes playback keys first, wherever the player is shown. These only see the rest.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        keys.handle(event) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        keys.handle(event) || super.onKeyUp(keyCode, event)
}
