package dev.lethewind.bilispace.state

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.os.Bundle
import dev.lethewind.bilispace.player.BiliMediaPlayerController
import dev.lethewind.bilispace.ui.BiliImageCache

import java.util.Collections
import java.util.IdentityHashMap

@Suppress("DEPRECATION")
internal fun trimImageCache(level: Int, clear: () -> Unit = BiliImageCache::clearMemory) {
    if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) clear()
}

/**
 * Identity-based foreground token counter shared across all Activities and active 3D Stages.
 * Prevents stopping one window (e.g. LaunchActivity hidden by StageStyle.Full or closed while
 * a standalone player window remains open) from falsely backgrounding playback.
 */
internal class ForegroundTracker {
    private val active = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())

    val isForeground: Boolean get() = active.isNotEmpty()

    fun start(token: Any): Boolean {
        val wasEmpty = active.isEmpty()
        active.add(token)
        return wasEmpty && active.isNotEmpty()
    }

    fun stop(token: Any): Boolean {
        if (!active.remove(token)) return false
        return active.isEmpty()
    }
}

// Tracks all started Activities in the process (LaunchActivity, SpatialStubActivity windows/stages,
// and Compat3dActivity) so playback only pauses when the entire app leaves the foreground.
internal class AppPlaybackLifecycle(private val controller: BiliSpaceController) :
    Application.ActivityLifecycleCallbacks, ComponentCallbacks2 {
    override fun onActivityStarted(activity: Activity) = controller.onForegroundTokenStarted(activity)
    override fun onActivityStopped(activity: Activity) = controller.onForegroundTokenStopped(activity)
    override fun onActivityDestroyed(activity: Activity) = controller.onForegroundTokenStopped(activity)

    override fun onTrimMemory(level: Int) = trimImageCache(level)
    @Deprecated("Use onTrimMemory")
    override fun onLowMemory() = BiliImageCache.clearMemory()
    override fun onConfigurationChanged(newConfig: Configuration) = Unit
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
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
