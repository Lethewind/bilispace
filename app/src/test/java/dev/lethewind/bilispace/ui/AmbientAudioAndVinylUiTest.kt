package dev.lethewind.bilispace.ui

import android.app.Application
import android.content.ClipboardManager
import android.content.ContextWrapper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import dev.lethewind.bilispace.model.BiliSpaceActions
import dev.lethewind.bilispace.model.CompanionTab
import dev.lethewind.bilispace.model.FavoriteFolder
import dev.lethewind.bilispace.model.LibrarySubTab
import dev.lethewind.bilispace.model.MainNavTab
import dev.lethewind.bilispace.model.NoteSubmission
import dev.lethewind.bilispace.model.SleepTimerOption
import dev.lethewind.bilispace.model.SubtitleCue
import dev.lethewind.bilispace.model.UserProfile
import dev.lethewind.bilispace.model.VideoCard
import dev.lethewind.bilispace.model.VideoNote
import dev.lethewind.bilispace.model.VideoPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "zh-rCN-w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AmbientAudioAndVinylUiTest : VisualWindowTest() {

    private fun audioPlayer(verify: (List<Long>) -> Unit) {
        val seeks = mutableListOf<Long>()
        data.player = data.player.copy(audioOnlyMode = true, positionMs = 47_000L, durationMs = 600_000L)
        val actions = object : BiliSpaceActions by data {
            override fun seekTo(positionMs: Long) {
                seeks += positionMs
                data.player = data.player.copy(positionMs = positionMs)
            }
        }
        window({
            PlayerCinemaWindow(data.player, actions, videoSurface = { Box(it) }, v2 = data.cinema)
        }) { verify(seeks) }
    }

    // The 12 dp thumb inset is in pixels on this mdpi fixture.
    private fun Rect.at(fraction: Float) = Offset(left + 12f + (width - 24f) * fraction, center.y)

    @Test fun audioTrackTapAndAccessibilityStepSeekOnceEach() = audioPlayer { seeks ->
        text("00:47")
        tap(icon("播放进度条").boundsInRoot.at(.25f))
        assertEquals(listOf(150_000L), seeks)
        text("02:30")
        val track = icon("播放进度条").config
        val progress = track[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0f..1f, progress.range)
        assertEquals(.25f, progress.current, .001f)
        val adjust = track[SemanticsActions.SetProgress].action!!
        assertFalse(adjust(Float.NaN))
        assertTrue(adjust(.5f))
        assertEquals(listOf(150_000L, 300_000L), seeks)
        data.player = data.player.copy(canSeek = false)
        settle()
        assertFalse(icon("播放进度条").config.contains(SemanticsActions.SetProgress))
        tap(icon("播放进度条").boundsInRoot.at(.75f))
        assertEquals(2, seeks.size)
    }

    @Test fun audioTrackPreviewsDuringDragAndCommitsOnlyOnRelease() = audioPlayer { seeks ->
        val track = icon("播放进度条").boundsInRoot
        val start = SystemClock.uptimeMillis()
        touch(start, MotionEvent.ACTION_DOWN, track.at(47f / 600f))
        touch(start, MotionEvent.ACTION_MOVE, track.at(.15f))
        touch(start, MotionEvent.ACTION_MOVE, track.at(.25f))
        data.player = data.player.copy(positionMs = 48_000L)
        settle(64)
        text("02:30")
        assertEquals(.25f, icon("播放进度条").config[SemanticsProperties.ProgressBarRangeInfo].current, .001f)
        assertTrue(seeks.isEmpty())
        touch(start, MotionEvent.ACTION_UP, track.at(.25f))
        assertEquals(listOf(150_000L), seeks)

        val cancel = SystemClock.uptimeMillis()
        touch(cancel, MotionEvent.ACTION_DOWN, track.at(.25f))
        touch(cancel, MotionEvent.ACTION_MOVE, track.at(.5f))
        touch(cancel, MotionEvent.ACTION_CANCEL, track.at(.5f))
        assertTrue(texts("05:00").isEmpty())
        assertEquals(listOf(150_000L), seeks)
    }

    @Test
    fun resolveAmbientSubtitlesReturnsCurrentAndNextCue() {
        val cues = listOf(
            SubtitleCue(fromMs = 1_000L, toMs = 4_000L, content = "第一句字幕"),
            SubtitleCue(fromMs = 5_000L, toMs = 9_000L, content = "第二句字幕"),
            SubtitleCue(fromMs = 10_000L, toMs = 14_000L, content = "第三句字幕"),
        )
        assertEquals(AmbientSubtitlePair("", "第一句字幕"), resolveAmbientSubtitles(cues, 500L))
        assertEquals(AmbientSubtitlePair("第一句字幕", "第二句字幕"), resolveAmbientSubtitles(cues, 2_500L))
        assertEquals(AmbientSubtitlePair("", "第二句字幕"), resolveAmbientSubtitles(cues, 4_500L))
        assertEquals(AmbientSubtitlePair("第三句字幕", ""), resolveAmbientSubtitles(cues, 12_000L))
        assertEquals(AmbientSubtitlePair("兜底字幕", ""), resolveAmbientSubtitles(emptyList(), 2_000L, "兜底字幕"))
    }

    @Test
    fun vinylShelfSelectionAndResponsiveColumnsWorkCleanly() {
        val a = VideoCard("BV1", title = "A", coverUrl = "", authorName = "UP1")
        val b = VideoCard("BV2", title = "B", coverUrl = "", authorName = "UP2")
        assertEquals(a, resolveSelectedVinyl(listOf(a, b), null))
        assertEquals(b, resolveSelectedVinyl(listOf(a, b), "BV2"))
        assertEquals(a, resolveSelectedVinyl(listOf(a, b), "BV_MISSING"))
        assertNull(resolveSelectedVinyl(emptyList(), "BV1"))

        assertEquals(4, vinylShelfColumns(1200f))
        assertEquals(3, vinylShelfColumns(840f))
        assertEquals(2, vinylShelfColumns(560f))
    }

    @Test
    fun audioModeToggleViaShortcutAndButtonKeepsVideoSurfaceMountedWithoutDisposal() {
        var surfaceMounts = 0
        var surfaceDisposals = 0
        val events = mutableListOf<String>()
        val cues = listOf(
            SubtitleCue(170_000L, 190_000L, "今夜听一段温柔的播客"),
            SubtitleCue(191_000L, 210_000L, "下一句马上到来"),
        )
        data.player = data.player.copy(
            isPlaying = true,
            positionMs = 180_000L,
            durationMs = 600_000L,
            subtitleAvailable = true,
            subtitlesEnabled = true,
            subtitleText = "今夜听一段温柔的播客",
            subtitleCues = cues,
            audioOnlyMode = false,
        )
        val actions = object : BiliSpaceActions by data {
            override fun toggleAudioOnlyMode() {
                data.player = data.player.copy(audioOnlyMode = !data.player.audioOnlyMode)
                events += "audio:${data.player.audioOnlyMode}"
            }
            override fun setAudioOnlyMode(enabled: Boolean) {
                data.player = data.player.copy(audioOnlyMode = enabled)
                events += "audio:$enabled"
            }
            override fun seekRelative(deltaMs: Long) { events += "seek:$deltaMs" }
            override fun setSleepTimer(option: SleepTimerOption) {
                data.player = data.player.copy(sleepTimerOption = option, sleepTimerRemainingSec = option.minutes * 60)
                events += "timer:${option.name}"
            }
            override fun captureSubtitleNote(remark: String, positionMsOverride: Long?, subtitleOverride: String?) {
                events += "note"
            }
        }
        window({
            PlayerCinemaWindow(
                state = data.player,
                actions = actions,
                videoSurface = { mod ->
                    DisposableEffect(Unit) {
                        surfaceMounts++
                        onDispose { surfaceDisposals++ }
                    }
                    Box(mod)
                },
                v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED),
            )
        }) {
            assertEquals(1, surfaceMounts)
            assertEquals(0, surfaceDisposals)

            // Press shortcut 'A' to enter audio-only mode.
            val host = view.context as ComponentActivity
            host.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A))
            host.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A))
            settle(120)
            assertTrue(data.player.audioOnlyMode)
            assertEquals("Video surface must stay mounted when entering audio mode", 1, surfaceMounts)
            assertEquals("Video surface must NOT be disposed when entering audio mode", 0, surfaceDisposals)

            // Verify eye-care vinyl stage controls and subtitles are rendered.
            text("躺平听播")
            text("今夜听一段温柔的播客")
            text("下一句：下一句马上到来")
            tap("15 分钟")
            text("剩余 15:00")
            tap("快退 15s")
            tap("快进 15s")
            tap("记一句笔记")
            assertTrue(events.containsAll(listOf("timer:MIN_15", "seek:-15000", "seek:15000", "note")))

            // Tap "恢复看画面" to return seamlessly to video mode.
            tap("恢复看画面")
            settle(120)
            assertFalse(data.player.audioOnlyMode)
            assertEquals("Returning to video must reuse existing surface", 1, surfaceMounts)
            assertEquals("Returning to video must never dispose surface", 0, surfaceDisposals)
        }
    }

    @Test
    fun subtitleNotesPanelSupportsCaptureJumpDeleteAndMarkdownClipboardExport() {
        val events = mutableListOf<String>()
        val cues = listOf(
            SubtitleCue(10_000L, 20_000L, "开篇核心观点"),
            SubtitleCue(25_000L, 40_000L, "第二段实操步骤"),
        )
        data.player = data.player.copy(
            companionOpen = true,
            companionTab = CompanionTab.NOTES,
            positionMs = 12_000L,
            subtitleCues = cues,
            videoNotes = listOf(
                VideoNote(
                    id = "n1",
                    bvid = data.player.detail!!.bvid,
                    cid = 23L,
                    videoTitle = data.player.detail!!.title,
                    positionMs = 10_000L,
                    subtitleExcerpt = "开篇核心观点",
                    remark = "值得反复看",
                    createdAtMs = 1L,
                ),
            ),
        )
        val actions = object : BiliSpaceActions by data {
            override fun submitNote(submission: NoteSubmission) =
                captureSubtitleNote(submission.text)
            override fun captureSubtitleNote(remark: String, positionMsOverride: Long?, subtitleOverride: String?) {
                events += "capture:$remark:${positionMsOverride ?: -1L}"
            }
            override fun jumpToTimestamp(positionMs: Long) {
                events += "jump:$positionMs"
            }
            override fun jumpToNote(note: VideoNote) = jumpToTimestamp(note.positionMs)
            override fun deleteVideoNote(noteId: String) {
                events += "delete:$noteId"
                data.player = data.player.copy(videoNotes = data.player.videoNotes.filterNot { it.id == noteId })
            }
        }
        window({
            BiliSpatialTheme(UiAppearanceMode.DARK) {
                Box(Modifier.size(460.dp, 760.dp)) {
                    CompanionPanel(data.player, actions, data.callbacks)
                }
            }
        }) {
            text("开篇核心观点")
            text("值得反复看")

            // Click note card -> jumps to 10_000ms.
            tap("开篇核心观点")
            assertEquals(listOf("jump:10000"), events)
            events.clear()

            // Export Markdown to Android clipboard.
            tap("导出 MD")
            text("已复制 MD")
            val clipboard = view.context.getSystemService(ClipboardManager::class.java)
            val clipText = clipboard?.primaryClip?.getItemAt(0)?.text?.toString()
            assertNotNull(clipText)
            assertTrue(clipText!!.contains("# ${data.player.detail!!.title}"))
            assertTrue(clipText.contains("**[00:10]** 开篇核心观点"))
            assertTrue(clipText.contains("> 值得反复看"))

            // Capture with remark.
            assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("新灵感")))
            settle()
            tap("记一句")
            assertEquals(listOf("capture:新灵感:-1"), events)
            events.clear()

            // Switch to subtitle timeline and quick-bookmark cue #2.
            tap("字幕时间轴 (2)")
            text("第二段实操步骤")

            // Switch back and delete note.
            tap("我的笔记 (1)")
            tap(icon("删除笔记").boundsInRoot.center)
            assertEquals(listOf("delete:n1"), events)
            text("还没有时间轴笔记")
        }
    }

    @Test
    fun favoritesVinylShelfSwitchesModesSelectsRecordAndDispatchesWatchOrAudioOnly() {
        val events = mutableListOf<String>()
        val favA = data.cards[0].copy(bvid = "BV1vinylA", title = "黑胶唱片一：深夜电台")
        val favB = data.cards[1].copy(bvid = "BV1vinylB", title = "黑胶唱片二：爵士现场")
        data.browse = data.browse.copy(
            user = UserProfile(42L, "收藏家", "", level = 6),
            activeTab = MainNavTab.LIBRARY,
            librarySubTab = LibrarySubTab.FAVORITES,
            favFolders = listOf(FavoriteFolder(101L, "默认收藏夹", 2)),
            selectedFavFolderId = 101L,
            favItems = listOf(favA, favB),
        )
        val actions = object : BiliSpaceActions by browseActions {
            override fun openVideo(card: VideoCard) { events += "watch:${card.bvid}" }
            override fun openVideoAudioOnly(card: VideoCard) { events += "audio:${card.bvid}" }
        }
        window({
            MainBrowseWindow(
                state = data.browse,
                actions = actions,
                modifier = Modifier.fillMaxSize(),
                v2 = data.extra,
                v2Callbacks = data.callbacks,
            )
        }) {
            // Starts in Grid mode; toggle to Vinyl Shelf mode.
            tap("黑胶架")
            settle(200)
            text("直接观看")
            text("躺平听播")

            // Select the second vinyl record and trigger both actions.
            tap("黑胶唱片二：爵士现场")
            settle(200)
            tap("直接观看")
            tap("躺平听播")
            assertEquals(listOf("watch:BV1vinylB", "audio:BV1vinylB"), events)

            // Switch back to Grid view cleanly.
            tap("网格")
            settle(150)
            assertTrue(texts("躺平听播").isEmpty())
        }
    }

    @Test
    fun ambientAudioModeShowsUpNextCountdownAndSupportsOneTapCancel() {
        var cancelled = 0
        var playedNow = 0
        val nextCard = data.cards[1].copy(title = "下一条深夜电台")
        data.player = data.player.copy(
            isPlaying = false,
            audioOnlyMode = true,
            upNextVideo = nextCard,
            upNextCountdownSec = 4,
        )
        val actions = object : BiliSpaceActions by data {
            override fun cancelUpNext() {
                cancelled++
                data.player = data.player.copy(upNextVideo = null, upNextCountdownSec = null)
            }
            override fun playUpNextNow() { playedNow++ }
        }
        window({
            PlayerCinemaWindow(
                state = data.player,
                actions = actions,
                videoSurface = { Box(it) },
                v2 = data.cinema.copy(hostMode = UiPlayerHostMode.EMBEDDED),
            )
        }) {
            text("4 秒后即将播放")
            text("下一条深夜电台")
            tap("取消")
            assertEquals(1, cancelled)
            assertEquals(0, playedNow)
            assertTrue(texts("4 秒后即将播放").isEmpty())
        }
    }

    @Test fun audioNotesWaitForDetailAndSubtitleErrorsOfferRetryInsteadOfEmptyCues() {
        val ready = data.player.copy(audioOnlyMode = true, subtitleCues = null, subtitleText = "")
        data.player = ready.copy(detail = null)
        var retries = 0
        val actions = object : BiliSpaceActions by data {
            override fun requestSubtitleCues() {
                retries++
                data.player = ready.copy(subtitleCues = emptyList())
            }
        }
        window({
            AmbientAudioStage(data.player, actions, embedded = true, onOpenSpeed = {}, onInteraction = {})
        }) {
            text("等待视频信息")
            assertTrue(texts("记一句笔记").isEmpty())
            data.player = ready
            settle()
            text("正在加载字幕…")
            text("记一句笔记")
            data.player = ready.copy(subtitleLoadFailed = true)
            settle()
            tap("字幕加载失败，点击重试")
            assertEquals(1, retries)
            text("暂无字幕 · 可随时点「记一句笔记」标记当前时刻")
        }
    }

    @Test fun missingOrDeniedClipboardIsNotReportedAsACopy() {
        val base = org.robolectric.RuntimeEnvironment.getApplication()
        val missing = object : ContextWrapper(base) {
            override fun getSystemService(name: String): Any? = null
        }
        val denied = object : ContextWrapper(base) {
            override fun getSystemService(name: String): Any? = throw SecurityException()
        }
        assertFalse(copyToClipboard(missing, "笔记", "导出"))
        assertFalse(copyToClipboard(denied, "接力", "分享"))
    }

    @Test fun onlyMatchingNoteAcknowledgementCanEraseAnUneditedDraft() {
        val requests = mutableListOf<NoteSubmission>()
        val actions = object : BiliSpaceActions by data {
            override fun submitNote(submission: NoteSubmission) {
                requests += submission
            }
        }
        data.player = data.player.copy(companionOpen = true, companionTab = CompanionTab.NOTES, subtitleCues = emptyList())
        window({
            BiliSpatialTheme(UiAppearanceMode.DARK) {
                Box(Modifier.size(460.dp, 760.dp)) { CompanionPanel(data.player, actions, data.callbacks) }
            }
        }) {
            fun typeDraft(value: String) {
                assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString(value)))
                settle()
            }
            fun draft() = field().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
            typeDraft("第一条")
            tap("记一句")
            typeDraft("后写的草稿")
            data.player = data.player.copy(savedSubmission = requests.single(), notesSaved = 1)
            settle()
            assertEquals("后写的草稿", draft())
            tap("记一句")
            data.player = data.player.copy(noteSaveError = "保存失败")
            settle()
            // A timeline capture has its own delivery and no typed submission.
            data.player = data.player.copy(notesSaved = 2, noteSaveError = null)
            settle()
            assertEquals("后写的草稿", draft())
            tap("记一句")
            data.player = data.player.copy(savedSubmission = requests[1], notesSaved = 3)
            settle()
            assertEquals("后写的草稿", draft())
            data.player = data.player.copy(savedSubmission = requests.last(), notesSaved = 4)
            settle()
            assertEquals("", draft())
        }
    }

    @Test
    fun multiPartNotesDisplayPartBadgesJumpWithNoteAndPreserveDraftOnSaveFailure() {
        val jumpedNotes = mutableListOf<VideoNote>()
        val parts = listOf(
            VideoPart(cid = 23L, page = 1, title = "基础篇", durationSec = 300),
            VideoPart(cid = 24L, page = 2, title = "进阶篇", durationSec = 400),
        )
        val detail = data.player.detail!!.copy(parts = parts)
        val noteP1 = VideoNote("p1", detail.bvid, cid = 23L, videoTitle = detail.title, positionMs = 15_000L, subtitleExcerpt = "第一P字幕", createdAtMs = 1L)
        val noteP2 = VideoNote("p2", detail.bvid, cid = 24L, videoTitle = detail.title, positionMs = 42_000L, subtitleExcerpt = "第二P字幕", createdAtMs = 2L)
        var failNextSave = true
        data.player = data.player.copy(
            detail = detail,
            currentPartIndex = 0,
            companionOpen = true,
            companionTab = CompanionTab.NOTES,
            subtitleCues = emptyList(),
            videoNotes = listOf(noteP1, noteP2),
        )
        val actions = object : BiliSpaceActions by data {
            override fun jumpToNote(note: VideoNote) { jumpedNotes += note }
            override fun submitNote(submission: NoteSubmission) {
                if (failNextSave) {
                    data.player = data.player.copy(noteSaveError = "笔记保存失败，请检查存储空间后重试")
                } else {
                    data.player = data.player.copy(notesSaved = data.player.notesSaved + 1, noteSaveError = null, savedSubmission = submission)
                }
            }
        }
        window({
            BiliSpatialTheme(UiAppearanceMode.DARK) {
                Box(Modifier.size(460.dp, 760.dp)) {
                    CompanionPanel(data.player, actions, data.callbacks)
                }
            }
        }) {
            // Multi-part badges and cross-part jump hint are rendered.
            text("P1 基础篇")
            text("P2 进阶篇")
            text("切至 P2")

            // Clicking P2 note calls jumpToNote with full VideoNote (including cid=24).
            tap("第二P字幕")
            assertEquals(listOf(noteP2), jumpedNotes)

            // Markdown export includes multi-part tags.
            tap("导出 MD")
            val clipboard = view.context.getSystemService(ClipboardManager::class.java)
            val clipText = clipboard?.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
            assertTrue(clipText.contains("**[P1 基础篇 · 00:15]**"))
            assertTrue(clipText.contains("**[P2 进阶篇 · 00:42]**"))

            // Failed save preserves user's remark draft and shows explicit error banner.
            assertTrue(field().config[SemanticsActions.SetText].action!!(AnnotatedString("保留这份备注")))
            settle()
            tap("记一句")
            text("笔记保存失败，请检查存储空间后重试")
            assertEquals(
                "保留这份备注",
                field().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text,
            )

            // Subsequent successful save clears the draft and error banner.
            failNextSave = false
            tap("记一句")
            assertTrue(texts("笔记保存失败，请检查存储空间后重试").isEmpty())
            assertEquals(
                "",
                field().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text,
            )
        }
    }
}
