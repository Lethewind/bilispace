package dev.lethewind.bilispace.state

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.addCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.MainBrowseUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private fun MainBrowseUiState.backAction(): (BiliSpaceActions.() -> Unit)? = when {
    qrLogin.visible -> BiliSpaceActions::dismissQrLogin
    player.companionOpen -> ({ toggleCompanion() })
    player.isOpen -> BiliSpaceActions::closePlayer
    settingsOpen -> BiliSpaceActions::closeSettings
    upSpaceMid != null -> BiliSpaceActions::closeUpSpace
    else -> null
}

/** One stack across windows. Register navigation first so enabled BackHandlers always win. */
internal class BackLayerRegistry(
    scope: CoroutineScope,
    state: StateFlow<MainBrowseUiState>,
    actions: BiliSpaceActions,
) {
    private val enabled = MutableStateFlow(false)
    val dispatcher = OnBackPressedDispatcher(null) { enabled.value = it }

    init {
        val navigation = dispatcher.addCallback(enabled = false) {
            state.value.backAction()?.invoke(actions)
        }
        scope.launch {
            state.map { it.backAction() != null }.distinctUntilChanged().collect { navigation.isEnabled = it }
        }
    }

    // Keep the Activity's system fallback when neither a modal nor navigation can consume Back.
    fun attach(host: OnBackPressedDispatcherOwner) {
        val bridge = host.onBackPressedDispatcher.addCallback(host, enabled = enabled.value) {
            dispatcher.onBackPressed()
        }
        host.lifecycleScope.launch {
            enabled.collect { bridge.isEnabled = it }
        }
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
