package dev.lethewind.bilispace.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.BuildConfig
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.AppSettings
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.DanmakuSettings
import dev.lethewind.bilispace.model.SpatialDanmakuMode
import dev.lethewind.bilispace.model.PlaybackLoopMode
import dev.lethewind.bilispace.model.VideoAspectMode
import dev.lethewind.bilispace.model.UserProfile
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

/** How much a settings row may put side by side. */
private enum class SettingRows {
    Stacked, ChipsInline, Inline;

    companion object {
        fun of(column: Dp) = when {
            column < BiliBreakpoints.SettingChipsInline -> Stacked
            column < BiliBreakpoints.SettingRowInline -> ChipsInline
            else -> Inline
        }
    }
}

private val LocalSettingRows = staticCompositionLocalOf { SettingRows.Inline }


/** One scrolling column of group cards. Rows stack when the column itself, not the window, is narrow. */
@Composable
private fun SettingsColumn(state: LazyListState, modifier: Modifier = Modifier, content: LazyListScope.() -> Unit) {
    BoxWithConstraints(modifier.fillMaxHeight()) {
        CompositionLocalProvider(LocalSettingRows provides SettingRows.of(maxWidth)) {
            LazyColumn(
                state = state,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 40.dp),
                verticalArrangement = Arrangement.spacedBy(BiliTokens.GapMin),
                horizontalAlignment = Alignment.CenterHorizontally,
                content = content,
            )
        }
    }
}

/** Appearance uses the local preview. Playback continuity and filters update the stored model directly. */
@Composable
fun SettingsView(
    appSettings: AppSettings,
    actions: BiliSpaceActions,
    settings: UiAppSettings,
    user: UserProfile?,
    onSettingsChange: (UiAppSettings) -> Unit,
    onLogin: () -> Unit,
    onSwitchAccount: () -> Unit,
    onLogout: () -> Unit,
    imageCacheBytes: Long,
    onClearImageCache: () -> Unit,
    modifier: Modifier = Modifier,
    appVersionName: String = BuildConfig.VERSION_NAME,
    topRequest: Int = 0,
) {
    val twoColumns = LocalBiliWindowClass.current.width == BiliWindowWidthClass.Expanded
    val singleList = rememberLazyListState()
    // Each column in the two-column layout owns its own list state so resizing never mismatches item indices.
    val leftList = rememberLazyListState()
    val rightList = rememberLazyListState()
    LaunchedEffect(topRequest) {
        if (topRequest != 0) {
            if (twoColumns) {
                launch { leftList.animateScrollToItem(0) }
                rightList.animateScrollToItem(0)
            } else {
                singleList.animateScrollToItem(0)
            }
        }
    }
    // Hoisted above the single/two-column split so resizing across 1360 dp never drops draft or confirmation state.
    var keywordDraft by rememberSaveable { mutableStateOf("") }
    var resetConfirming by remember { mutableStateOf(false) }
    LaunchedEffect(resetConfirming) {
        if (resetConfirming) {
            delay(5_000L)
            resetConfirming = false
        }
    }
    var showGuide by remember { mutableStateOf(false) }
    val prepareGuide = rememberOverlayBackHandler({ showGuide }) { showGuide = false }
    val appearance: LazyListScope.() -> Unit = {
        // One lazy item, so the single-column scroll positions of the other groups stay put.
        item(key = "appearance") {
            Column(verticalArrangement = Arrangement.spacedBy(BiliTokens.GapMin)) {
                AppearanceGroup(settings, onSettingsChange)
                SoundGroup(appSettings, actions)
            }
        }
    }
    val playback: LazyListScope.() -> Unit = {
        item(key = "playback") { PlaybackGroup(settings, onSettingsChange, appSettings, actions) }
        item(key = "danmaku") {
            DanmakuGroup(
                settings = settings,
                onChange = onSettingsChange,
                filters = appSettings.danmakuSettings,
                actions = actions,
                keywordDraft = keywordDraft,
                onKeywordDraftChange = { keywordDraft = it },
            )
        }
    }
    val account: LazyListScope.() -> Unit = {
        item(key = "account") {
            AccountStorageGroup(
                user = user,
                onLogin = onLogin,
                onSwitchAccount = onSwitchAccount,
                onLogout = onLogout,
                imageCacheBytes = imageCacheBytes,
                onClearImageCache = onClearImageCache,
                appVersionName = appVersionName,
                onShowGuide = { prepareGuide(); showGuide = true },
                confirmingReset = resetConfirming,
                onConfirmingResetChange = { resetConfirming = it },
                onReset = {
                    actions.resetSettingsToDefault()
                },
            )
        }
    }
    Box(modifier.fillMaxSize()) {
        if (twoColumns) {
            // 16 dp plus both columns' 4 dp edge padding.
            Row(horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapMin)) {
                SettingsColumn(leftList, Modifier.weight(1f)) { appearance(); account() }
                SettingsColumn(rightList, Modifier.weight(1f)) { playback() }
            }
        } else {
            SettingsColumn(singleList) { appearance(); playback(); account() }
        }
        if (showGuide) {
            WindowOverlayPortal("gesture-guide") {
                GestureGuideModal { showGuide = false }
            }
        }
    }
}

