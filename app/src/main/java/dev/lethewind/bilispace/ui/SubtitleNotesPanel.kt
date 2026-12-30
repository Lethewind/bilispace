package dev.lethewind.bilispace.ui

import dev.lethewind.bilispace.model.NoteSubmission
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.model.SubtitleCue
import dev.lethewind.bilispace.model.VideoNote
import dev.lethewind.bilispace.model.VideoPart
import dev.lethewind.bilispace.state.exportVideoNotesMarkdown
import dev.lethewind.bilispace.state.formatNotePartLabel
import dev.lethewind.bilispace.state.formatNoteTimestamp
import kotlinx.coroutines.delay

private enum class NotesSubMode(val label: String) {
    NOTES("我的笔记"),
    TIMELINE("字幕时间轴"),
}

/**
 * Companion tab hosting both the user's saved subtitle timeline notes (click-to-jump, delete,
 * Markdown clipboard export) and the full clickable subtitle transcript.
 */
@Composable
internal fun SubtitleNotesPanel(
    state: PlayerUiState,
    actions: BiliSpaceActions,
) {
    val detail = state.detail
    if (detail == null) {
        DetailPending(state, actions)
        return
    }
    val palette = LocalBiliPalette.current
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current

    var subMode by remember(detail.bvid) { mutableStateOf(NotesSubMode.NOTES) }
    var remarkDraft by remember(state.accountMid, detail.bvid, state.currentPartIndex) { mutableStateOf("") }
    var pendingSubmit by remember(state.accountMid, detail.bvid, state.currentPartIndex) {
        mutableStateOf<NoteSubmission?>(null)
    }
    var copyFailed by remember(detail.bvid) { mutableStateOf(false) }
    var copiedFeedback by remember(detail.bvid) { mutableStateOf(false) }
    val cues = state.subtitleCues.orEmpty()

    LaunchedEffect(detail.bvid, state.currentPartIndex, state.subtitleCues == null) {
        if (state.subtitleCues == null && !state.subtitleLoadFailed) actions.requestSubtitleCues()
    }

    LaunchedEffect(state.savedSubmission) {
        val submitted = pendingSubmit ?: return@LaunchedEffect
        if (submitted == state.savedSubmission) {
            if (remarkDraft == submitted.text) remarkDraft = ""
            pendingSubmit = null
        }
    }

    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            delay(2_200L)
            copiedFeedback = false
        }
    }

    val submitNote = {
        val submission = NoteSubmission(detail.bvid, state.currentPart?.cid ?: 0L, remarkDraft)
        pendingSubmit = submission
        actions.submitNote(submission)
        keyboard?.hide()
        focus.clearFocus()
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Quick capture bar: optional short remark + one-tap "记一句"
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicTextField(
                value = remarkDraft,
                onValueChange = { remarkDraft = it },
                singleLine = true,
                textStyle = BiliType.body().copy(color = palette.primaryInk),
                cursorBrush = SolidColor(palette.pinkInk),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submitNote() }),
                modifier = Modifier
                    .weight(1f)
                    .height(BiliTokens.HitCompact)
                    .background(palette.controlFill, CircleShape)
                    .semantics { contentDescription = "输入笔记短备注" },
                decorationBox = { inner ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (remarkDraft.isEmpty()) {
                            Text(
                                text = "加一句备注（可选）…",
                                style = BiliType.meta(),
                                color = palette.secondaryInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    }
                },
            )
            Box(
                modifier = Modifier
                    .widthIn(min = 88.dp).height(BiliTokens.HitCompact)
                    .clip(CircleShape)
                    .background(palette.keyFill)
                    .biliClickable(radius = BiliTokens.PillRadius, onClick = submitNote)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "记一句",
                    style = BiliType.meta().copy(fontWeight = FontWeight.SemiBold),
                    color = palette.onKey,
                    maxLines = 1,
                )
            }
        }

        if (state.noteSaveError != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.dangerContainer)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BiliIcon(R.drawable.ic_bili_warning, tint = palette.danger, size = 16.dp)
                Text(
                    text = state.noteSaveError,
                    style = BiliType.caption(),
                    color = palette.danger,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Sub-mode switcher + Export Markdown action
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            NotesSubMode.entries.forEach { mode ->
                val active = subMode == mode
                val count = if (mode == NotesSubMode.NOTES) state.videoNotes.size else cues.size
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .widthIn(min = BiliTokens.CompactButtonMinWidth).height(BiliTokens.HitCompact)
                        .clip(CircleShape)
                        .background(if (active) palette.selectFill else palette.controlFill)
                        .semantics { selected = active }
                        .biliClickable(radius = BiliTokens.PillRadius, cue = BiliCue.Select, role = Role.Tab) {
                            subMode = mode
                        }
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "${mode.label} ($count)",
                        style = BiliType.caption().copy(fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium),
                        color = if (active) palette.primaryInk else palette.secondaryInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (subMode == NotesSubMode.NOTES) {
                val canExport = state.videoNotes.isNotEmpty()
                Box(
                    modifier = Modifier
                        .widthIn(min = BiliTokens.CompactButtonMinWidth).height(BiliTokens.HitCompact)
                        .clip(CircleShape)
                        .background(if (copiedFeedback) palette.blueSoft else palette.controlFill)
                        .semantics { contentDescription = "导出 Markdown 到剪贴板" }
                        .biliClickable(radius = BiliTokens.PillRadius, enabled = canExport) {
                            val md = exportVideoNotesMarkdown(detail.title, detail.bvid, state.videoNotes, detail.parts)
                            copiedFeedback = copyToClipboard(context, "BiliSpace 字幕笔记", md)
                            copyFailed = !copiedFeedback
                        }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (copyFailed) "复制失败 · 重试" else if (copiedFeedback) "已复制 MD" else "导出 MD",
                        style = BiliType.caption(),
                        color = when {
                            copiedFeedback -> palette.blueInk
                            canExport -> palette.primaryInk
                            else -> palette.tertiaryInk
                        },
                        maxLines = 1,
                    )
                }
            }
        }

        // Body list
        if (subMode == NotesSubMode.NOTES) {
            NotesListBody(
                notes = state.videoNotes,
                parts = detail.parts,
                currentCid = state.currentPart?.cid,
                seekable = state.seekable,
                onJump = actions::jumpToNote,
                onDelete = actions::deleteVideoNote,
            )
        } else {
            SubtitleTimelineBody(
                cues = cues,
                loadFailed = state.subtitleLoadFailed,
                loading = state.subtitleCues == null && !state.subtitleLoadFailed,
                seekable = state.seekable,
                positionMs = state.positionMs,
                onRetry = actions::requestSubtitleCues,
                onJump = actions::seekTo,
                onQuickCapture = { cue ->
                    actions.captureSubtitleNote(
                        remark = "",
                        positionMsOverride = cue.fromMs,
                        subtitleOverride = cue.content,
                    )
                },
            )
        }
    }
}

