package dev.lethewind.bilispace

import android.app.Application
import dev.lethewind.bilispace.state.BiliSpaceController
import dev.lethewind.bilispace.state.trimImageCache

class Compat3dApp : Application(), PlayerHost {
    override lateinit var controller: BiliSpaceController
        private set

    override fun onCreate() {
        super.onCreate()
        controller = BiliSpaceController(this)
        // A restored preference must never send PlayerWindows.sync to the spatial SDK.
        if (controller.state.value.settings.detachedPlayerWindow) {
            controller.updateSettings { it.copy(detachedPlayerWindow = false) }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        trimImageCache(level)
    }
}
