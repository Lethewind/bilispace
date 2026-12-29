package dev.lethewind.bilispace.ui

import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.model.SubtitleCue
import dev.lethewind.bilispace.model.VideoChapter
import dev.lethewind.bilispace.state.LocalPlaybackPositionMs
import dev.lethewind.bilispace.storyboard.SearchHit
import dev.lethewind.bilispace.storyboard.StoryboardCard
import dev.lethewind.bilispace.storyboard.StoryboardWallPlanner
import dev.lethewind.bilispace.storyboard.SubtitleSearchEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the viewer typed and chose. It outlives the wall, so reopening continues where they were. */
@Stable
internal class StoryboardSession {
    var query by mutableStateOf("")
    var onlyHits by mutableStateOf(false)
    var keepOpen by mutableStateOf(false)
}

internal const val StoryboardSearchDebounceMs = 120L
internal var storyboardSearchDispatcher: CoroutineDispatcher = Dispatchers.Default

internal fun storyboardDurationMs(state: PlayerUiState): Long = state.durationMs.takeIf { it > 0 }
    ?: (state.detail?.parts?.getOrNull(state.currentPartIndex)?.durationSec?.times(1_000L) ?: 0L)

internal fun canOpenStoryboard(state: PlayerUiState): Boolean =
    state.hasPart && state.seekable

/** Rotation and scale of one column of the wall; the outer columns turn towards the viewer. */
internal data class ArcTransform(val rotationY: Float, val scale: Float)

internal fun arcTransform(column: Int, columns: Int): ArcTransform {
    if (columns < 2) return ArcTransform(0f, 1f)
    val offset = column.toFloat() / (columns - 1) * 2f - 1f
    return ArcTransform(rotationY = offset * MaxArcDegrees, scale = 0.92f + 0.08f * abs(offset))
}

private const val MaxArcDegrees = 24f
private val MinCardWidth = 190.dp

private data class StoryboardSearchResult(
    val query: String = "",
    val hits: List<SearchHit> = emptyList(),
)

private data class SpriteLoadState(
    val bitmap: ImageBitmap?,
    val settled: Boolean,
)

private fun firstCueInRange(cues: List<SubtitleCue>?, startMs: Long, endMs: Long): String {
    if (cues.isNullOrEmpty()) return ""
    var low = 0
    var high = cues.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (cues[mid].fromMs < startMs) low = mid + 1 else high = mid
    }
    val cue = cues.getOrNull(low) ?: return ""
    return if (cue.fromMs < endMs) cue.content.trim() else ""
}

/** The wall in front of the picture, sliding away once it closes. Always uses the dark media palette. */
@Composable
internal fun StoryboardWallLayer(
    visible: Boolean,
    state: PlayerUiState,
    actions: BiliSpaceActions,
    videoshot: UiVideoshotInfo?,
    session: StoryboardSession,
    onClose: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(CinemaTokens.MotionMs)) + scaleIn(tween(CinemaTokens.MotionMs), initialScale = 1.04f),
        exit = fadeOut(tween(CinemaTokens.MotionMs)) + scaleOut(tween(CinemaTokens.MotionMs), targetScale = 1.04f),
    ) {
        CompositionLocalProvider(LocalBiliPalette provides BiliSpatialPalettes.ObsidianDark) {
            StoryboardWallPanel(
                durationMs = storyboardDurationMs(state),
                chapters = state.chapters,
                energy = state.highEnergyCurve,
                cues = state.subtitleCues,
                videoshot = videoshot,
                session = session,
                onRequestCues = actions::requestSubtitleCues,
                onJump = actions::jumpToTimestamp,
                onClose = onClose,
                subtitleLoadFailed = state.subtitleLoadFailed,
                partKey = state.detail?.bvid to state.currentPartIndex,
                onToggleAudioOnly = {
                    onClose()
                    actions.toggleAudioOnlyMode()
                },
            )
        }
    }
}