@Composable
private fun NotesListBody(
    notes: List<VideoNote>,
    parts: List<VideoPart>,
    currentCid: Long?,
    seekable: Boolean,
    onJump: (VideoNote) -> Unit,
    onDelete: (String) -> Unit,
) {
    val palette = LocalBiliPalette.current
    if (notes.isEmpty()) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp, horizontal = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BiliIcon(R.drawable.ic_bili_note, tint = palette.tertiaryInk, size = 32.dp)
                    Text("还没有时间轴笔记", style = BiliType.subtitle(), color = palette.primaryInk)
                    Text(
                        "点击上方「记一句」或在躺平听播中摘录当前字幕与时间点，点击笔记即可直跳对应秒数",
                        style = BiliType.meta(),
                        color = palette.secondaryInk,
                    )
                }
            }
        }
        return
    }
    val partByCid = remember(parts) { if (parts.size > 1) parts.associateBy { it.cid } else emptyMap() }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(notes, key = { it.id }) { note ->
            val part = partByCid[note.cid]
            NoteCardRow(
                note = note,
                part = part,
                isOtherPart = part != null && currentCid != null && part.cid != currentCid,
                seekable = seekable,
                onJump = { onJump(note) },
                onDelete = { onDelete(note.id) },
            )
        }
    }
}

