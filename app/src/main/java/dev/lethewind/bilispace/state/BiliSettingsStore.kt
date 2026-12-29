package dev.lethewind.bilispace.state

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dev.lethewind.bilispace.cinema.cinemaScaleRange
import dev.lethewind.bilispace.model.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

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
        val saved = json.parseToJsonElement(read() ?: "{}").jsonObject
        val settings = json.decodeFromJsonElement<AppSettings>(saved).normalized()
        // Before 1.2 every save wrote out the old "follow system" default, so it was rarely a choice.
        // Move it to the smoked glass default once. Light, and anything saved from now on, is kept.
        if (LOOK !in saved && settings.appearanceMode == AppearanceMode.SYSTEM) {
            settings.copy(appearanceMode = AppearanceMode.DARK)
        } else settings
    }.getOrDefault(AppSettings())

    fun save(settings: AppSettings): AppSettings = settings.normalized().also {
        write(JsonObject(json.encodeToJsonElement(it).jsonObject + (LOOK to JsonPrimitive(2))).toString())
    }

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
                maxOnScreen = screenLimit,
            )
        },
    )
}

private const val LOOK = "look"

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
