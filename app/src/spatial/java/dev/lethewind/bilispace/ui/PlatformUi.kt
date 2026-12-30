package dev.lethewind.bilispace.ui

import androidx.compose.ui.platform.LocalContext
import dev.lethewind.bilispace.BiliSpaceApp
import dev.lethewind.bilispace.BuildConfig
import dev.lethewind.bilispace.state.OwnWindowBackHandler
import androidx.annotation.DrawableRes
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.ColorScheme
import com.pico.spatial.ui.design.Icon
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.IconButtonDefaults
import com.pico.spatial.ui.design.LocalContentColor
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Switch
import com.pico.spatial.ui.design.SwitchDefaults
import com.pico.spatial.ui.design.defaultColorScheme
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.platform.HandController
import com.pico.spatial.ui.platform.HandControllerHapticType
import com.pico.spatial.ui.platform.LocalAudioEffectPlayer
import com.pico.spatial.ui.platform.LocalHandControllerHaptic
import com.pico.spatial.ui.platform.SpatialSoundEffect
import androidx.compose.ui.text.style.TextAlign
import com.pico.spatial.ui.design.windows.Subwindow
import com.pico.spatial.ui.design.windows.SubwindowPlacement
import com.pico.spatial.ui.platform.ViewPoint

internal val platformTypography @Composable get() = PicoTheme.typography

@Composable
internal fun CompanionWindow(onBack: (() -> Unit)?, content: @Composable () -> Unit) {
    Subwindow(
        followViewpoints = setOf(ViewPoint.Front, ViewPoint.Right),
        placement = SubwindowPlacement.Right,
        focusable = onBack != null,
    ) {
        if (onBack != null) OwnWindowBackHandler(onBack)
        content()
    }
}

@Composable
internal fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = LocalBiliPalette.current.primaryInk,
    style: TextStyle = BiliType.body(),
    textAlign: TextAlign = style.textAlign,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
) {
    com.pico.spatial.ui.design.Text(text, modifier = modifier, color = color, style = style,
        textAlign = textAlign, maxLines = maxLines, minLines = minLines, overflow = overflow, softWrap = softWrap)
}

/**
 * Root theme for every BiliSpace window (main browse + cinema + modals).
 *
 * [appearanceMode] picks Cloud Light / Obsidian Dark (or follows the system). It never reacts to theater
 * dimming: dimming only swaps the cinema backdrop to [BiliSpatialPalette.theaterBackdrop].
 * The v0.1 call `BiliSpatialTheme { … }` still compiles (defaults to [UiAppearanceMode.DARK]).
 */
internal val hasPicoSpaceWindowAttributes: Boolean by lazy {
    runCatching { Class.forName("android.view.ISpaceWindowAttributes") }.isSuccess
}

@Suppress("UNCHECKED_CAST")
private val fallbackPicoColorSchemeLocal: androidx.compose.runtime.ProvidableCompositionLocal<ColorScheme>? by lazy {
    runCatching {
        Class.forName("com.pico.spatial.ui.design.ColorSchemeKt")
            .getMethod("getLocalColorScheme")
            .invoke(null) as? androidx.compose.runtime.ProvidableCompositionLocal<ColorScheme>
    }.getOrNull()
}