@Composable
private fun NoteCardRow(
    note: VideoNote,
    part: VideoPart?,
    isOtherPart: Boolean,
    seekable: Boolean,
    onJump: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(BiliTokens.ControlRadius))
            .background(palette.insetSurface)
            .border(1.dp, palette.hairline, RoundedCornerShape(BiliTokens.ControlRadius))
            .biliClickable(enabled = isOtherPart || seekable, radius = BiliTokens.ControlRadius,
                cue = BiliCue.Select, onClick = onJump)
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (part != null) {
                Text(
                    text = formatNotePartLabel(part),
                    style = BiliType.caption(),
                    color = palette.blueInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .widthIn(max = 136.dp)
                        .background(palette.blueSoft, CircleShape)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            Text(
                text = formatNoteTimestamp(note.positionMs),
                style = BiliType.mono().copy(fontFamily = FontFamily.Monospace),
                color = palette.pinkInk,
                modifier = Modifier
                    .background(palette.pinkSoft, CircleShape)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
            Text(
                text = when {
                    isOtherPart && part != null -> "切至 P${part.page}"
                    seekable -> "点击跳转"
                    else -> "暂不可定位"
                },
                style = BiliType.caption(),
                color = palette.tertiaryInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .semantics { contentDescription = "删除笔记" }
                    .biliClickable(radius = BiliTokens.PillRadius, cue = BiliCue.Close, onClick = onDelete),
                contentAlignment = Alignment.Center,
            ) {
                BiliIcon(R.drawable.ic_bili_close, tint = palette.secondaryInk, size = 18.dp)
            }
        }
        if (note.subtitleExcerpt.isNotBlank()) {
            Text(
                text = note.subtitleExcerpt,
                style = BiliType.body(),
                color = palette.primaryInk,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(end = 8.dp),
            )
        }
        if (note.remark.isNotBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 8.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.blueSoft)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = note.remark,
                    style = BiliType.meta(),
                    color = palette.blueInk,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (note.subtitleExcerpt.isBlank() && note.remark.isBlank()) {
            Text(
                text = "时间点标记",
                style = BiliType.meta(),
                color = palette.secondaryInk,
            )
        }
    }
}

@Composable
private fun SubtitleTimelineBody(
    cues: List<SubtitleCue>,
    loadFailed: Boolean,
    loading: Boolean,
    seekable: Boolean,
    positionMs: Long,
    onRetry: () -> Unit,
    onJump: (Long) -> Unit,
    onQuickCapture: (SubtitleCue) -> Unit,
) {
    val palette = LocalBiliPalette.current
    if (loading) {
        CompanionLoading("正在加载字幕…")
        return
    }
    if (cues.isEmpty()) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp, horizontal = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BiliIcon(R.drawable.ic_bili_subtitle, tint = palette.tertiaryInk, size = 32.dp)
                    Text(
                        if (loadFailed) "字幕加载失败" else "当前视频暂无字幕轴",
                        style = BiliType.subtitle(),
                        color = palette.primaryInk,
                    )
                    Text(
                        if (loadFailed) "请检查网络后重试，或切换到「我的笔记」继续记录时间点"
                        else "切换到「我的笔记」仍可随时点击「记一句」保存时间点备注",
                        style = BiliType.meta(),
                        color = palette.secondaryInk,
                    )
                    if (loadFailed) {
                        BiliTextButton(
                            text = "重试加载字幕",
                            icon = R.drawable.ic_bili_refresh,
                            onClick = onRetry,
                        )
                    }
                }
            }
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        itemsIndexed(cues, key = { index, cue -> "$index-${cue.fromMs}" }) { _, cue ->
            val active = positionMs >= cue.fromMs && positionMs < cue.toMs
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = BiliTokens.HitCompact)
                    .clip(RoundedCornerShape(BiliTokens.ControlRadius))
                    .background(if (active) palette.selectFill else palette.insetSurface)
                    .biliClickable(enabled = seekable, radius = BiliTokens.ControlRadius, cue = BiliCue.Select) { onJump(cue.fromMs) }
                    .padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = formatNoteTimestamp(cue.fromMs),
                    style = BiliType.mono().copy(fontFamily = FontFamily.Monospace),
                    color = if (active) palette.primaryInk else palette.blueInk,
                    modifier = Modifier
                        .background(if (active) palette.controlFill else palette.blueSoft, CircleShape)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
                Text(
                    text = cue.content,
                    style = BiliType.body(),
                    color = palette.primaryInk,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(palette.controlFill)
                        .semantics { contentDescription = "摘录此句" }
                        .biliClickable(radius = BiliTokens.PillRadius) { onQuickCapture(cue) },
                    contentAlignment = Alignment.Center,
                ) {
                    BiliIcon(R.drawable.ic_bili_note, tint = palette.pinkInk, size = 18.dp)
                }
            }
        }
    }
}
