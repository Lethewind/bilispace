@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.lethewind.bilispace.player

import androidx.media3.common.Format
import dev.lethewind.bilispace.model.DashStream
import dev.lethewind.bilispace.model.PlaybackStats
import java.util.Locale

private fun String.codecName(): String {
    val name = trim().lowercase().substringAfter('/').removePrefix("x-vnd.on2.").substringBefore('.')
    return when (name) {
        "av01", "av1" -> "AV1"
        "hev1", "hvc1", "hevc", "h265" -> "HEVC"
        "avc1", "avc3", "avc", "h264" -> "H.264"
        "vp09" -> "VP9"
        "vp08" -> "VP8"
        "flac" -> "Hi-Res FLAC"
        "ec-3", "ac-3", "eac3", "ac3", "eac3-joc" -> "Dolby"
        "mp4a", "aac", "mp4a-latm" -> "AAC"
        else -> name.uppercase()
    }
}

private fun Format?.codec(): String =
    (this?.codecs?.takeIf { it.isNotBlank() } ?: this?.sampleMimeType.orEmpty()).codecName()

private fun String.frameRateValue(): Double? {
    val numerator = substringBefore('/').toDoubleOrNull() ?: return null
    val denominator = substringAfter('/', "1").toDoubleOrNull() ?: return null
    return (numerator / denominator).takeIf { it.isFinite() && it > 0 }
}

// A missing video track denotes the progressive MP4 fallback, even after DASH retries.
internal fun playbackFormats(
    videoFormat: Format?, audioFormat: Format?, video: DashStream?, audio: DashStream?,
): PlaybackStats {
    val resolution = when {
        videoFormat != null && videoFormat.width > 0 && videoFormat.height > 0 ->
            "${videoFormat.width}×${videoFormat.height}"
        video != null && video.width > 0 && video.height > 0 -> "${video.width}×${video.height}"
        else -> ""
    }
    val rate = videoFormat?.frameRate?.takeIf { it.isFinite() && it > 0 }?.toDouble()
        ?: video?.frameRate?.frameRateValue()
    val bitrate = videoFormat?.bitrate?.takeIf { it > 0 }?.toLong() ?: video?.bandwidth ?: 0L
    return PlaybackStats(
        resolution = resolution,
        fps = rate?.let { String.format(Locale.US, "%.2f", it).trimEnd('0').trimEnd('.') + "fps" }.orEmpty(),
        videoCodec = videoFormat.codec().ifBlank { video?.codecs.orEmpty().codecName() }.ifBlank {
            when (video?.codecId) {
                7 -> "H.264"
                12 -> "HEVC"
                13 -> "AV1"
                else -> ""
            }
        },
        videoBitrateMbps = if (bitrate > 0) String.format(Locale.US, "%.1f Mbps", bitrate / 1_000_000.0) else "",
        audioCodec = audioFormat.codec().ifBlank {
            when (audio?.id) {
                30251 -> "Hi-Res FLAC"
                30250 -> "Dolby"
                else -> audio?.codecs.orEmpty().codecName()
            }
        },
        streamType = if (video == null) "MP4" else "DASH",
    )
}