@Composable
internal fun StoryboardWallPanel(
    durationMs: Long,
    chapters: List<VideoChapter>,
    energy: List<Float>,
    /** Null while the subtitles are still on their way. */
    cues: List<SubtitleCue>?,
    videoshot: UiVideoshotInfo?,
    session: StoryboardSession,
    onRequestCues: () -> Unit,
    onJump: (Long) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    subtitleLoadFailed: Boolean = false,
    partKey: Any? = null,
    onToggleAudioOnly: (() -> Unit)? = null,
) {
    val palette = LocalBiliPalette.current
    val request by rememberUpdatedState(onRequestCues)
    var initialRequested by remember(partKey) { mutableStateOf(false) }
    LaunchedEffect(partKey, cues == null) {
        if (!initialRequested) {
            initialRequested = true
            if (!subtitleLoadFailed) request()
        } else if (cues == null && !subtitleLoadFailed) {
            request()
        }
    }

    val hasFrames = videoshot?.locateFrame(0) != null
    val moments = remember(durationMs, chapters, energy, hasFrames) {
        StoryboardWallPlanner.plan(durationMs, chapters, energy, hasFrames)
    }
    val topics by produceState(initialValue = emptyList<String>(), cues, chapters) {
        val snapshotCues = cues.orEmpty()
        value = if (snapshotCues.isEmpty() && chapters.isEmpty()) {
            emptyList()
        } else {
            withContext(storyboardSearchDispatcher) {
                SubtitleSearchEngine.topics(snapshotCues, chapters)
            }
        }
    }
    val query = session.query
    val terms = remember(query) { SubtitleSearchEngine.terms(query) }
    val searchResult by produceState(
        initialValue = StoryboardSearchResult(),
        query,
        cues,
        chapters,
        durationMs,
    ) {
        if (query.isBlank()) {
            value = StoryboardSearchResult(query = "", hits = emptyList())
            return@produceState
        }
        delay(StoryboardSearchDebounceMs)
        val snapshotCues = cues.orEmpty()
        val computed = withContext(storyboardSearchDispatcher) {
            SubtitleSearchEngine.search(query, snapshotCues, chapters).filter { it.timeMs < durationMs }
        }
        value = StoryboardSearchResult(query = query, hits = computed)
    }
    val hits = searchResult.hits.takeIf { searchResult.query == query }.orEmpty()
    val searching = terms.isNotEmpty()
    val searchPending = searching && searchResult.query != query
    val onlyHits = session.onlyHits && hits.isNotEmpty()
    val cards = remember(moments, hits, onlyHits) {
        if (onlyHits) StoryboardWallPlanner.hitCards(moments, hits) else StoryboardWallPlanner.cards(moments, hits)
    }
    // Recomposes only when playback moves on to another card, never on every clock tick.
    val clock = LocalPlaybackPositionMs.current?.collectAsState()
    val playing by remember(cards, clock) {
        derivedStateOf { clock?.value?.let { now -> cards.indexOfLast { it.moment.timeMs <= now } } ?: -1 }
    }

    val gridState = rememberLazyGridState()
    LaunchedEffect(query, hits, onlyHits, cues) {
        val target = if (searching) cards.indexOfFirst { it.hit != null } else playing
        gridState.scrollToItem(target.coerceAtLeast(0))
    }

    var anySpriteFailed by remember(videoshot) { mutableStateOf(false) }

    val focus = remember { FocusRequester() }
    var inputFocused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var shortcutKeyDown by remember { mutableStateOf<Int?>(null) }

    Column(
        modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF08090C), Color(0xFF13151B))))
            // Nothing below may react to a tap or drag that lands on the wall.
            .pointerInput(Unit) { detectTapGestures { focusManager.clearFocus() } }
            // Bubbled shortcuts: a focused text field takes G/A first; ESC and KEYCODE_BACK are handled by modalFocusAndEscape.
            .onKeyEvent { event ->
                val native = event.nativeKeyEvent
                val unmodified = !native.isCtrlPressed && !native.isAltPressed && !native.isMetaPressed
                val closes = native.keyCode == KeyEvent.KEYCODE_G && !inputFocused && unmodified
                val togglesAudio = native.keyCode == KeyEvent.KEYCODE_A && !inputFocused && unmodified &&
                    onToggleAudioOnly != null
                if (!closes && !togglesAudio) return@onKeyEvent false
                if (native.action == KeyEvent.ACTION_DOWN && native.repeatCount == 0) shortcutKeyDown = native.keyCode
                if (native.action == KeyEvent.ACTION_UP && shortcutKeyDown == native.keyCode) {
                    shortcutKeyDown = null
                    if (!native.isCanceled) {
                        if (togglesAudio) onToggleAudioOnly() else onClose()
                    }
                }
                true
            }
            .modalFocusAndEscape(onDismiss = onClose, requester = focus)
            .semantics { contentDescription = "摊开看画面墙" }
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.weight(1f).height(BiliTokens.HitCompact).background(palette.controlFill, CircleShape)
                    .padding(start = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BiliIcon(R.drawable.ic_bili_search, tint = palette.secondaryInk, size = 20.dp)
                BasicTextField(
                    value = session.query,
                    onValueChange = { session.query = it },
                    singleLine = true,
                    textStyle = BiliType.body().copy(color = palette.primaryInk),
                    cursorBrush = SolidColor(palette.pink),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        keyboard?.hide()
                        focus.requestFocus()
                    }),
                    modifier = Modifier.weight(1f)
                        .onFocusChanged { inputFocused = it.isFocused }
                        .semantics { contentDescription = "问片段或搜字幕" },
                    decorationBox = { field ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (session.query.isEmpty()) {
                                Label("问片段 / 搜字幕，例如：他在哪讲了价格", BiliType.meta(), palette.secondaryInk)
                            }
                            field()
                        }
                    },
                )
                if (session.query.isNotEmpty()) {
                    Chip("清除", selected = false) { session.query = "" }
                }
            }
            Chip("只看命中", selected = onlyHits, enabled = hits.isNotEmpty()) { session.onlyHits = !session.onlyHits }
            Chip("跳转后保留", selected = session.keepOpen) { session.keepOpen = !session.keepOpen }
            Box(
                Modifier.size(BiliTokens.HitCompact).background(palette.controlFill, CircleShape)
                    .semantics { contentDescription = "收起画面墙" }
                    .biliClickable(BiliTokens.PillRadius, onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                BiliIcon(R.drawable.ic_bili_close, tint = palette.primaryInk, size = 20.dp)
            }
        }
        val status = when {
            searchPending -> "搜索中…"
            searching && hits.isNotEmpty() -> "命中 ${StoryboardWallPlanner.hitCards(moments, hits).size} 处 · 点亮的画面从那句话开始播"
            searching && subtitleLoadFailed -> "字幕加载失败，点击重试后可搜字幕"
            searching && cues == null -> "字幕加载中…"
            searching && cues.isNullOrEmpty() -> "这个视频没有可搜的字幕，章节标题里也没有找到"
            searching -> "没找到，换个更短的词试试"
            subtitleLoadFailed -> "字幕加载失败 · 画面可以先点"
            cues == null -> "字幕加载中… 画面可以先点"
            cues.isEmpty() -> "这个视频没有字幕，只能按章节标题搜"
            !hasFrames -> "这个视频没有缩略图，按时间和章节摊开"
            else -> "摊开 ${cards.size} 个画面 · 点哪跳哪"
        }
        val topicChips: @Composable (Modifier) -> Unit = { slot ->
            Row(slot.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                topics.forEach { topic ->
                    Chip(topic, selected = session.query == topic) {
                        session.query = if (session.query == topic) "" else topic
                    }
                }
            }
        }
        val statusLine: @Composable () -> Unit = {
            Label(status, BiliType.caption(), palette.secondaryInk)
            if (subtitleLoadFailed) {
                Chip("重试字幕", selected = false) { request() }
            }
            if (anySpriteFailed) {
                Chip("重试缩略图", selected = false) {
                    anySpriteFailed = false
                    BiliImageCache.retryFailed()
                }
            }
        }
        // Topics and status share a line wherever both fit. The frames get the height back.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stacked = maxWidth < 860.dp && topics.isNotEmpty()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (stacked) topicChips(Modifier.fillMaxWidth())
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (!stacked && topics.isNotEmpty()) topicChips(Modifier.weight(1f))
                    statusLine()
                }
            }
        }

        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val columns = (maxWidth / MinCardWidth).toInt().coerceIn(2, 8)
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                itemsIndexed(cards, key = { _, card -> card.moment.timeMs }) { index, card ->
                    val summary = remember(card.moment.timeMs, cues, moments, durationMs) {
                        val end = moments.getOrNull(
                            StoryboardWallPlanner.momentIndexAt(moments, card.moment.timeMs) + 1,
                        )?.timeMs ?: durationMs
                        firstCueInRange(cues, card.moment.timeMs, end)
                    }
                    WallCard(
                        card = card,
                        videoshot = videoshot.takeIf { hasFrames },
                        summary = summary,
                        dimmed = hits.isNotEmpty() && card.hit == null,
                        playing = index == playing,
                        arc = arcTransform(index % columns, columns),
                        onSpriteFailed = { anySpriteFailed = true },
                        onRetrySprites = {
                            anySpriteFailed = false
                            BiliImageCache.retryFailed()
                        },
                    ) {
                        if (!searchPending && session.query == query) {
                            onJump(card.targetMs)
                            if (!session.keepOpen) onClose()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WallCard(
    card: StoryboardCard,
    videoshot: UiVideoshotInfo?,
    summary: String,
    dimmed: Boolean,
    playing: Boolean,
    arc: ArcTransform,
    onSpriteFailed: () -> Unit,
    onRetrySprites: () -> Unit,
    onClick: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    val hit = card.hit
    val alpha by animateFloatAsState(if (dimmed) 0.32f else 1f, tween(CinemaTokens.MotionMs), label = "storyboard-dim")
    val shape = RoundedCornerShape(14.dp)
    val time = formatPlaybackTime(card.targetMs)
    val title = card.moment.chapterTitle
    Column(
        Modifier
            .graphicsLayer {
                rotationY = arc.rotationY
                scaleX = arc.scale
                scaleY = arc.scale
                cameraDistance = 12f * density
                this.alpha = alpha
            }
            .then(
                if (hit == null) Modifier
                else Modifier.shadow(14.dp, shape, clip = false, ambientColor = Color.White, spotColor = Color.White),
            )
            .background(if (hit == null) Color.Transparent else Color(0xFF24262D), shape)
            .then(if (hit == null) Modifier else Modifier.border(1.5.dp, Color.White.copy(alpha = .85f), shape))
            .semantics(mergeDescendants = true) {
                contentDescription = listOf("画面 $time", title, hit?.excerpt.orEmpty())
                    .filter { it.isNotEmpty() }.joinToString("，")
                selected = hit != null
                if (playing) stateDescription = "正在播放"
            }
            .biliClickable(radius = 14.dp, onClick = onClick)
            .padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (videoshot != null) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Color.Black)) {
                SpriteThumbnail(
                    videoshot = videoshot,
                    timeMs = card.targetMs,
                    summary = hit?.excerpt ?: summary.ifEmpty { title },
                    onFailed = onSpriteFailed,
                    onRetry = onRetrySprites,
                )
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.5f)
                        .background(Brush.verticalGradient(*BiliMediaColors.CoverVignette)),
                )
                Box(Modifier.fillMaxSize().biliRimHighlight(Color.White.copy(alpha = .5f), 10.dp))
                val badge = if (playing) "正在播放" else card.moment.source.label
                if (badge.isNotEmpty()) Badge(badge, lit = playing, Modifier.align(Alignment.TopStart))
                Label(time, BiliType.caption(), Color.White, modifier = Modifier.align(Alignment.BottomEnd).padding(horizontal = 8.dp, vertical = 5.dp))
            }
        } else {
            Label(
                listOf(time, if (playing) "正在播放" else card.moment.source.label)
                    .filter { it.isNotEmpty() }.joinToString(" · "),
                BiliType.mono(), palette.primaryInk,
            )
        }
        val caption = hit?.excerpt ?: title.ifEmpty { summary }
        // Fixed height keeps the rows of the wall level.
        Box(Modifier.fillMaxWidth().height(if (videoshot != null) 38.dp else 54.dp).padding(horizontal = 6.dp)) {
            Label(
                (if (card.moreHits > 0) "+${card.moreHits} 处 · " else "") + caption,
                BiliType.caption(),
                if (hit != null) palette.primaryInk else palette.secondaryInk,
                maxLines = if (videoshot != null) 2 else 3,
            )
        }
    }
}

