package dev.lethewind.bilispace.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.LocalHistoryEntry
import dev.lethewind.bilispace.model.MainBrowseUiState
import kotlinx.coroutines.delay

private const val UndoLimit = 20
private const val UndoTimeoutMs = 4_500L

@Composable
fun LocalHistorySection(
    state: MainBrowseUiState,
    actions: BiliSpaceActions,
    modifier: Modifier = Modifier,
    onRestoreEntry: ((LocalHistoryEntry) -> Unit)? = null,
    topRequest: Int = 0,
) {
    val palette = LocalBiliPalette.current
    val history = state.localHistory
    var query by remember(history.isEmpty()) { mutableStateOf("") }
    var confirming by remember(history.isEmpty()) { mutableStateOf(false) }
    val keyword = query.trim()
    val entries = remember(history, keyword) {
        if (keyword.isEmpty()) history else history.filter { it.matches(keyword) }
    }
    val focus = LocalFocusManager.current
    val browseBackSuppressed = LocalBrowseBackSuppressed.current
    // Register first so the confirmation also wins before the next frame.
    if (LocalOnBackPressedDispatcherOwner.current != null) {
        BackHandler(enabled = !browseBackSuppressed && !confirming && query.isNotEmpty()) {
            query = ""
            focus.clearFocus()
        }
    }
    val prepareConfirmation = rememberOverlayBackHandler({ confirming }) { confirming = false }

    // Keep undo available even when the last deletion emptied the grid.
    var pendingUndoStack by remember { mutableStateOf<List<LocalHistoryEntry>>(emptyList()) }
    var undoOverflowed by remember { mutableStateOf(false) }
    // A push or pop starts a fresh window. The dialog only pauses the current one.
    var pausedRemainingMs by remember(pendingUndoStack) { mutableStateOf<Long?>(null) }
    val undoDeadline = remember(pendingUndoStack, confirming) {
        SystemClock.uptimeMillis() + (pausedRemainingMs ?: UndoTimeoutMs)
    }
    if (pendingUndoStack.isNotEmpty() && !confirming) {
        val stack = pendingUndoStack
        LaunchedEffect(stack) {
            delay(undoDeadline - SystemClock.uptimeMillis())
            // A click can change the stack before recomposition cancels this timer.
            if (!confirming && pendingUndoStack == stack) {
                pendingUndoStack = emptyList()
                undoOverflowed = false
            }
        }
    }

    val gridState = remember(keyword) { LazyGridState() }
    ScrollToTopOnReselect(gridState, topRequest)
    var restoreBvid by remember(keyword) { mutableStateOf<String?>(null) }
    LaunchedEffect(entries, restoreBvid) {
        val bvid = restoreBvid ?: return@LaunchedEffect
        val restoredIndex = entries.indexOfFirst { it.bvid == bvid }
        if (restoredIndex < 0) return@LaunchedEffect
        // A keyed grid otherwise keeps the old first visible card anchored after insertion.
        if (restoredIndex <= gridState.firstVisibleItemIndex) {
            gridState.scrollToItem(restoredIndex)
        }
        restoreBvid = null
    }

    // Only actionable notices resume after the dialog.
    val showNotice = !confirming && (onRestoreEntry != null || pausedRemainingMs == null)
    val noticeEntry = pendingUndoStack.lastOrNull()?.takeIf { showNotice }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val compact = maxHeight < 500.dp
        val gap = if (compact) BiliTokens.GapCozy else BiliTokens.GapMin
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
            val tools: @Composable (Modifier) -> Unit = { slot ->
                LocalFilterField(query, "搜索本机历史", { query = it }, slot)
                Spacer(Modifier.width(BiliTokens.DestructiveGap))
                BiliTextButton("清空本机历史", onClick = {
                    if (pendingUndoStack.isNotEmpty()) {
                        pausedRemainingMs = (undoDeadline - SystemClock.uptimeMillis()).coerceAtLeast(0L)
                    }
                    prepareConfirmation()
                    confirming = true
                }, primary = false)
            }
            // Wide windows keep the tools beside the heading, so the page has two bars at most.
            val inline = history.isNotEmpty() && this@BoxWithConstraints.maxWidth >= BiliBreakpoints.LibraryHeaderInline
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BiliIcon(R.drawable.ic_bili_history, tint = palette.secondaryInk, size = 28.dp)
                Spacer(Modifier.width(BiliTokens.GapCozy))
                Column(Modifier.weight(1f)) {
                    Text("本机历史", style = BiliType.title(), color = palette.primaryInk, maxLines = 1)
                    Text(
                        "仅存于本机 · 登录后可同步云端", style = BiliType.meta(), color = palette.secondaryInk,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (inline) tools(Modifier.width(260.dp))
                if (state.user == null) {
                    Spacer(Modifier.width(BiliTokens.GapCozy))
                    BiliTextButton("登录哔哩哔哩", actions::openQrLogin, icon = R.drawable.ic_bili_qr)
                }
            }
            if (history.isNotEmpty() && !inline) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { tools(Modifier.weight(1f)) }
            }
            if (entries.isEmpty()) {
                LocalHistoryEmpty(filtered = history.isNotEmpty(), onReset = { query = "" })
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(440.dp),
                    state = gridState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(bottom = if (noticeEntry != null) 88.dp else 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (compact) BiliTokens.GapCozy else 18.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compact) BiliTokens.GapCozy else 18.dp),
                ) {
                    items(entries, key = { it.bvid }) { entry ->
                        LocalHistoryCard(
                            entry = entry,
                            compact = compact,
                            onOpen = { actions.openVideo(entry.toVideoCard()) },
                            onDelete = {
                                if (pendingUndoStack.none { it.bvid == entry.bvid && it.watchedAtMs == entry.watchedAtMs }) {
                                    // A replay supersedes the old restore point for this video.
                                    val stack = pendingUndoStack.filterNot { it.bvid == entry.bvid }
                                    undoOverflowed = stack.size == UndoLimit
                                    pendingUndoStack = (stack + entry).takeLast(UndoLimit)
                                    actions.deleteLocalHistory(entry.bvid)
                                }
                            },
                        )
                    }
                }
            }
        }
        noticeEntry?.let { entry ->
            Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)
                    .widthIn(max = 520.dp).fillMaxWidth()
                    .biliThemedGlass(palette.floatingGlass.copy(alpha = .97f), BiliTokens.WindowRadius, elevation = 6.dp)
                    .pointerInput(Unit) { detectTapGestures {} }
                    .padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapCozy),
            ) {
                Text(
                    "已删除《${entry.title.ifBlank { entry.bvid }}》",
                    modifier = Modifier.weight(1f).padding(vertical = 12.dp),
                    style = BiliType.cardTitleDense(), color = palette.primaryInk,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (onRestoreEntry != null) {
                    val count = pendingUndoStack.size
                    val label = when {
                        undoOverflowed && count == UndoLimit -> "撤回 ($UndoLimit+)"
                        count > 1 -> "撤回 ($count)"
                        pausedRemainingMs != null -> "撤回删除"
                        else -> "撤回"
                    }
                    UndoButton(label) {
                        // Read the live top for two clicks delivered before recomposition.
                        val latest = pendingUndoStack.lastOrNull() ?: return@UndoButton
                        pendingUndoStack = pendingUndoStack.dropLast(1)
                        undoOverflowed = false
                        restoreBvid = latest.bvid
                        onRestoreEntry(latest)
                    }
                }
            }
        }
        if (confirming) {
            WindowOverlayPortal("clear-local-history") {
                ConfirmationDialog(
                    title = "清空本机历史？",
                    message = "将删除本机全部 ${history.size} 条观看记录，清空后无法恢复。",
                    confirmLabel = "确认清空",
                    onDismiss = { confirming = false },
                    onConfirm = {
                        pendingUndoStack = emptyList()
                        undoOverflowed = false
                        restoreBvid = null
                        confirming = false
                        actions.clearLocalHistory()
                    },
                )
            }
        }
    }
}

