package dev.lethewind.bilispace.api

import dev.lethewind.bilispace.model.DashStream
import dev.lethewind.bilispace.model.PlayStreamInfo

internal enum class VideoCodec { HEVC, AVC, OTHER, AV1 }

// Some responses omit codecid. All CDNs of a representation share its initialization data.
internal val DashStream.videoCodec: VideoCodec
    get() = when (codecs.trim().substringBefore('.').lowercase()) {
        "avc1", "avc3", "avc" -> VideoCodec.AVC
        "hev1", "hvc1", "hevc", "dvhe", "dvh1" -> VideoCodec.HEVC
        "av01", "av1" -> VideoCodec.AV1
        else -> when (codecId) {
            7 -> VideoCodec.AVC
            12 -> VideoCodec.HEVC
            13 -> VideoCodec.AV1
            else -> VideoCodec.OTHER
        }
    }

object DashStreamSelector {
    data class Source(
        val video: String,
        val audio: String? = null,
        val usePlatformVideoParser: Boolean = false,
    )
    data class Selection(
        val video: DashStream?,
        val audio: DashStream?,
        val sources: List<Source>,
        val fallbackAudio: DashStream? = null,
    ) {
        internal val aacIndex = fallbackAudio?.let {
            val urls = it.urls() - audio?.urls().orEmpty().toSet()
            sources.indexOfFirst { source -> source.audio in urls }
        } ?: -1

        internal fun audioAt(index: Int): DashStream? = when {
            sources[index].audio == null -> null
            aacIndex >= 0 && index >= aacIndex -> fallbackAudio
            else -> audio
        }
    }

    private fun DashStream.urls() = (listOf(baseUrl) + backupUrls).filter(String::isNotBlank).distinct()

    private fun DashStream.isDolby() = codecs.startsWith("ec-3", true) || codecs.startsWith("ac-3", true)
    private fun DashStream.isFlac() = codecs.startsWith("flac", true)

    fun select(
        info: PlayStreamInfo,
        qn: Int = info.currentQn,
        preferHevc: Boolean = true,
        preferHiResAudio: Boolean = false,
        resuming: Boolean = false,
        x86Emulator: Boolean = false,
        platformParserAvailable: Boolean = true,
        avcFallback: (Int) -> Boolean = { false },
    ): Selection {
        val videos = info.videoStreams.filter { it.urls().isNotEmpty() }
        val quality = videos.filter { it.id <= qn }.maxOfOrNull { it.id } ?: videos.minOfOrNull { it.id }
        // Keep AVC first on ordinary qualities and HEVC on 4K/HDR/Dolby unless it failed.
        val candidates = videos.filter { it.id == quality }
        fun DashStream.isHigh51() = codecs.trim().equals("avc1.640033", ignoreCase = true)
        val affected = x86Emulator && (quality == 16 || quality == 32) && candidates.any { it.isHigh51() }
        // Remove the broken representation from *all* CDN and AAC retries, even
        // with a cached AVC preference. Keep it only if there is no other source.
        val progressive = info.fallbackMp4Url?.takeIf(String::isNotBlank)
        val safe = candidates.filterNot { affected && it.isHigh51() }
        val usable = if (safe.isEmpty() && progressive == null) candidates else safe
        val preferAvc = !preferHevc || (!affected && quality != null && avcFallback(quality))
        val avcFirst = preferAvc || (quality != null && quality < 120)
        val tracks = usable
            .sortedWith(compareBy<DashStream> {
                when (it.videoCodec) {
                    VideoCodec.AVC -> if (avcFirst) 0 else 1
                    VideoCodec.HEVC -> if (avcFirst) 1 else 0
                    VideoCodec.OTHER -> 3
                    VideoCodec.AV1 -> 4
                }
            }.thenByDescending { it.bandwidth })
        val availableAudio = info.audioStreams.filter { it.urls().isNotEmpty() }
        val aac = availableAudio.filter {
            it.codecs.startsWith("mp4a", true) || it.codecs.startsWith("aac", true)
        }.maxByOrNull { it.bandwidth }
        val preferred = if (preferHiResAudio) {
            availableAudio.filter { it.isFlac() }.maxByOrNull { it.bandwidth }
                ?: availableAudio.filter { it.isDolby() }.maxByOrNull { it.bandwidth }
                ?: aac
        } else {
            aac ?: availableAudio.filter { it.isDolby() || it.isFlac() }.maxByOrNull { it.bandwidth }
        }
        val audio = preferred ?: availableAudio.filter { it.codecs.isBlank() }.maxByOrNull { it.bandwidth }
        val fallback = aac?.takeUnless { it == audio }
        val sources = buildList {
            // Keep each codec's CDN retries together, with standard AAC before progressive MP4.
            fun addPairs(sounds: List<String?>) {
                for (track in tracks) {
                    val pictures = track.urls()
                    // Media3 can index an empty VPS layer list before the first HEVC frame.
                    val platformParser = platformParserAvailable && track.videoCodec == VideoCodec.HEVC
                    // Rotate both CDNs first, then try mixed pairs for a single failed track.
                    repeat(maxOf(pictures.size, sounds.size)) {
                        add(Source(pictures[it % pictures.size], sounds[it % sounds.size], platformParser))
                    }
                    for (picture in pictures) for (sound in sounds) add(Source(picture, sound, platformParser))
                }
            }
            addPairs(audio?.urls() ?: listOf(null))
            fallback?.let { addPairs(it.urls()) }
            progressive?.let { add(Source(it)) }
        }.distinct()
        return Selection(tracks.firstOrNull(), audio, sources, fallback)
    }
}
