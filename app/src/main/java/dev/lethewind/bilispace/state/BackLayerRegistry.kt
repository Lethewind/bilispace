package dev.lethewind.bilispace.state

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.View
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.addCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.MainBrowseUiState
import java.util.IdentityHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private fun MainBrowseUiState.backAction(): (BiliSpaceActions.() -> Unit)? = when {
    qrLogin.visible -> BiliSpaceActions::dismissQrLogin
    player.cinemaSessionActive -> BiliSpaceActions::exitCinemaStage
    player.companionOpen -> BiliSpaceActions::closeCompanion
    player.audioOnlyMode -> ({ setAudioOnlyMode(false) })
    player.isOpen -> BiliSpaceActions::closePlayer
    settingsOpen -> BiliSpaceActions::closeSettings
    upSpaceMid != null -> BiliSpaceActions::closeUpSpace
    else -> null
}

/** One stack across windows. Register navigation first so enabled BackHandlers always win. */
internal class BackLayerRegistry(
    scope: CoroutineScope,
    private val state: StateFlow<MainBrowseUiState>,
    private val actions: BiliSpaceActions,
) {
    private class HostBinding(
        var refCount: Int,
        val bridge: OnBackPressedCallback,
        val syncJob: Job,
        val lifecycleObserver: LifecycleEventObserver,
    )

    private val enabled = MutableStateFlow(false)
    val hasEnabledCallbacks: StateFlow<Boolean> = enabled.asStateFlow()
    val dispatcher = OnBackPressedDispatcher(null) { enabled.value = it }
    private val hostBindings = IdentityHashMap<OnBackPressedDispatcherOwner, HostBinding>()

    init {
        val navigation = dispatcher.addCallback(enabled = false) {
            state.value.backAction()?.invoke(actions)
        }
        scope.launch {
            state.map { it.backAction() != null }.distinctUntilChanged().collect { navigation.isEnabled = it }
        }
    }

    fun handleBack() {
        if (state.value.qrLogin.visible) actions.dismissQrLogin() else dispatcher.onBackPressed()
    }

    // Keep the Activity's system fallback when neither a modal nor navigation can consume Back.
    fun attach(host: OnBackPressedDispatcherOwner) {
        attachScoped(host)
    }

    /** Attaches a host dispatcher owner with reference counting and returns an idempotent unbind handle. */
    fun attachScoped(host: OnBackPressedDispatcherOwner): () -> Unit {
        val existing = hostBindings[host]
        if (existing != null) {
            existing.refCount++
        } else {
            val bridge = host.onBackPressedDispatcher.addCallback(host, enabled = enabled.value) {
                handleBack()
            }
            val syncJob = host.lifecycleScope.launch {
                enabled.collect { bridge.isEnabled = it }
            }
            lateinit var binding: HostBinding
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_DESTROY) {
                    if (hostBindings[host] === binding) {
                        hostBindings.remove(host)
                        binding.syncJob.cancel()
                        binding.bridge.remove()
                    }
                }
            }
            binding = HostBinding(1, bridge, syncJob, observer)
            hostBindings[host] = binding
            host.lifecycle.addObserver(observer)
        }
        var released = false
        return {
            if (!released) {
                released = true
                val current = hostBindings[host]
                if (current != null) {
                    current.refCount--
                    if (current.refCount <= 0) {
                        hostBindings.remove(host)
                        host.lifecycle.removeObserver(current.lifecycleObserver)
                        current.syncJob.cancel()
                        current.bridge.remove()
                    }
                }
            }
        }
    }
}

internal fun Context.findActivity(): Activity? =
    generateSequence(this) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<Activity>()
        .firstOrNull()