@Composable
private fun UndoButton(label: String, onClick: () -> Unit) {
    val palette = LocalBiliPalette.current
    Box(
        Modifier.biliHitTarget()
            .clip(RoundedCornerShape(BiliTokens.PillRadius))
            .background(palette.controlFill)
            .biliClickable(radius = BiliTokens.PillRadius, onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = BiliType.body().copy(fontWeight = FontWeight.SemiBold), color = palette.primaryInk, maxLines = 1)
    }
}

@Composable
private fun LocalHistoryCard(entry: LocalHistoryEntry, compact: Boolean, onOpen: () -> Unit, onDelete: () -> Unit) {
    val palette = LocalBiliPalette.current
    val duration = entry.durationSec.coerceAtLeast(0) * 1_000L
    val position = entry.positionMs.coerceAtLeast(0L)
    val progress = when {
        duration == 0L -> "看到 ${formatPlaybackTime(position)}"
        position >= duration -> "已看完 · ${formatBiliDuration(entry.durationSec)}"
        else -> "${formatPlaybackTime(position)} / ${formatBiliDuration(entry.durationSec)}"
    }
    Row(
        Modifier.fillMaxWidth().biliReadingSurface(palette.tileSurface)
            .biliClickable(radius = BiliTokens.CardRadius, onClick = onOpen)
            .padding(if (compact) BiliTokens.CardInset else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapCozy),
    ) {
        Box(
            Modifier.size(if (compact) 128.dp else 136.dp, if (compact) 80.dp else 85.dp)
                .clip(RoundedCornerShape(10.dp)).background(palette.insetSurface),
            contentAlignment = Alignment.Center,
        ) {
            if (entry.coverUrl.isBlank()) {
                BiliIcon(R.drawable.ic_bili_play, tint = palette.secondaryInk)
            } else {
                BiliCoverImage(url = entry.coverUrl)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                entry.title.ifBlank { entry.bvid },
                style = if (compact) BiliType.cardTitleDense() else BiliType.cardTitle(), color = palette.primaryInk,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            val time = formatRelativeTime(entry.watchedAtMs / 1_000L)
            Text(
                listOf(entry.authorName, time).filter { it.isNotBlank() }.joinToString(" · "),
                style = BiliType.meta(), color = palette.secondaryInk,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(progress, style = BiliType.caption(), color = palette.blueInk)
            if (duration > 0L) {
                val fraction = position.coerceAtMost(duration).toFloat() / duration
                Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(palette.trackBase)) {
                    Box(Modifier.fillMaxWidth(fraction).height(4.dp).background(palette.pink))
                }
            }
        }
        SpatialTooltipIconButton(
            label = "删除本机记录", icon = R.drawable.ic_bili_close, onClick = onDelete,
            contentColor = palette.secondaryInk,
        )
    }
}

@Composable
private fun LocalHistoryEmpty(filtered: Boolean, onReset: () -> Unit) {
    val palette = LocalBiliPalette.current
    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BiliTokens.GapCozy, Alignment.CenterVertically),
    ) {
        BiliIcon(
            if (filtered) R.drawable.ic_bili_search else R.drawable.ic_bili_history,
            tint = palette.blueInk, size = 44.dp,
        )
        Text(
            if (filtered) "没有匹配的视频" else "暂无本机历史",
            style = BiliType.title(), color = palette.primaryInk,
        )
        if (filtered) {
            BiliTextButton("清空筛选", onReset, primary = false)
        } else {
            Text("在这台设备上看过的视频会显示在这里", style = BiliType.body(), color = palette.secondaryInk)
        }
    }
}

@Composable
internal fun ConfirmationDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    val scroll = rememberScrollState()
    Box(
        Modifier.fillMaxSize().background(palette.scrim)
            .pointerInput(onDismiss) { detectTapGestures { onDismiss() } }.padding(BiliTokens.GapSection),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 480.dp).fillMaxWidth()
                .modalFocusAndEscape(onDismiss = onDismiss, scroll = scroll)
                .biliThemedGlass(palette.floatingGlass, BiliTokens.WindowRadius, elevation = 18.dp)
                .pointerInput(Unit) { detectTapGestures {} }
                .verticalScroll(scroll)
                .padding(BiliTokens.GapSection),
            verticalArrangement = Arrangement.spacedBy(BiliTokens.GapMin),
        ) {
            Text(title, style = BiliType.title(), color = palette.primaryInk)
            Text(message, style = BiliType.body(), color = palette.secondaryInk)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(BiliTokens.DestructiveGap, Alignment.End),
            ) {
                BiliTextButton("取消", onDismiss, primary = false)
                BiliTextButton(confirmLabel, onConfirm, accent = palette.danger)
            }
        }
    }
}