// =====================================================================================
// Groups
// =====================================================================================

@Composable
private fun AppearanceGroup(settings: UiAppSettings, onChange: (UiAppSettings) -> Unit) {
    val dimming = if (BuildConfig.FLAVOR == "compat3d") "环境调暗" else "影院调暗"
    SettingsGroupCard(icon = R.drawable.ic_bili_appearance, title = "外观与显示", subtitle = "外观与「$dimming」相互独立") {
        SettingLabel(title = "外观模式", description = settings.appearanceMode.hint)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapMin), modifier = Modifier.fillMaxWidth()) {
            UiAppearanceMode.entries.forEach { mode ->
                AppearanceTile(
                    mode = mode,
                    selected = settings.appearanceMode == mode,
                    onClick = { onChange(settings.copy(appearanceMode = mode)) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        SettingDivider()
        SettingChoiceRow(
            title = "列表密度",
            description = "每行最多显示的列数；窗口较窄时会自动减少，拉宽窗口即可恢复",
            options = listOf("3 列舒适" to 3, "4 列默认" to 4, "5 列极速" to 5),
            selected = settings.safeGridColumns,
            onSelect = { onChange(settings.copy(gridColumns = it)) },
        )
    }
}

@Composable
private fun SoundGroup(appSettings: AppSettings, actions: BiliSpaceActions) {
    SettingsGroupCard(icon = R.drawable.ic_bili_headphones, title = "声音", subtitle = "头部追踪双耳声场") {
        SettingSwitchRow(
            title = "空间声",
            description = "仅 48 kHz 立体声与 5.1 生效",
            checked = appSettings.spatialAudio,
            onCheckedChange = { enabled -> actions.updateSettings { it.copy(spatialAudio = enabled) } },
        )
    }
}

@Composable
private fun PlaybackGroup(
    settings: UiAppSettings,
    onChange: (UiAppSettings) -> Unit,
    appSettings: AppSettings,
    actions: BiliSpaceActions,
) {
    SettingsGroupCard(icon = R.drawable.ic_bili_play, title = "播放与窗口", subtitle = "画质、编码与播放窗口") {
        if (BuildConfig.FLAVOR != "compat3d") {
            SettingSwitchRow(
                title = "独立巨幕窗口播放",
                description = "开启后视频在单独的巨幕窗口播放，可自由摆放缩放；关闭时直接在主窗口内播放，返回列表更快。",
                checked = settings.standaloneCinemaWindow,
                onCheckedChange = { onChange(settings.copy(standaloneCinemaWindow = it)) },
            )
            SettingDivider()
        }
        SettingSwitchRow(
            title = "播控栏常驻显示",
            description = "关闭时播放 3.5 秒无操作自动隐藏，获得最大观影画面；开启后播控栏常驻于画面正下方",
            checked = settings.alwaysShowPlayerControls,
            onCheckedChange = { onChange(settings.copy(alwaysShowPlayerControls = it)) },
        )
        SettingDivider()
        SettingChoiceRow(
            title = "默认画质",
            description = "4K / 1080P60 需大会员，超出权限时自动降级",
            options = listOf("4K" to 120, "1080P60" to 116, "1080P" to 80, "720P" to 64),
            selected = settings.defaultQualityQn,
            onSelect = { onChange(settings.copy(defaultQualityQn = it)) },
        )
        SettingDivider()
        SettingSwitchRow(
            title = "优先 HEVC 编码",
            description = "同画质下码率更低、更清晰；遇到解码异常可关闭改用 AVC",
            checked = settings.preferHevc,
            onCheckedChange = { onChange(settings.copy(preferHevc = it)) },
        )
        SettingDivider()
        SettingSwitchRow(
            title = "优先无损 Hi-Res 音轨",
            description = "支持时优先选择 FLAC 无损音轨，解码不兼容时自动回退标准 AAC",
            checked = settings.preferHiResAudio,
            onCheckedChange = { onChange(settings.copy(preferHiResAudio = it)) },
        )
        SettingDivider()
        SettingChoiceRow(
            title = "默认播放循环",
            description = "新视频开始播放时使用的模式",
            options = PlaybackLoopMode.entries.map { it.label to it },
            selected = appSettings.playbackLoopMode,
            onSelect = { mode -> actions.updateSettings { it.copy(playbackLoopMode = mode) } },
        )
        SettingDivider()
        SettingChoiceRow(
            title = "默认画面比例",
            description = "新视频开始播放时使用的画面比例",
            options = VideoAspectMode.entries.map { it.label to it },
            selected = appSettings.videoAspectMode,
            onSelect = { mode -> actions.updateSettings { it.copy(videoAspectMode = mode) } },
        )
        SettingDivider()
        SettingSwitchRow(
            title = "自动连播分 P",
            description = "当前分 P 播完后自动播放下一 P",
            checked = settings.autoPlayNextPart,
            onCheckedChange = { onChange(settings.copy(autoPlayNextPart = it)) },
        )
        SettingDivider()
        SettingSwitchGroup { switchModifier ->
            SettingSwitchRow(
                title = "记忆上次播放进度（断点续播）",
                description = "再次打开视频时，从上次离开的位置继续播放",
                checked = appSettings.resumePlaybackEnabled,
                modifier = switchModifier,
                onCheckedChange = { enabled -> actions.updateSettings { it.copy(resumePlaybackEnabled = enabled) } },
            )
            SettingSwitchRow(
                title = "播完自动连播相关推荐",
                description = "最后一集结束后倒计时 5 秒，可随时取消",
                checked = appSettings.autoPlayRelated,
                modifier = switchModifier,
                onCheckedChange = { enabled -> actions.updateSettings { it.copy(autoPlayRelated = enabled) } },
            )
        }
        SettingDivider()
        SettingFloatChoiceRow(
            title = "默认倍速",
            description = "每个新视频的起始播放速度",
            options = listOf("0.75x" to 0.75f, "1.0x" to 1.0f, "1.25x" to 1.25f, "1.5x" to 1.5f, "2.0x" to 2.0f),
            current = settings.defaultPlaybackSpeed,
            onSelect = { onChange(settings.copy(defaultPlaybackSpeed = it)) },
        )
        SettingDivider()
        SettingSwitchRow(
            title = "高能进度条",
            description = "在进度条上方显示弹幕热度，快速找到精彩片段",
            checked = appSettings.highEnergyBarEnabled,
            onCheckedChange = { enabled -> actions.updateSettings { it.copy(highEnergyBarEnabled = enabled) } },
        )
        SettingDivider()
        SettingSwitchRow(
            title = "自动跳过恰饭片段",
            description = "基于 SponsorBlock 社区标注，自动跳过广告与赞助口播",
            checked = settings.sponsorBlockAutoSkip,
            onCheckedChange = { onChange(settings.copy(sponsorBlockAutoSkip = it)) },
        )
        SettingDivider()
        SettingChoiceRow(
            title = "自动跳过片头",
            options = listOf("关" to 0, "30秒" to 30, "60秒" to 60, "90秒" to 90, "120秒" to 120),
            selected = appSettings.skipIntroSec,
            onSelect = { sec -> actions.updateSettings { it.copy(skipIntroSec = sec) } },
        )
        SettingDivider()
        SettingChoiceRow(
            title = "提前跳过片尾",
            options = listOf("关" to 0, "15秒" to 15, "30秒" to 30, "60秒" to 60, "90秒" to 90),
            selected = appSettings.skipOutroSec,
            onSelect = { sec -> actions.updateSettings { it.copy(skipOutroSec = sec) } },
        )
        Text(
            "正文不足 30 秒或已有续播断点时不触发；手动拖进片尾后本集自动暂停跳过",
            style = BiliType.meta(), color = LocalBiliPalette.current.secondaryInk,
            modifier = Modifier.padding(start = 6.dp, top = 8.dp),
        )
    }
}

@Composable
private fun DanmakuGroup(
    settings: UiAppSettings,
    onChange: (UiAppSettings) -> Unit,
    filters: DanmakuSettings,
    actions: BiliSpaceActions,
    keywordDraft: String,
    onKeywordDraftChange: (String) -> Unit,
) {
    fun updateFilters(change: (DanmakuSettings) -> DanmakuSettings) {
        actions.updateSettings { it.copy(danmakuSettings = change(it.danmakuSettings)) }
    }

    SettingsGroupCard(icon = R.drawable.ic_bili_danmaku, title = "弹幕与字幕", subtitle = "新视频的默认弹幕样式与字幕") {
        SettingSwitchRow(
            title = "默认开启弹幕",
            description = "播放时可随时在播控栏切换",
            checked = settings.danmakuEnabledByDefault,
            onCheckedChange = { onChange(settings.copy(danmakuEnabledByDefault = it)) },
        )
        SettingDivider()
        if (BuildConfig.FLAVOR == "spatial") {
            SettingChoiceRow(
                title = "空间弹幕",
                description = "在曲面或立体影院中生效",
                options = listOf(
                    "关闭（平面）" to SpatialDanmakuMode.FLAT,
                    "同心曲面" to SpatialDanmakuMode.CONCENTRIC,
                    "分区景深" to SpatialDanmakuMode.RIBBONS,
                ),
                selected = filters.spatialMode,
                onSelect = { mode -> updateFilters { it.withSpatialMode(mode) } },
            )
            SettingDivider()
        }
        SettingSwitchGroup(described = false) { switchModifier ->
            SettingSwitchRow("顶部弹幕", null, filters.showTop, switchModifier) { enabled ->
                updateFilters { it.copy(showTop = enabled) }
            }
            SettingSwitchRow("底部弹幕", null, filters.showBottom, switchModifier) { enabled ->
                updateFilters { it.copy(showBottom = enabled) }
            }
            SettingSwitchRow("彩色弹幕", null, filters.showColor, switchModifier) { enabled ->
                updateFilters { it.copy(showColor = enabled) }
            }
        }
        SettingDivider()
        KeywordFilter(
            keywords = filters.blockKeywords,
            update = ::updateFilters,
            draft = keywordDraft,
            onDraftChange = onKeywordDraftChange,
        )
        SettingDivider()
        SettingFloatChoiceRow(
            title = "弹幕不透明度",
            options = listOf("30%" to 0.3f, "55%" to 0.55f, "85%" to 0.85f, "100%" to 1f),
            current = settings.danmakuOpacity,
            onSelect = { onChange(settings.copy(danmakuOpacity = it)) },
        )
        SettingDivider()
        SettingFloatChoiceRow(
            title = "弹幕字号",
            options = listOf("小" to 0.8f, "标准" to 1f, "大" to 1.25f, "特大" to 1.5f),
            current = settings.danmakuFontScale,
            onSelect = { onChange(settings.copy(danmakuFontScale = it)) },
        )
        SettingDivider()
        SettingFloatChoiceRow(
            title = "显示区域",
            options = listOf("1/4" to 0.25f, "半屏" to 0.5f, "3/4" to 0.75f, "满屏" to 1f),
            current = settings.danmakuDisplayArea,
            onSelect = { onChange(settings.copy(danmakuDisplayArea = it)) },
        )
        SettingDivider()
        SettingFloatChoiceRow(
            title = "弹幕速度",
            options = listOf("慢" to 0.75f, "标准" to 1f, "快" to 1.35f, "极快" to 1.75f),
            current = settings.danmakuSpeed,
            onSelect = { onChange(settings.copy(danmakuSpeed = it)) },
        )
        SettingDivider()
        SettingSwitchRow(
            title = "默认开启 AI / CC 字幕",
            description = "视频带有字幕时自动显示在画面底部",
            checked = settings.subtitleEnabledByDefault,
            onCheckedChange = { onChange(settings.copy(subtitleEnabledByDefault = it)) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KeywordFilter(
    keywords: List<String>,
    update: ((DanmakuSettings) -> DanmakuSettings) -> Unit,
    compact: Boolean = false,
    draft: String? = null,
    onDraftChange: ((String) -> Unit)? = null,
) {
    val palette = LocalBiliPalette.current
    var localInput by rememberSaveable { mutableStateOf("") }
    val input = draft ?: localInput
    val setInput: (String) -> Unit = onDraftChange ?: { localInput = it }
    val stacked = !compact && LocalSettingRows.current == SettingRows.Stacked
    val word = input.trim()
    val canAdd = word.isNotEmpty() && keywords.none { it.equals(word, ignoreCase = true) }
    fun add() {
        if (!canAdd) return
        update { it.copy(blockKeywords = it.blockKeywords + word) }
        setInput("")
    }

    if (compact) {
        Text("弹幕屏蔽关键词", style = BiliType.subtitle(), color = palette.primaryInk)
    } else if (stacked) {
        SettingLabel("弹幕屏蔽关键词", "隐藏包含关键词的弹幕，不区分大小写", Modifier.padding(horizontal = 6.dp))
        Spacer(Modifier.height(8.dp))
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!compact && !stacked) SettingLabel("弹幕屏蔽关键词", "隐藏包含关键词的弹幕，不区分大小写", Modifier.weight(1f))
        BasicTextField(
            value = input,
            onValueChange = setInput,
            singleLine = true,
            textStyle = BiliType.body().copy(color = palette.primaryInk),
            cursorBrush = SolidColor(palette.pink),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { add() }),
            modifier = Modifier.weight(1.2f).height(BiliTokens.HitMin)
                .background(palette.controlFill, CircleShape)
                .semantics { contentDescription = "弹幕屏蔽关键词" },
            decorationBox = { field ->
                Box(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentAlignment = Alignment.CenterStart) {
                    if (input.isEmpty()) Text("输入关键词", style = BiliType.body(), color = palette.tertiaryInk)
                    field()
                }
            },
        )
        BiliTextButton("添加", onClick = ::add, enabled = canAdd)
    }
    if (keywords.isNotEmpty()) {
        FlowRow(
            Modifier.fillMaxWidth().padding(start = 6.dp, top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            keywords.forEach { keyword ->
                Row(
                    Modifier.height(BiliTokens.HitCompact).background(palette.pinkSoft, CircleShape)
                        .semantics { contentDescription = "移除屏蔽词 $keyword" }
                        .biliClickable(radius = BiliTokens.PillRadius) {
                            update { it.copy(blockKeywords = it.blockKeywords - keyword) }
                        }
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(keyword, style = BiliType.body(), color = palette.primaryInk,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 240.dp))
                    Text("×", style = BiliType.subtitle(), color = palette.pinkInk)
                }
            }
        }
    }
}

@Composable
private fun AccountStorageGroup(
    user: UserProfile?,
    onLogin: () -> Unit,
    onSwitchAccount: () -> Unit,
    onLogout: () -> Unit,
    imageCacheBytes: Long,
    onClearImageCache: () -> Unit,
    appVersionName: String,
    onShowGuide: () -> Unit,
    confirmingReset: Boolean,
    onConfirmingResetChange: (Boolean) -> Unit,
    onReset: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    // Bumped after a local clear so the fallback size snapshot is re-read without main-thread disk I/O.
    var cacheTick by remember { mutableIntStateOf(0) }
    val cacheBytes = remember(imageCacheBytes, cacheTick) {
        if (imageCacheBytes >= 0L) imageCacheBytes else BiliImageCache.cachedTotalBytesSnapshot()
    }
    SettingsGroupCard(icon = R.drawable.ic_bili_up_badge, title = "账号与存储", subtitle = "登录状态、缓存与版本信息") {
        // Beside both buttons a narrow column has no room for the name, level and membership badges.
        val stackActions = LocalSettingRows.current < SettingRows.Inline
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 76.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (user != null) {
                BiliAvatarImage(url = user.faceUrl, name = user.name, size = 52.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(text = user.name, style = BiliType.subtitle(), color = palette.primaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        AccountBadges(user)
                    }
                    Text(text = "UID ${user.mid}", style = BiliType.meta(), color = palette.tertiaryInk, maxLines = 1)
                }
                if (!stackActions) AccountActions(onSwitchAccount, onLogout)
            } else {
                Box(Modifier.size(52.dp).clip(CircleShape).background(palette.blueSoft), contentAlignment = Alignment.Center) {
                    BiliIcon(R.drawable.ic_bili_qr, tint = palette.blue, size = 26.dp)
                }
                Spacer(Modifier.width(14.dp))
                SettingLabel(title = "尚未登录", description = "推荐网页登录：短信验证码即可，全程不用摘头显", modifier = Modifier.weight(1f))
                Spacer(Modifier.width(BiliTokens.GapCozy))
                BiliTextButton(text = "登录", icon = R.drawable.ic_bili_qr, onClick = onLogin)
            }
        }
        if (user != null && stackActions) {
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.End) {
                AccountActions(onSwitchAccount, onLogout)
            }
        }
        SettingDivider()
        Row(Modifier.fillMaxWidth().heightIn(min = BiliTokens.HitMin), verticalAlignment = Alignment.CenterVertically) {
            SettingLabel(
                title = "图片缓存",
                description = "当前占用 ${formatBytes(cacheBytes)} · 封面与头像会按需重新加载",
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(BiliTokens.GapCozy))
            BiliTextButton(
                text = "清理缓存",
                icon = R.drawable.ic_bili_storage,
                primary = false,
                onClick = {
                    onClearImageCache()
                    cacheTick++
                },
            )
        }
        SettingDivider()
        val confirming = confirmingReset
        val requestReset = {
            if (confirming) {
                onConfirmingResetChange(false)
                onReset()
            } else onConfirmingResetChange(true)
        }
        val stackReset = LocalSettingRows.current == SettingRows.Stacked && confirming
        if (stackReset) {
            Column(
                Modifier.fillMaxWidth()
                    .background(palette.pinkSoft, RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SettingLabel(
                    title = "恢复默认设置",
                    description = "仅重置外观、播放与弹幕偏好，保留账号登录、断点续播与搜索历史",
                    modifier = Modifier.fillMaxWidth().biliClickable(onClick = requestReset),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BiliTokens.GapCozy, Alignment.End),
                ) {
                    Text("5 秒内再次点击", style = BiliType.meta(), color = palette.pinkInk)
                    BiliTextButton(
                        text = "确认恢复",
                        icon = R.drawable.ic_bili_warning,
                        primary = true,
                        onClick = requestReset,
                    )
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().heightIn(min = BiliTokens.HitMin)
                    .background(if (confirming) palette.pinkSoft else Color.Transparent, RoundedCornerShape(16.dp))
                    .padding(start = if (confirming) 14.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SettingLabel(
                    title = "恢复默认设置",
                    description = "仅重置外观、播放与弹幕偏好，保留账号登录、断点续播与搜索历史",
                    modifier = Modifier.weight(1f).biliClickable(onClick = requestReset),
                )
                Spacer(Modifier.width(BiliTokens.GapCozy))
                if (confirming) {
                    Text("5 秒内再次点击", style = BiliType.meta(), color = palette.pinkInk)
                    Spacer(Modifier.width(BiliTokens.GapCozy))
                }
                BiliTextButton(
                    text = if (confirming) "确认恢复" else "恢复默认",
                    icon = if (confirming) R.drawable.ic_bili_warning else R.drawable.ic_bili_refresh,
                    primary = confirming,
                    onClick = requestReset,
                )
            }
        }
        SettingDivider()
        Row(
            Modifier.fillMaxWidth().heightIn(min = BiliTokens.HitMin)
                .biliClickable(radius = 16.dp, onClick = onShowGuide),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingLabel(
                title = "MR 手势与操作指南",
                description = "画布操控、长按三连与影院缩放",
                modifier = Modifier.weight(1f),
            )
            BiliIcon(R.drawable.ic_bili_chevron_right, tint = palette.secondaryInk, size = 24.dp)
        }
        SettingDivider()
        Row(Modifier.fillMaxWidth().heightIn(min = BiliTokens.HitMin), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(Brush.linearGradient(BiliGradients.Brand)),
                contentAlignment = Alignment.Center,
            ) {
                BiliIcon(R.drawable.ic_bili_spark_tv, tint = Color.White, size = 26.dp)
            }
            Spacer(Modifier.width(14.dp))
            SettingLabel(
                title = "关于哔哩空间 v$appVersionName",
                description = "为 PICO Space Pro 打造的空间版哔哩哔哩 · 非官方第三方客户端",
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(BiliTokens.GapCozy))
            BiliPill("旗舰版", container = palette.controlFill, content = palette.primaryInk, style = BiliType.tooltip())
        }
    }
}

@Composable
private fun AccountActions(onSwitchAccount: () -> Unit, onLogout: () -> Unit) {
    BiliTextButton(text = "切换账号", primary = false, onClick = onSwitchAccount)
    // Destructive action keeps >= 24 dp from its neighbour.
    Spacer(Modifier.width(BiliTokens.DestructiveGap))
    BiliTextButton(text = "退出登录", icon = R.drawable.ic_bili_logout, primary = false, cue = BiliCue.Close, onClick = onLogout)
}

// =====================================================================================
// Building blocks
// =====================================================================================

@Composable
private fun SettingsGroupCard(
    @DrawableRes icon: Int,
    title: String,
    subtitle: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalBiliPalette.current
    Column(
        modifier = Modifier
            .widthIn(max = 1080.dp)
            .fillMaxWidth()
            .biliThemedGlass(fill = palette.cardSurface, radius = BiliTokens.WindowRadius)
            .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 12.dp)) {
            Box(Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(palette.controlFill), contentAlignment = Alignment.Center) {
                BiliIcon(icon, tint = palette.primaryInk, size = 20.dp)
            }
            Spacer(Modifier.width(12.dp))
            Text(text = title, style = BiliType.title(), color = palette.primaryInk)
            Spacer(Modifier.width(12.dp))
            Text(text = subtitle, style = BiliType.meta(), color = palette.tertiaryInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        content()
    }
}

@Composable
private fun SettingLabel(title: String, description: String?, modifier: Modifier = Modifier) {
    val palette = LocalBiliPalette.current
    Column(modifier) {
        Text(
            text = title,
            style = BiliType.body().copy(fontWeight = FontWeight.SemiBold),
            color = palette.primaryInk,
            maxLines = if (LocalSettingRows.current == SettingRows.Inline) 1 else 2,
        )
        if (!description.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(text = description, style = BiliType.meta(), color = palette.tertiaryInk, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SettingDivider() {
    val palette = LocalBiliPalette.current
    // Keep the additional spatial row inside a tall two-column window without shrinking hit targets.
    val compact = BuildConfig.FLAVOR == "spatial" && LocalSettingRows.current == SettingRows.ChipsInline
    Box(Modifier.padding(vertical = if (compact) 4.dp else 6.dp).fillMaxWidth().height(1.dp).background(palette.hairline))
}

@Composable
private fun SettingSwitchGroup(described: Boolean = true, content: @Composable (Modifier) -> Unit) {
    val needed = if (described) SettingRows.Inline else SettingRows.ChipsInline
    if (LocalSettingRows.current < needed) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content(Modifier)
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            content(Modifier.weight(1f))
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    description: String?,
    checked: Boolean,
    modifier: Modifier = Modifier,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = BiliTokens.HitMin)
            .biliClickable(radius = BiliTokens.ControlRadius, cue = if (checked) BiliCue.Off else BiliCue.On, role = Role.Switch) {
                onCheckedChange(!checked)
            }
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingLabel(title = title, description = description, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(BiliTokens.GapMin))
        BiliSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> SettingChoiceRow(
    title: String,
    description: String? = null,
    options: List<Pair<String, T>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    val chips: @Composable () -> Unit = {
        options.forEach { (label, value) ->
            val isSelected = value == selected
            BiliChoiceChip(
                label = label,
                selected = isSelected,
                onClick = { if (!isSelected) onSelect(value) },
            )
        }
    }
    val modifier = Modifier.fillMaxWidth().heightIn(min = BiliTokens.HitMin).padding(horizontal = 6.dp)
    if (LocalSettingRows.current == SettingRows.Stacked) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingLabel(title = title, description = description)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                chips()
            }
        }
    } else {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            SettingLabel(title = title, description = description, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(BiliTokens.GapMin))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { chips() }
        }
    }
}

@Composable
private fun SettingFloatChoiceRow(
    title: String,
    description: String? = null,
    options: List<Pair<String, Float>>,
    current: Float,
    onSelect: (Float) -> Unit,
) {
    val nearest = options.minByOrNull { abs(it.second - current) }?.second ?: current
    SettingChoiceRow(title = title, description = description, options = options, selected = nearest, onSelect = onSelect)
}

/** Mini live preview of each appearance (rendered with that mode's own palette). */
@Composable
private fun AppearanceTile(mode: UiAppearanceMode, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val current = LocalBiliPalette.current
    val systemDark = isBiliSystemInDarkTheme()
    val preview = BiliSpatialPalettes.of(mode, systemDark)
    val shape = RoundedCornerShape(BiliTokens.CardRadius + 4.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (selected) current.selectFill else current.controlFill)
            .then(if (selected) Modifier.border(1.5.dp, current.primaryInk.copy(alpha = .55f), shape) else Modifier)
            .semantics { this.selected = selected }
            .biliClickable(radius = BiliTokens.CardRadius + 4.dp, cue = BiliCue.Select, role = Role.RadioButton, onClick = onClick)
            .padding(12.dp),
    ) {
        // Fake passthrough room behind the glass so the tint reads honestly.
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 7f)
                .clip(RoundedCornerShape(12.dp))
                .background(Brush.linearGradient(BiliGradients.PreviewRoom)),
        ) {
            Row(
                Modifier
                    .fillMaxSize()
                    .padding(8.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(preview.windowTint)
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.width(14.dp).fillMaxHeight().clip(RoundedCornerShape(5.dp)).background(preview.railGlass))
                repeat(3) {
                    Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(5.dp)).background(preview.cardSurface).padding(4.dp)) {
                        Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(3.dp)).background(Brush.linearGradient(BiliGradients.PreviewCover)))
                        Spacer(Modifier.height(3.dp))
                        Box(Modifier.fillMaxWidth(0.85f).height(3.dp).background(preview.primaryInk))
                        Spacer(Modifier.height(2.dp))
                        Box(Modifier.fillMaxWidth(0.5f).height(3.dp).background(preview.tertiaryInk))
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = mode.label,
                style = BiliType.body().copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold),
                color = if (selected) current.primaryInk else current.secondaryInk,
                modifier = Modifier.weight(1f),
            )
            if (selected) BiliIcon(R.drawable.ic_bili_check, tint = current.pink, size = 20.dp)
        }
    }
}

internal fun formatBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L).toDouble()
    return when {
        safe < 1024 -> "${safe.toLong()} B"
        safe < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", safe / 1024)
        safe < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", safe / (1024 * 1024))
        else -> String.format(Locale.US, "%.2f GB", safe / (1024L * 1024 * 1024))
    }
}
