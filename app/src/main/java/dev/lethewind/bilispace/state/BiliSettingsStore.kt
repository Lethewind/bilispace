package dev.lethewind.bilispace.state

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dev.lethewind.bilispace.cinema.cinemaScaleRange
import dev.lethewind.bilispace.model.*
import kotlinx.serialization.json.Json

internal class BiliSettingsStore(
    private val read: () -> String?,
    private val write: (String) -> Unit,
) {
    constructor(context: Context) : this(context.getSharedPreferences("bilispace", Context.MODE_PRIVATE))
    private constructor(prefs: SharedPreferences) : this(
        { prefs.getString("settings", null) },
        { value -> prefs.edit { putString("settings", value) } },
    )

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }

    fun load(): AppSettings = runCatching {
        json.decodeFromString<AppSettings>(read() ?: "{}").normalized()
    }.getOrDefault(AppSettings())

    fun save(settings: AppSettings): AppSettings = settings.normalized().also { write(json.encodeToString(it)) }

    private fun AppSettings.normalized() = copy(
        cinemaScreenScale = if (cinemaScreenScale.isFinite()) cinemaScreenScale.coerceIn(cinemaScaleRange) else 1f,
        skipIntroSec = skipIntroSec.coerceIn(0, 300),
        skipOutroSec = skipOutroSec.coerceIn(0, 300),
        gridColumns = gridColumns.takeIf { it in 3..5 } ?: 4,
        defaultQualityQn = defaultQualityQn.takeIf { it in 1..127 } ?: 80,
        defaultSpeed = defaultSpeed.takeIf { it in 0.25f..4f } ?: 1f,
        danmakuSettings = with(danmakuSettings) {
            copy(
                opacity = opacity.takeIf { it in 0f..1f } ?: 0.85f,
                fontScale = fontScale.takeIf { it in 0.5f..2f } ?: 1f,
                speedMultiplier = speedMultiplier.takeIf { it in 0.25f..4f } ?: 1f,
                displayAreaFraction = displayAreaFraction.takeIf { it in 0.1f..1f } ?: 0.5f,
                maxOnScreen = maxOnScreen.coerceIn(1, 200),
            )
        },
    )
}

internal fun AppSettings.streamPreferencesDiffer(other: AppSettings) =
    preferHevc != other.preferHevc || preferHiResAudio != other.preferHiResAudio

internal fun AppSettings.newPlayer() = PlayerUiState(
    isOpen = true, loading = true, inMainWindow = !detachedPlayerWindow,
    playbackLoopMode = playbackLoopMode,
    videoAspectMode = videoAspectMode,
    selectedQn = defaultQualityQn, playbackSpeed = defaultSpeed,
    danmakuSettings = danmakuSettings, subtitlesEnabled = subtitlesEnabled,
    sponsorBlockEnabled = sponsorBlockEnabled,
    cinemaEnvironment = cinemaEnvironment, cinemaScreenScale = cinemaScreenScale,
)