/** One frame cropped from a videoshot sprite sheet, shared with the scrub preview through [BiliImageCache]. */
@Composable
private fun SpriteThumbnail(
    videoshot: UiVideoshotInfo,
    timeMs: Long,
    summary: String,
    onFailed: () -> Unit,
    onRetry: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    val context = LocalContext.current
    val frame = remember(videoshot, timeMs) { videoshot.locateFrame(timeMs) }
    val latestOnFailed by rememberUpdatedState(onFailed)
    val url = frame?.sheetUrl.orEmpty()
    fun cached() = BiliImageCache.peekSheet(url).let { SpriteLoadState(it, settled = it != null || url.isBlank()) }
    val state by produceState(initialValue = cached(), url) {
        value = cached()
        if (value.settled) {
            if (value.bitmap == null) latestOnFailed()
            return@produceState
        }
        withContext(Dispatchers.IO) { BiliImageCache.ensureDiskCache(context) }
        BiliImageCache.ensureNetworkObserver(context)
        var attempt = BiliImageCache.retryVersion()
        while (true) {
            val loaded = BiliImageCache.loadSheet(url)
            if (loaded != null) {
                value = SpriteLoadState(loaded, settled = true)
                return@produceState
            }
            value = SpriteLoadState(null, settled = true)
            latestOnFailed()
            attempt = BiliImageCache.awaitRetry(context, after = attempt)
            val hit = BiliImageCache.peekSheet(url)
            if (hit != null) {
                value = SpriteLoadState(hit, settled = true)
                return@produceState
            }
            value = SpriteLoadState(null, settled = false)
        }
    }
    val image = state.bitmap
    if (image != null && frame != null) {
        val src = frame.scaledTo(image.width, image.height)
        Canvas(Modifier.fillMaxSize()) {
            drawImage(
                image = image,
                srcOffset = IntOffset(src.srcX, src.srcY),
                srcSize = IntSize(src.srcWidth, src.srcHeight),
                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                filterQuality = FilterQuality.Low,
            )
        }
        return
    }
    if (!state.settled) {
        Box(Modifier.fillMaxSize().biliShimmer(rememberBiliShimmer()))
        return
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.insetSurface)
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            BiliIcon(R.drawable.ic_bili_spark_tv, tint = palette.tertiaryInk, size = 18.dp)
            Label("缩略图加载失败", BiliType.caption(), palette.secondaryInk)
            if (summary.isNotBlank()) {
                Label(summary, BiliType.caption(), palette.tertiaryInk, maxLines = 1)
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .background(palette.controlFill, RoundedCornerShape(6.dp))
                .biliClickable(radius = 6.dp, onClick = onRetry)
                .padding(horizontal = 6.dp, vertical = 2.dp),
        ) {
            Label("重试", BiliType.caption(), palette.primaryInk)
        }
    }
}

@Composable
private fun Badge(text: String, lit: Boolean, modifier: Modifier) {
    Row(
        modifier.padding(6.dp).background(BiliMediaColors.CoverTag, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (lit) Box(Modifier.size(6.dp).background(BiliSpatialPalettes.Pink, CircleShape))
        Label(text, BiliType.caption(), Color.White)
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val palette = LocalBiliPalette.current
    Box(
        Modifier.heightIn(min = BiliTokens.HitCompact).widthIn(min = 56.dp)
            .background(if (selected) palette.selectFill else palette.controlFill, CircleShape)
            .semantics { this.selected = selected }
            .biliClickable(BiliTokens.PillRadius, enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label(
            label, BiliType.meta(),
            when {
                !enabled -> palette.secondaryInk.copy(alpha = 0.5f)
                selected -> palette.primaryInk
                else -> palette.secondaryInk
            },
        )
    }
}

/** Foundation text, so this file adds no platform UI dependency to the flat build. */
@Composable
private fun Label(text: String, style: TextStyle, color: Color, maxLines: Int = 1, modifier: Modifier = Modifier) {
    BasicText(text, modifier = modifier, style = style.copy(color = color), maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}
