@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import android.content.Context
import android.os.Build
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.MediaParserExtractorAdapter
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import dev.lethewind.bilispace.api.BiliCookieStore
import dev.lethewind.bilispace.api.DashStreamSelector
import dev.lethewind.bilispace.api.REFERER
import dev.lethewind.bilispace.api.USER_AGENT
import dev.lethewind.bilispace.api.VideoCodec
import dev.lethewind.bilispace.api.biliHttp
import dev.lethewind.bilispace.api.videoCodec
import dev.lethewind.bilispace.model.DashStream
import dev.lethewind.bilispace.model.PlayStreamInfo
import dev.lethewind.bilispace.state.diagnostic

// Shared by successive cinema windows of one app controller, never persisted with account data.
internal data class StreamKey(val bvid: String, val cid: Long, val quality: Int)

internal fun supportsPlatformVideoParser(sdkInt: Int = Build.VERSION.SDK_INT) = sdkInt >= Build.VERSION_CODES.R

internal class StreamFallbacks {
    private val keys = linkedSetOf<StreamKey>()
    operator fun contains(key: StreamKey) = key in keys

    fun forget(key: StreamKey) {
        keys.remove(key)
    }

    fun remember(key: StreamKey) {
        keys.remove(key)
        keys.add(key)
        if (keys.size > MAX_ENTRIES) keys.remove(keys.first())
    }

    private companion object {
        const val MAX_ENTRIES = 32
    }
}

internal typealias AvcFallbacks = StreamFallbacks

internal data class PlaybackSource(
    val urls: DashStreamSelector.Source,
    val videoTrack: DashStream?,
    val audioTrack: DashStream?,
    val fallbackAudio: Boolean,
    val parserFallback: Boolean = false,
) {
    fun withFallbackParser(): PlaybackSource {
        if (parserFallback || videoTrack?.videoCodec != VideoCodec.HEVC) return this
        return copy(urls = urls.copy(usePlatformVideoParser = !urls.usePlatformVideoParser), parserFallback = true)
    }
}

internal data class BuiltStreamPlan(
    val quality: Int,
    val streamKey: StreamKey?,
    val sources: List<PlaybackSource>,
    val primaryVideo: DashStream?,
    /** The next quality down in the same response, for a network or decoder that cannot keep up. */
    val lowerQuality: Int? = null,
)

/** Normalizes a primary CDN URL and its backup mirrors, preserving order while dropping blanks/duplicates. */
internal fun normalizeCandidateUrls(primary: String, backups: List<String> = emptyList()): List<String> {
    val seen = LinkedHashSet<String>()
    fun accept(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isNotEmpty()) seen.add(trimmed)
    }
    accept(primary)
    backups.forEach(::accept)
    return seen.toList()
}

/**
 * Selects DASH / MP4 playback candidates, binds immutable track metadata to each CDN mirror,
 * and assembles Media3 [MediaSource] instances.
 */
internal class StreamSourceBuilder(cookies: BiliCookieStore) {
    private val http = OkHttpDataSource.Factory(biliHttp(cookies))
        .setUserAgent(USER_AGENT)
        .setDefaultRequestProperties(mapOf("Referer" to REFERER))
    private val sourceFactory = ProgressiveMediaSource.Factory(http)

    // Media3 1.5.1 can index an empty VPS layer list in these HEVC initialization segments.
    private val platformVideoFactory by lazy {
        ProgressiveMediaSource.Factory(http, MediaParserExtractorAdapter.Factory())
    }