private fun Context.findBackOwner(): OnBackPressedDispatcherOwner? =
    generateSequence(this) { (it as? ContextWrapper)?.baseContext }
        .filterIsInstance<OnBackPressedDispatcherOwner>()
        .firstOrNull()

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun bindOnBackInvokedDispatcher(
    invokedDispatcher: OnBackInvokedDispatcher,
    backLayers: BackLayerRegistry,
    scope: CoroutineScope,
): () -> Unit {
    val callback = OnBackInvokedCallback {
        if (backLayers.dispatcher.hasEnabledCallbacks()) {
            backLayers.handleBack()
        }
    }
    var registered = false
    fun sync(shouldRegister: Boolean) {
        if (shouldRegister && !registered) {
            runCatching {
                invokedDispatcher.registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    callback,
                )
                registered = true
            }
        } else if (!shouldRegister && registered) {
            registered = false
            runCatching { invokedDispatcher.unregisterOnBackInvokedCallback(callback) }
        }
    }
    sync(backLayers.hasEnabledCallbacks.value)
    val job = scope.launch {
        backLayers.hasEnabledCallbacks.collect { sync(it) }
    }
    return {
        job.cancel()
        sync(false)
    }
}

/**
 * Connects both the host Activity's [OnBackPressedDispatcher] and any floating window's
 * [OnBackInvokedDispatcher] (such as a PICO Spatial AttachmentPanel window) to [backLayers],
 * cleanly unbinding on exit.
 */
@Composable
internal fun BindWindowBackDispatcher(backLayers: BackLayerRegistry) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val owner = remember(context) { context.findBackOwner() }
    val activity = remember(context) { context.findActivity() }

    DisposableEffect(backLayers, owner) {
        val detach = owner?.let { backLayers.attachScoped(it) }
        onDispose { detach?.invoke() }
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        DisposableEffect(backLayers, view, owner, activity) {
            var detachInvoked: (() -> Unit)? = null
            var boundDispatcher: OnBackInvokedDispatcher? = null

            fun rebind() {
                val viewDispatcher = view.findOnBackInvokedDispatcher()
                val activityDispatcher = activity?.onBackInvokedDispatcher
                val target = when {
                    viewDispatcher != null && (owner == null || viewDispatcher !== activityDispatcher) -> viewDispatcher
                    owner == null -> activityDispatcher
                    else -> null
                }
                if (target === boundDispatcher) return
                detachInvoked?.invoke()
                detachInvoked = null
                boundDispatcher = target
                if (target != null) {
                    detachInvoked = bindOnBackInvokedDispatcher(target, backLayers, scope)
                }
            }

            val attachListener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = rebind()
                override fun onViewDetachedFromWindow(v: View) {
                    detachInvoked?.invoke()
                    detachInvoked = null
                    boundDispatcher = null
                }
            }
            view.addOnAttachStateChangeListener(attachListener)
            rebind()

            onDispose {
                view.removeOnAttachStateChangeListener(attachListener)
                detachInvoked?.invoke()
                detachInvoked = null
                boundDispatcher = null
            }
        }
    }
}

/**
 * Handles Back in a window that owns a dispatcher, such as the dialog behind a PICO Subwindow.
 * The SDK leaves an enabled no-op callback there, and [LocalOnBackPressedDispatcherOwner] points at the
 * shared stack, so a plain BackHandler never sees that window's Back. The newest callback wins.
 */
@Composable
internal fun OwnWindowBackHandler(onBack: () -> Unit) {
    val view = LocalView.current
    val currentBack by rememberUpdatedState(onBack)
    DisposableEffect(view) {
        val callback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = currentBack()
        }
        view.findViewTreeOnBackPressedDispatcherOwner()?.onBackPressedDispatcher?.addCallback(callback)
        onDispose { callback.remove() }
    }
}

/** Spatial windows can lack an Activity owner. Keep each window's own lifecycle for disposal. */
@Composable
internal fun BiliSpaceController.WindowLocals(content: @Composable () -> Unit) {
    val window = LocalLifecycleOwner.current
    val owner = remember(backLayers, window) {
        object : OnBackPressedDispatcherOwner {
            override val lifecycle = window.lifecycle
            override val onBackPressedDispatcher = backLayers.dispatcher
        }
    }
    CompositionLocalProvider(
        LocalOnBackPressedDispatcherOwner provides owner,
        LocalPlaybackPositionMs provides playbackPositionMs,
        content = content,
    )
}
