package dev.lethewind.bilispace.state

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Bundle
import dev.lethewind.bilispace.player.BiliMediaPlayerController
import dev.lethewind.bilispace.ui.BiliImageCache

@Suppress("DEPRECATION")
internal fun trimImageCache(level: Int, clear: () -> Unit = BiliImageCache::clearMemory) {
    if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) clear()
}

// The flat flavor replaces both the spatial application and its launch activity.
// Its controller lives for the lifetime of the process, as do these callbacks.
internal class FlatPlaybackLifecycle(private val controller: BiliSpaceController) :
    Application.ActivityLifecycleCallbacks, ComponentCallbacks2 {
    private var started = 0

    override fun onActivityStarted(activity: Activity) {
        if (++started == 1) controller.onStart()
    }

    override fun onActivityStopped(activity: Activity) {
        if (--started == 0) controller.onStop()
    }

    override fun onTrimMemory(level: Int) = trimImageCache(level)
    @Deprecated("Use onTrimMemory")
    override fun onLowMemory() = BiliImageCache.clearMemory()
    override fun onConfigurationChanged(newConfig: Configuration) = Unit
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

/** A load can finish after onStop. Only resume a player that we actually paused. */
internal class PlaybackVisibility {
    var background = false
        private set
    private var pausedByBackground = false

    fun stop() { background = true }

    fun pauseIfNeeded(media: BiliMediaPlayerController): Boolean {
        if (!background || !shouldPause(media.isActivelyPlaying())) return false
        media.pause()
        return true
    }

    fun shouldPause(playing: Boolean): Boolean {
        if (!background || !playing || pausedByBackground) return false
        pausedByBackground = true
        return true
    }

    fun start(): Boolean {
        background = false
        val resume = pausedByBackground
        reset()
        return resume
    }

    fun reset() { pausedByBackground = false }
}