    fun buildPlan(
        info: PlayStreamInfo,
        qn: Int,
        startMs: Long,
        switching: Boolean,
        preferHevc: Boolean,
        preferHiResAudio: Boolean,
        x86Emulator: Boolean,
        avcFallbacks: AvcFallbacks,
    ): BuiltStreamPlan {
        fun key(quality: Int) = StreamKey(info.bvid, info.cid, quality)
        val sanitizedInfo = sanitizeStreamInfo(info)
        val selected = DashStreamSelector.select(
            info = sanitizedInfo,
            qn = qn,
            preferHevc = preferHevc,
            preferHiResAudio = preferHiResAudio,
            resuming = startMs > 0 || switching,
            x86Emulator = x86Emulator,
            platformParserAvailable = supportsPlatformVideoParser(),
            avcFallback = { key(it) in avcFallbacks },
        )
        val seenSources = LinkedHashSet<DashStreamSelector.Source>()
        val builtSources = buildList {
            selected.sources.forEachIndexed { index, rawSource ->
                val videoUrl = rawSource.video.trim()
                if (videoUrl.isEmpty()) return@forEachIndexed
                val audioUrl = rawSource.audio?.trim()?.takeIf { it.isNotEmpty() }
                val normalized = rawSource.copy(video = videoUrl, audio = audioUrl)
                if (!seenSources.add(normalized)) return@forEachIndexed
                val track = sanitizedInfo.videoStreams.firstOrNull { stream ->
                    stream.id == selected.video?.id &&
                        (videoUrl == stream.baseUrl || videoUrl in stream.backupUrls)
                }
                val audio = if (audioUrl != null) selected.audioAt(index) else null
                add(
                    PlaybackSource(
                        urls = normalized,
                        videoTrack = track,
                        audioTrack = audio,
                        fallbackAudio = audio != null && audio == selected.fallbackAudio,
                    ),
                )
            }
        }
        require(builtSources.isNotEmpty()) { "没有可播放的地址" }
        val resolvedQuality = selected.video?.id ?: sanitizedInfo.currentQn
        return BuiltStreamPlan(
            quality = resolvedQuality,
            streamKey = selected.video?.id?.let(::key),
            sources = builtSources,
            primaryVideo = selected.video,
            lowerQuality = selected.video?.let { video ->
                sanitizedInfo.videoStreams.filter { it.id < video.id }.maxOfOrNull { it.id }
            },
        )
    }

    fun createMediaSource(source: DashStreamSelector.Source): MediaSource {
        val platform = source.usePlatformVideoParser && supportsPlatformVideoParser()
        val videoFactory = if (platform) platformVideoFactory else sourceFactory
        diagnostic("video parser=${if (platform) "platform" else "media3"}")
        val video = videoFactory.createMediaSource(MediaItem.fromUri(source.video))
        val audio = source.audio?.let { sourceFactory.createMediaSource(MediaItem.fromUri(it)) } ?: return video
        return MergingMediaSource(true, true, video, audio)
    }

    private fun sanitizeStreamInfo(info: PlayStreamInfo): PlayStreamInfo {
        fun sanitizeStream(stream: DashStream): DashStream? {
            val urls = normalizeCandidateUrls(stream.baseUrl, stream.backupUrls)
            if (urls.isEmpty()) return null
            return stream.copy(baseUrl = urls.first(), backupUrls = urls.drop(1))
        }
        return info.copy(
            videoStreams = info.videoStreams.mapNotNull(::sanitizeStream),
            audioStreams = info.audioStreams.mapNotNull(::sanitizeStream),
            fallbackMp4Url = info.fallbackMp4Url?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}

internal val isX86EmulatorHost: Boolean by lazy {
    Build.SUPPORTED_ABIS.any { it.startsWith("x86", ignoreCase = true) }
}

internal fun playerFactory(context: Context, decoders: DecoderNames = DecoderNames()): (SpatialBinauralAudioProcessor) -> ExoPlayer = { processor ->
    val renderers = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ): AudioSink {
            val sink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(processor))
                .setAudioTrackProvider(GuardedAudioTrackProvider)
                .build()
            val spatial = SpatialAudioSink(sink, processor)
            return if (isX86EmulatorHost) EmulatorAudioSink(spatial) else spatial
        }
    }
    if (isX86EmulatorHost) {
        // Some x86 Android emulators advertise broken spoofed OMX.qcom stubs that stall or output green YUV.
        renderers.setEnableDecoderFallback(true)
            .setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                val list = MediaCodecSelector.DEFAULT.getDecoderInfos(
                    mimeType,
                    requiresSecureDecoder,
                    requiresTunnelingDecoder,
                )
                if (mimeType.startsWith("video/")) {
                    val safe = list.filterNot { it.name.startsWith("OMX.qcom.", ignoreCase = true) }
                    val c2First = safe.sortedBy { if (it.name.startsWith("c2.android.", ignoreCase = true)) 0 else 1 }
                    c2First.ifEmpty { list }
                } else {
                    list
                }
            }
    }
    val player = ExoPlayer.Builder(context, renderers).build()
    try {
        val attributes = AudioAttributes.Builder()
            .setSpatializationBehavior(C.SPATIALIZATION_BEHAVIOR_NEVER)
            .build()
        player.setAudioAttributes(attributes, true)
        player.setHandleAudioBecomingNoisy(true)
        decoders.track(player)
        player
    } catch (e: RuntimeException) {
        player.releaseSafely()
        throw e
    }
}

internal fun Player.releaseSafely() {
    runCatching { release() }.onFailure { diagnostic("decoder release", it) }
}

internal fun supportsSecondDecoder(videoMimeType: String?): Boolean {
    val mime = videoMimeType ?: return true
    return runCatching {
        MediaCodecUtil.getDecoderInfo(mime, false, false)?.maxSupportedInstances != 1
    }.getOrDefault(false)
}