@Composable
fun BiliSpatialTheme(
    appearanceMode: UiAppearanceMode = UiAppearanceMode.DARK,
    content: @Composable () -> Unit,
) {
    val palette = BiliSpatialPalettes.of(appearanceMode, isBiliSystemInDarkTheme())
    val scheme = remember(palette) {
        with(palette.picoColorScheme) {
            defaultColorScheme(labelPrimary = labelPrimary, labelSecondary = labelSecondary,
                labelTertiary = labelTertiary, labelQuaternary = labelQuaternary,
                labelPrimaryLight = labelPrimaryLight, fillPrimary = fillPrimary,
                fillSecondary = fillSecondary, fillTertiary = fillTertiary, dividerLine = dividerLine)
        }
    }
    CompositionLocalProvider(LocalBiliPalette provides palette, LocalBiliAppearance provides appearanceMode) {
        if (hasPicoSpaceWindowAttributes) {
            PicoTheme(colorScheme = scheme) {
                CompositionLocalProvider(LocalContentColor provides palette.primaryInk) {
                    BiliShimmerHost(content)
                }
            }
        } else {
            // Without PicoTheme, buttons would show Compose's black debug overlay. See [picoFeedback].
            val schemeLocal = fallbackPicoColorSchemeLocal
            if (schemeLocal != null) {
                CompositionLocalProvider(
                    schemeLocal provides scheme,
                    LocalContentColor provides palette.primaryInk,
                    LocalIndication provides SilentIndication,
                ) {
                    BiliShimmerHost(content)
                }
            } else {
                CompositionLocalProvider(
                    LocalContentColor provides palette.primaryInk,
                    LocalIndication provides SilentIndication,
                ) {
                    BiliShimmerHost(content)
                }
            }
        }
    }
}

/** Stable feedback dispatcher wrapping PICO `LocalAudioEffectPlayer` + `LocalHandControllerHaptic`. */
class BiliFeedback internal constructor(
    private val play: (SpatialSoundEffect) -> Unit,
    private val buzz: () -> Unit,
) {
    operator fun invoke(cue: BiliCue = BiliCue.Click) {
        val effect = when (cue) {
            BiliCue.Click -> SpatialSoundEffect.OpClick
            BiliCue.Select -> SpatialSoundEffect.StateSelected
            BiliCue.On -> SpatialSoundEffect.StateOn
            BiliCue.Off -> SpatialSoundEffect.StateOff
            BiliCue.Success -> SpatialSoundEffect.StateSuccess
            BiliCue.Close -> SpatialSoundEffect.OpClose
            BiliCue.Failure -> SpatialSoundEffect.StateFailure
        }
        play(effect)
        if (cue != BiliCue.Select) buzz()
    }
}

@Composable
fun rememberBiliFeedback(): BiliFeedback {
    val player = LocalAudioEffectPlayer.current
    val haptic = LocalHandControllerHaptic.current
    return remember(player, haptic) {
        BiliFeedback(
            play = { effect ->
                try {
                    player.playSystem(effect)
                } catch (_: Throwable) {
                    // Non-PICO preview hosts degrade silently.
                }
            },
            buzz = {
                try {
                    haptic.feedback(HandControllerHapticType.Press, HandController.Right)
                } catch (_: Throwable) {
                    // No 6DoF controller (pure hand tracking / preview) → silent.
                }
            },
        )
    }
}

// A flat Activity on a headset can still pass the SDK's platform check.
@Composable
private fun isSpatialHost(): Boolean =
    BuildConfig.FLAVOR == "spatial" && LocalContext.current.applicationContext is BiliSpaceApp

/** True only where PICO really renders its own hover glow. Everywhere else BiliSpace draws hover itself. */
@Composable
internal fun usesSystemHover(): Boolean = isSpatialHost() && hasPicoSpaceWindowAttributes

@Composable
internal fun Modifier.biliSpatialHover(enabled: Boolean): Modifier {
    if (!enabled || !isSpatialHost()) return this
    return spatialHoverEffect()
}

@Composable
fun BiliIcon(
    @DrawableRes res: Int,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    size: Dp = BiliTokens.IconSize,
    contentDescription: String? = null,
) {
    Icon(
        painter = painterResource(res),
        contentDescription = contentDescription,
        modifier = modifier.size(size),
        tint = tint,
    )
}

/**
 * 60 dp circular icon action on top of PICO `IconButton` (system gaze hover + press states),
 * plus commit-only sound/haptic. [active] lights the glyph with the accent on a neutral plate.
 */
