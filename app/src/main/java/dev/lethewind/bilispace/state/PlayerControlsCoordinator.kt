package dev.lethewind.bilispace.state

import android.os.SystemClock
import dev.lethewind.bilispace.model.CompanionTab
import dev.lethewind.bilispace.model.MainBrowseUiState
import dev.lethewind.bilispace.model.PlayerUiState
import dev.lethewind.bilispace.player.BiliMediaPlayerController
import dev.lethewind.bilispace.ui.formatPlaybackTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Coordinates runtime player transport controls: speed, mute, mirror, A-B loop,
 * seek/timestamp/chapter jumps, sponsor skip, dimming, and companion panel toggles.
 */
internal class PlayerControlsCoordinator(
    private val state: MutableStateFlow<MainBrowseUiState>,
    private val playbackPositionMs: StateFlow<Long>,
    private val playback: PlaybackUpdates,
    private val visibility: PlaybackVisibility,
    private val continuity: PlaybackContinuity,
    private val media: () -> BiliMediaPlayerController?,
    private val notifyUser: (String) -> Unit,
    private val selectPart: (Int) -> Unit,
) {
    private var lastAbSeekMs: Long? = null

    private val current get() = state.value.player
    private fun player(change: PlayerUiState.() -> PlayerUiState) {
        state.update { it.copy(player = it.player.change()) }
    }

    fun resetPart() {
        lastAbSeekMs = null
    }

    fun setPlaybackSpeed(speed: Float) {
        if (!speed.isFinite()) return
        val value = speed.coerceIn(0.25f, 4f)
        media()?.setSpeed(value)
        player { copy(playbackSpeed = value) }
    }

    fun setTemporarySpeed(speed: Float?) {
        if (current.isOpen) media()?.setTemporarySpeed(speed, current.playbackSpeed)
    }

    fun toggleMute() {
        if (!current.isOpen) return
        val next = !current.isMuted
        media()?.setMuted(next)
        player { copy(isMuted = next).withToast(if (next) "已静音" else "已取消静音") }
    }

    fun toggleMirror() {
        if (!current.isOpen) return
        player { copy(isMirrored = !isMirrored).withToast(if (isMirrored) "已关闭画面镜像" else "已开启画面镜像") }
    }

    fun setAbLoopPoint() {
        val snapshot = current
        if (snapshot.abLoopEndMs != null) return clearAbLoop()
        if (!snapshot.isOpen || !snapshot.canSetLoop || media() == null) return
        val a = snapshot.abLoopStartMs
        val pos = playbackPositionMs.value.coerceIn(0L, snapshot.durationMs)
        if (a == null) {
            player { copy(abLoopStartMs = pos, abLoopEndMs = null).withToast("已设 A 点 ${formatPlaybackTime(pos)}，再次点击设 B 点") }
            return
        }
        val start = minOf(a, pos)
        val end = maxOf(a, pos)
        if (end - start < 1_000L) return notifyUser("A-B 区间需至少 1 秒")
        continuity.cancelUpNext()
        player { copy(abLoopStartMs = start, abLoopEndMs = end).withToast("已开启 A-B 复读") }
        if (pos >= end) {
            lastAbSeekMs = SystemClock.elapsedRealtime()
            media()?.seekTo(start)
        }
    }

    fun clearAbLoop() {
        if (current.abLoopStartMs == null) return
        lastAbSeekMs = null
        player { copy(abLoopStartMs = null, abLoopEndMs = null).withToast("已关闭 A-B 复读") }
    }

    // Keep the 60 ms clock out of MainBrowseUiState. A seek may publish another sample inline.
    fun loopAtBoundary(positionMs: Long): Boolean {
        val start = current.abLoopStartMs ?: return false
        val end = current.abLoopEndMs ?: return false
        if (positionMs < end) return false
        val now = SystemClock.elapsedRealtime()
        val last = lastAbSeekMs
        if (last != null && now - last < 300L) return false
        lastAbSeekMs = now
        media()?.seekTo(start)
        return true
    }

    fun onPlaybackEnded() {
        if (visibility.background) return
        val start = current.abLoopStartMs
        if (start != null && current.abLoopEndMs != null) {
            lastAbSeekMs = SystemClock.elapsedRealtime()
            media()?.seekTo(start)
            media()?.resume()
        } else {
            continuity.onEnded(selectPart)
        }
    }

    fun togglePlayPause() {
        continuity.cancelUpNext()
        if (visibility.background) return
        if (current.error != null && current.streamInfo != null) player { copy(error = null) }
        media()?.toggle()
    }

    private inline fun seek(move: BiliMediaPlayerController.() -> Unit) {
        val engine = media() ?: return
        if (!current.canSeek || current.durationMs <= 0 || current.awaitingAccountPlay) return notifyUser("当前视频暂时无法定位")
        continuity.onManualSeek()
        engine.move()
        playback.publish(engine.playback.value, force = true)
    }

    fun jumpToTimestamp(positionMs: Long) {
        if (!current.seekable || media() == null) return notifyUser("当前视频暂时无法定位")
        val clamped = positionMs.coerceIn(0L, current.durationMs)
        seekTo(clamped)
        notifyUser("已空降至 ${formatPlaybackTime(clamped)}")
    }

    fun jumpChapter(delta: Int) {
        val snapshot = current
        if (!snapshot.isOpen || !snapshot.seekable || media() == null || snapshot.chapters.isEmpty() || delta == 0) return
        val chapters = snapshot.chapters.sortedBy { it.fromSec }
        val posMs = playbackPositionMs.value
        val rawIndex = chapters.indexOfLast { it.fromSec * 1_000L <= posMs }
        val chapter = chapters.getOrNull(rawIndex)
        val (target, label) = when {
            delta > 0 && rawIndex == chapters.lastIndex -> return notifyUser("已是最后一章")
            // Before the first chapter rawIndex is -1, so the next chapter is at index 0.
            delta > 0 -> chapters[rawIndex + 1] to "下一章"
            chapter != null && posMs - chapter.fromSec * 1_000L > 3_000L -> chapter to "回到本章"
            rawIndex > 0 -> chapters[rawIndex - 1] to "上一章"
            else -> {
                seekTo(0L)
                return notifyUser("已是第一章")
            }
        }
        seekTo(target.fromSec * 1_000L)
        notifyUser("$label：${target.title}")
    }

    fun seekTo(positionMs: Long) = seek { seekTo(positionMs) }
    fun seekRelative(deltaMs: Long) = seek { seekRelative(deltaMs) }

    fun skipSponsorSegment() {
        val segment = playback.segmentAt(playbackPositionMs.value, current.durationMs)
        if (segment == null) notifyUser("当前片段已结束") else seekTo(segment.toMs)
    }

    fun toggleTheaterDimming() = player { copy(theaterDimming = !theaterDimming) }

    fun closeCompanion() = player { if (companionOpen) copy(companionOpen = false) else this }

    fun toggleCompanion(tab: CompanionTab?) = player {
        copy(
            companionOpen = !companionOpen || tab != null && tab != companionTab,
            companionTab = tab ?: companionTab,
        )
    }
}