@Composable
fun BiliIconButton(
    @DrawableRes icon: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    accent: Color = LocalBiliPalette.current.pink,
    enabled: Boolean = true,
    container: Color = LocalBiliPalette.current.controlFill,
    cue: BiliCue = BiliCue.Click,
    iconSize: Dp = BiliTokens.IconSize,
    /** Degrees, read while drawing. */
    iconRotation: (() -> Float)? = null,
    /** Override glyph color (e.g. white on a solid pink play button). */
    contentColor: Color? = null,
) {
    val palette = LocalBiliPalette.current
    val feedback = rememberBiliFeedback()
    val glyph = when {
        !enabled -> palette.tertiaryInk
        contentColor != null -> contentColor
        active -> accent
        else -> palette.primaryInk
    }
    val source = remember { MutableInteractionSource() }
    IconButton(
        interactionSource = source,
        onClick = {
            feedback(cue)
            onClick()
        },
        modifier = modifier.size(BiliTokens.HitMin).picoFeedback(source),
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (active) palette.selectFill else palette.buttonFill(container),
            contentColor = glyph,
        ),
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = contentDescription,
            modifier = Modifier.size(iconSize).then(
                if (iconRotation == null) Modifier else Modifier.graphicsLayer { rotationZ = iconRotation() },
            ),
            tint = glyph,
        )
    }
}

private val SwitchOnTrack = Color(0xFFC94A74)

/**
 * Theme-aware PICO [Switch]. In Cloud Light, strengthens the unchecked track fill and draws a
 * crisp 1 dp outline on the 32×20 dp pill track so off-state switches stay legible on white cards,
 * while leaving Obsidian Dark and checked/brand styling completely unchanged.
 */
@Composable
internal fun BiliSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val palette = LocalBiliPalette.current
    // The neutral primary fill would hide the white thumb, so a switch that is on keeps a muted brand track.
    val colors = if (palette.isLight) {
        SwitchDefaults.switchColors(checkedTrackColor = SwitchOnTrack, uncheckedTrackColor = palette.switchUncheckedTrack)
    } else {
        SwitchDefaults.switchColors(checkedTrackColor = SwitchOnTrack)
    }
    val trackBorder = if (palette.isLight && !checked) {
        Modifier.drawWithContent {
            drawContent()
            val trackW = 32.dp.toPx()
            val trackH = 20.dp.toPx()
            val strokePx = 1.dp.toPx()
            val left = (size.width - trackW) / 2f + strokePx / 2f
            val top = (size.height - trackH) / 2f + strokePx / 2f
            val radius = (trackH - strokePx) / 2f
            drawRoundRect(
                color = palette.switchUncheckedBorder,
                topLeft = Offset(left, top),
                size = Size((trackW - strokePx).coerceAtLeast(0f), (trackH - strokePx).coerceAtLeast(0f)),
                cornerRadius = CornerRadius(radius, radius),
                style = Stroke(strokePx),
            )
        }
    } else Modifier
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier.then(trackBorder),
        enabled = enabled,
        colors = colors,
    )
}

/** Primary / secondary text button on top of PICO `Button`, min 60 dp tall. */
@Composable
fun BiliTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    primary: Boolean = true,
    accent: Color = LocalBiliPalette.current.pink,
    enabled: Boolean = true,
    cue: BiliCue = BiliCue.Click,
) {
    val palette = LocalBiliPalette.current
    val feedback = rememberBiliFeedback()
    val contentColor = when {
        !enabled -> palette.tertiaryInk
        primary -> palette.onAccent
        else -> palette.primaryInk
    }
    val source = remember { MutableInteractionSource() }
    Button(
        interactionSource = source,
        onClick = {
            feedback(cue)
            onClick()
        },
        modifier = modifier.defaultMinSize(BiliTokens.ButtonMinWidth, BiliTokens.HitMin).picoFeedback(source),
        contentPadding = PaddingValues(horizontal = 20.dp),
        enabled = enabled,
        size = ButtonDefaults.Regular,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary && enabled) palette.buttonFill(accent) else palette.controlFill,
            contentColor = contentColor,
        ),
        leadingIcon = if (icon != null) {
            { BiliIcon(icon, tint = contentColor, size = 20.dp) }
        } else {
            null
        },
    ) {
        Text(text = text, style = BiliType.body().copy(fontWeight = FontWeight.SemiBold), color = contentColor, maxLines = 1)
    }
}
