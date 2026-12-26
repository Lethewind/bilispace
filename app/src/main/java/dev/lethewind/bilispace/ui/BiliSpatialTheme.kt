package dev.lethewind.bilispace.ui

import android.content.res.Configuration
import androidx.compose.ui.platform.LocalContext
import dev.lethewind.bilispace.BiliSpaceApp
import dev.lethewind.bilispace.BuildConfig
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.defaultColorScheme
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.platform.HandController
import com.pico.spatial.ui.platform.HandControllerHapticType
import com.pico.spatial.ui.platform.LocalAudioEffectPlayer
import com.pico.spatial.ui.platform.LocalHandControllerHaptic
import com.pico.spatial.ui.platform.SpatialSoundEffect
import java.util.Locale

// =====================================================================================
//  BiliSpace Spatial Theme v0.2 — Cloud Light (frosted ice white) / Obsidian Dark glass
//  × Bilibili Sakura Pink / Ice Blue. Appearance is fully decoupled from cinema theater dimming.
//  See docs/SPATIAL_UI_DESIGN.md for rationale (1.75 m reading distance, gaze + pinch).
// =====================================================================================

/** Cloud Crystal palette. Accents are used sparingly: pink = primary intent, blue = info/state. */
@Immutable
data class BiliSpatialPalette(
    /** true for Cloud Light: drives shadow strength and on-glass overlays. */
    val isLight: Boolean,
    /** Thin window tint laid over PICO system material so text keeps >= 7:1 contrast in bright rooms. */
    val windowTint: Color,
    /** Theater mode backdrop around the 16:9 canvas (near-opaque to kill passthrough glare). */
    val theaterBackdrop: Color,
    /** Floating rail / toolbar / popover glass (the ONE glass layer per region). */
    val railGlass: Color,
    val floatingGlass: Color,
    /** Reading surfaces inside glass: cards, list rows (opaque-ish tint, never another glass blur). */
    val cardSurface: Color,
    val cardSurfaceHover: Color,
    val insetSurface: Color,
    val controlFill: Color,
    val controlFillHover: Color,
    val skeletonBase: Color,
    val skeletonHighlight: Color,
    val scrim: Color,
    // Brand accents
    val pink: Color,
    val pinkSoft: Color,
    val pinkInk: Color,
    val blue: Color,
    val blueSoft: Color,
    val blueInk: Color,
    val gold: Color,
    // Semantic
    val danger: Color,
    val dangerContainer: Color,
    val success: Color,
    // Ink
    val primaryInk: Color,
    val secondaryInk: Color,
    val tertiaryInk: Color,
    val onAccent: Color,
    // Edges
    val rimLight: Color,
    val hairline: Color,
    /** High-contrast gaze tooltip capsule (inverse of the window glass). */
    val tooltipFill: Color,
    val tooltipInk: Color,
    /** Track colors for scrubbers / sliders drawn on top of the window glass. */
    val trackBase: Color,
    val trackBuffered: Color,
    val shadowAmbient: Color,
    val shadowSpot: Color,
    val picoColorScheme: ColorScheme,
) {
    // v0.2 spec aliases (docs/SPATIAL_UI_DESIGN.md §2.1) — same tokens, design-review names.
    val cardHover: Color get() = cardSurfaceHover
    val inkPrimary: Color get() = primaryInk
    val inkSecondary: Color get() = secondaryInk
    val inkMuted: Color get() = tertiaryInk
    val subtleBorder: Color get() = hairline

    /** Full-depth press wash. Hover uses a fraction of it. */
    internal val interactionWash: Color get() = if (isLight) Color(0x24141821) else Color(0x33FFFFFF)
    /** Ray hover outline. Pink also reads on the dark pills over video in the light theme. */
    internal val hoverRim: Color get() = if (isLight) Color(0xB3E23873) else Color(0x73FFFFFF)
    /** Opaque hover ring drawn on a white halo by the light theme. */
    internal val hoverRing: Color get() = Color(0xFFE23873)
    /** Ink on a solid [pinkInk] fill. */
    internal val onPinkInk: Color get() = if (isLight) Color.White else Color(0xFF251623)
    /** Search suggestions float over covers, so they are nearly opaque. */
    internal val suggestionFill: Color get() = if (isLight) Color(0xFAFFFFFF) else Color(0xF5191D28)
    internal val modalScrim: Color get() = if (isLight) Color(0x88141821) else Color(0xB8090B11)
    /** Flattened against a neutral backing so even high-contrast cover text cannot bleed through. */
    internal val modalFill: Color get() =
        if (isLight) Color(0xF8FFFFFF).compositeOver(Color(0xFF6A707A))
        else Color(0xF5171B26).compositeOver(Color(0xFF090B11))
    /** High-energy curve above the scrubber: the outline of the played part, then the rest. */
    internal val wavePlayed: Color get() = if (isLight) Color(0xFFD63773) else Color(0xFFFFB4CE)
    internal val wavePending: Color get() = if (isLight) Color(0xFF506486) else Color(0xFFDBE9FF)
    /** Unchecked switch track & border: enhanced contrast on white light-mode cards; dark mode unchanged. */
    internal val switchUncheckedTrack: Color
        get() = if (isLight) Color(0xFF838EA0) else picoColorScheme.fillTertiary
    internal val switchUncheckedBorder: Color
        get() = if (isLight) Color(0xFF6B7689) else Color.Transparent

    // Some callers pass pink explicitly. Only solid buttons need the darker fill for white content.
    internal fun buttonFill(accent: Color): Color =
        if (accent == pink) picoColorScheme.fillPrimary else accent
}

/** Decorative gradients. They look the same in both themes and never carry body text. */
internal object BiliGradients {
    val Brand = listOf(BiliSpatialPalettes.Pink, Color(0xFFFF8FB1))
    /** Light end of the played range on scrubbers and cover progress bars. */
    val ProgressTip = Color(0xFFFF9DB9)
    val HotRankFirst = listOf(Color(0xFFFF4D6D), BiliSpatialPalettes.Pink)
    val HotRankSecond = listOf(Color(0xFFFF8A3D), Color(0xFFFFB224))
    val HotRankThird = listOf(Color(0xFFFFB224), Color(0xFFFFD166))
    val AvatarPink = listOf(BiliSpatialPalettes.Pink, Color(0xFFB45BFF))
    val AvatarBlue = listOf(BiliSpatialPalettes.Blue, Color(0xFF4C6FFF))
    /** Stand-in for the real room behind the appearance previews. */
    val PreviewRoom = listOf(Color(0xFF9DA7B5), Color(0xFFD9CFC2), Color(0xFF6F7A88))
}

/** Fills and inks on top of video or covers. The picture sets the contrast, so the theme never changes them. */
internal object BiliMediaColors {
    /** Edge of the top bar and cover gradients, and the pills on the top bar. */
    val ScrimStrong = Color(0xB3000000)
    val ScrimMid = Color(0x52000000)
    val Pill = Color(0x99000000)
    val CoverPill = Color(0x8C000000)
    val CoverAction = Color(0x990C1220)
    val PausedGlyph = Color(0x73000000)
    val Subtitle = Color(0xA6000000)
    val SponsorPill = Color(0xCC000000)
    val SponsorIcon = Color(0xFFFFC24D)
    val BoostPill = Color(0xE6161421)
    val GestureHint = Color(0xB0101118)
    val CloseFill = Color(0x8C141821)
    val SecondaryInk = Color(0xD9FFFFFF)
    val QualityFill = Color(0xB3072A3D)
    val QualityInk = Color(0xFF8FE0FF)
}

/** Bilibili's login page and the QR code stay white in both themes. These sit on top of them. */
internal object BiliPassportColors {
    val Veil = Color(0xF2FFFFFF)
    val Ink = Color(0xFF111318)
    val SecondaryInk = Color(0xFF5A5F69)
    val LoadingPill = Color(0xE6141821)
}

/** Shadow of the tooltip capsule, equal in both themes because the capsule inverts the window. */
internal object BiliTooltipShadow {
    val Ambient = Color(0x40000000)
    val Spot = Color(0x4D000000)
}

object BiliSpatialPalettes {
    val Pink = Color(0xFFFB7299)
    val Blue = Color(0xFF00AEEC)

    // Keep PICO labels in sync with the inks used by custom text on glass.
    private val lightSecondary = Color(0xFF303B50)
    private val lightMuted = Color(0xFF404C60)
    private val darkMuted = Color(0xFFACB2BF)

    /**
     * Cloud Light — clean frosted ice-white glass with deep ink. Built for bright living-room MR passthrough:
     * high-alpha cool whites (never grey) so the room can't muddy the panel, ink ≥ 12:1 on cards.
     */
    val CloudLight = BiliSpatialPalette(
        isLight = true,
        windowTint = Color(0xC8F3F5FA),
        theaterBackdrop = Color(0xF2050608),
        railGlass = Color(0xDCF7F9FC),
        floatingGlass = Color(0xEBFFFFFF),
        cardSurface = Color(0xE8FFFFFF),
        cardSurfaceHover = Color(0xF8FFFFFF),
        insetSurface = Color(0xE6F4F6FA),
        controlFill = Color(0x0F141821),
        controlFillHover = Color(0x1A141821),
        skeletonBase = Color(0x0D141821),
        skeletonHighlight = Color(0x1F141821),
        scrim = Color(0x52141821),
        pink = Pink,
        pinkSoft = Color(0x24FB7299),
        pinkInk = Color(0xFF8C1946),
        blue = Blue,
        blueSoft = Color(0x1F00AEEC),
        blueInk = Color(0xFF004C78),
        gold = Color(0xFFE59A00),
        danger = Color(0xFFE5484D),
        dangerContainer = Color(0xF2FFECEE),
        success = Color(0xFF1F9D63),
        primaryInk = Color(0xFF141821),
        secondaryInk = lightSecondary,
        tertiaryInk = lightMuted,
        onAccent = Color.White,
        rimLight = Color(0xCCFFFFFF),
        hairline = Color(0x24141821),
        tooltipFill = Color(0xF2141821),
        tooltipInk = Color(0xFFFFFFFF),
        trackBase = Color(0x1F141821),
        trackBuffered = Color(0x33141821),
        shadowAmbient = Color(0x26141821),
        shadowSpot = Color(0x33141821),
        picoColorScheme = defaultColorScheme(
            labelPrimary = Color(0xFF141821),
            labelSecondary = lightSecondary,
            labelTertiary = lightMuted,
            labelQuaternary = Color(0xFF9AA2B2),
            labelPrimaryLight = Color.White,
            fillPrimary = Pink,
            fillSecondary = Color(0x1A141821),
            fillTertiary = Color(0x0F141821),
            dividerLine = Color(0x24141821),
        ),
    )

    /** Obsidian Dark — translucent even over bright scenes, with headroom for the card highlight. */
    val ObsidianDark = BiliSpatialPalette(
        isLight = false,
        windowTint = Color(0xC80C0E13),
        theaterBackdrop = Color(0xF2050608),
        railGlass = Color(0xBF171920),
        floatingGlass = Color(0xEB1A1C24),
        cardSurface = Color(0xE41E2028),
        cardSurfaceHover = Color(0xEB292B35),
        insetSurface = Color(0xB8262832),
        controlFill = Color(0x1FFFFFFF),
        controlFillHover = Color(0x33FFFFFF),
        skeletonBase = Color(0x1AFFFFFF),
        skeletonHighlight = Color(0x33FFFFFF),
        scrim = Color(0x99000000),
        pink = Pink,
        pinkSoft = Color(0x2EFB7299),
        pinkInk = Color(0xFFFF9DB9),
        blue = Blue,
        blueSoft = Color(0x2600AEEC),
        blueInk = Color(0xFF6FD3FA),
        gold = Color(0xFFFFB224),
        danger = Color(0xFFFF6B6B),
        dangerContainer = Color(0xE63A1A1F),
        success = Color(0xFF4CC38A),
        primaryInk = Color(0xFFF4F5F7),
        secondaryInk = Color(0xFFC3C7CF),
        tertiaryInk = darkMuted,
        onAccent = Color.White,
        rimLight = Color(0x4DFFFFFF),
        hairline = Color(0x1FFFFFFF),
        tooltipFill = Color(0xF5FFFFFF),
        tooltipInk = Color(0xFF141821),
        trackBase = Color(0x33FFFFFF),
        trackBuffered = Color(0x4DFFFFFF),
        shadowAmbient = Color(0x66000000),
        shadowSpot = Color(0x73000000),
        picoColorScheme = defaultColorScheme(
            labelPrimary = Color(0xFFF4F5F7),
            labelSecondary = Color(0xFFC3C7CF),
            labelTertiary = darkMuted,
            labelQuaternary = Color(0xFF6B7079),
            labelPrimaryLight = Color.White,
            fillPrimary = Color(0xFFC63667),
            fillSecondary = Color(0x26FFFFFF),
            fillTertiary = Color(0x16FFFFFF),
            dividerLine = Color(0x24FFFFFF),
        ),
    )

    /** v0.1 name kept for source compatibility. */
    val CloudCrystalDark: BiliSpatialPalette get() = ObsidianDark

    fun of(appearance: UiAppearanceMode, systemDark: Boolean): BiliSpatialPalette = when (appearance) {
        UiAppearanceMode.LIGHT -> CloudLight
        UiAppearanceMode.DARK -> ObsidianDark
        UiAppearanceMode.SYSTEM -> if (systemDark) ObsidianDark else CloudLight
    }
}

val LocalBiliPalette = staticCompositionLocalOf { BiliSpatialPalettes.ObsidianDark }

/** The appearance mode the current subtree was themed with (lets nested modals re-use it). */
val LocalBiliAppearance = staticCompositionLocalOf { UiAppearanceMode.SYSTEM }

/** Reads PICO / Android system night mode from the current configuration. */
@Composable
fun isBiliSystemInDarkTheme(): Boolean {
    val uiMode = LocalConfiguration.current.uiMode
    return (uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
}

/**
 * Spatial ergonomics tokens (PICO OS 6 Cloud Crystal + visionOS HIG at ~1.75 m):
 * - every interactive target >= 60 dp (gaze + pinch error cone ≈ 1°);
 * - adjacent targets >= 16 dp apart, destructive >= 24 dp;
 * - concentric radii: Window 28 = CardInset 12 + Card 16; controls 14; pills fully round.
 */
object BiliTokens {
    val HitMin = 60.dp
    val HitCompact = 56.dp
    val GapMin = 16.dp
    val GapCozy = 12.dp
    val GapRelaxed = 20.dp
    val GapSection = 24.dp
    val DestructiveGap = 24.dp
    val WindowRadius = 28.dp
    val CardInset = 12.dp
    val CardRadius = 16.dp
    val ControlRadius = 14.dp
    val PillRadius = 999.dp
    val RailWidth = 104.dp
    val ContentInset = 28.dp
    val IconSize = 24.dp
    val IconSizeSmall = 18.dp
    val CardSpacing = 20.dp
    /** v0.2 high-density grid: 14 dp between columns, 16 dp between rows. */
    val GridGapH = 14.dp
    val GridGapV = 16.dp
    val TopBarHeight = 72.dp
    val CompanionWidth = 460.dp
    val CompanionHeight = 760.dp
    val ToolbarWidth = 1080.dp
}

/** Interaction and loading timings. Nothing bounces, to avoid vestibular discomfort. */
internal object BiliMotion {
    const val HoverMs = 140
    const val PressMs = 70
    const val ReleaseMs = 200
    const val CoverFadeMs = 220
    const val ShimmerMs = 1400
    const val SpinMs = 900
}

/** 1.75 m reading ladder: never below 13 sp, body 17 sp Medium, titles SemiBold. */
object BiliType {
    @Composable fun hero(): TextStyle = PicoTheme.typography.titleLarge.copy(fontSize = 30.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold)
    @Composable fun title(): TextStyle = PicoTheme.typography.titleLarge.copy(fontSize = 22.sp, lineHeight = 29.sp, fontWeight = FontWeight.SemiBold)
    @Composable fun subtitle(): TextStyle = PicoTheme.typography.titleMedium.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    @Composable fun body(): TextStyle = PicoTheme.typography.bodyLargeMultiline.copy(fontSize = 17.sp, lineHeight = 25.sp, fontWeight = FontWeight.Medium)
    @Composable fun cardTitle(): TextStyle = PicoTheme.typography.bodyLargeMultiline.copy(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    /** v0.2 high-density card title (4/5 columns): 16 sp SemiBold, tight 21 sp leading, fixed 2 lines. */
    @Composable fun cardTitleDense(): TextStyle = PicoTheme.typography.bodyLargeMultiline.copy(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
    /** Page heading in the v0.2 compact top bar (replaces the 30 sp hero to win back vertical space). */
    @Composable fun pageTitle(): TextStyle = PicoTheme.typography.titleLarge.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold)
    /** Gaze tooltip label. */
    @Composable fun tooltip(): TextStyle = PicoTheme.typography.labelMedium.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
    @Composable fun meta(): TextStyle = PicoTheme.typography.labelMedium.copy(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)
    @Composable fun caption(): TextStyle = PicoTheme.typography.labelMedium.copy(fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold)
    @Composable fun mono(): TextStyle = PicoTheme.typography.labelMedium.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
}

/**
 * Root theme for every BiliSpace window (main browse + cinema + modals).
 *
 * [appearanceMode] picks Cloud Light / Obsidian Dark (or follows the system). It never reacts to theater
 * dimming: dimming only swaps the cinema backdrop to [BiliSpatialPalette.theaterBackdrop].
 * The v0.1 call `BiliSpatialTheme { … }` still compiles (defaults to [UiAppearanceMode.SYSTEM]).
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
    appearanceMode: UiAppearanceMode = UiAppearanceMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val palette = BiliSpatialPalettes.of(appearanceMode, isBiliSystemInDarkTheme())
    CompositionLocalProvider(LocalBiliPalette provides palette, LocalBiliAppearance provides appearanceMode) {
        if (hasPicoSpaceWindowAttributes) {
            PicoTheme(colorScheme = palette.picoColorScheme) {
                CompositionLocalProvider(LocalContentColor provides palette.primaryInk) {
                    content()
                }
            }
        } else {
            // Without PicoTheme, buttons would show Compose's black debug overlay. See [picoFeedback].
            val schemeLocal = fallbackPicoColorSchemeLocal
            if (schemeLocal != null) {
                CompositionLocalProvider(
                    schemeLocal provides palette.picoColorScheme,
                    LocalContentColor provides palette.primaryInk,
                    LocalIndication provides SilentIndication,
                ) {
                    content()
                }
            } else {
                CompositionLocalProvider(
                    LocalContentColor provides palette.primaryInk,
                    LocalIndication provides SilentIndication,
                ) {
                    content()
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------
// Glass surfaces
// ------------------------------------------------------------------------------------

/** Diagonal (≈138°) specular vector so the rim fades before the lower edge on any aspect ratio. */
internal fun biliReflectionEnd(size: Size): Offset {
    if (size.width <= 0f || size.height <= 0f) return Offset(1f, 1f)
    val x = .55f / size.width
    val y = 1f / size.height
    val lengthSquared = x * x + y * y
    return Offset(x / lengthSquared, y / lengthSquared)
}

/**
 * Single-layer Cloud Crystal glass: translucent tint + top-left specular rim + soft wash.
 * Never stack two of these on top of each other (keeps the scene legible and GPU cheap).
 */
fun Modifier.biliGlassSurface(
    fill: Color,
    rim: Color = BiliSpatialPalettes.ObsidianDark.rimLight,
    radius: Dp = BiliTokens.CardRadius,
    elevation: Dp = 0.dp,
    /** false = paint the glass without clipping children (lets gaze tooltips float outside the surface). */
    clipContent: Boolean = true,
    shadowAmbient: Color = Color(0x66000000),
    shadowSpot: Color = Color(0x73000000),
): Modifier {
    val shape = RoundedCornerShape(radius)
    val lifted = if (elevation > 0.dp) {
        shadow(elevation = elevation, shape = shape, clip = false, ambientColor = shadowAmbient, spotColor = shadowSpot)
    } else {
        this
    }
    val body = if (clipContent) lifted.clip(shape).background(fill) else lifted.background(fill, shape)
    return body.biliRimHighlight(rim, radius)
}

/** Palette-aware glass (shadow strength follows Cloud Light / Obsidian Dark). */
@Composable
fun Modifier.biliThemedGlass(
    fill: Color,
    radius: Dp = BiliTokens.CardRadius,
    elevation: Dp = 0.dp,
    clipContent: Boolean = true,
): Modifier {
    val palette = LocalBiliPalette.current
    return biliGlassSurface(
        fill = fill,
        rim = palette.rimLight,
        radius = radius,
        elevation = elevation,
        clipContent = clipContent,
        shadowAmbient = palette.shadowAmbient,
        shadowSpot = palette.shadowSpot,
    )
}

/** Brightest point of the glass gradient beneath content, excluding the edge stroke. */
internal fun Color.glassWash(): Color = copy(alpha = alpha * 0.18f)

/** Top/left micro highlight stroke (“crystal edge”) fading out at ~82 % of the diagonal. */
fun Modifier.biliRimHighlight(
    rim: Color,
    radius: Dp,
    strokeWidth: Dp = 1.25.dp,
    /** Read while drawing, so an animated rim never recomposes or rebuilds the brushes. */
    strength: () -> Float = { 1f },
): Modifier = drawWithCache {
    val stroke = strokeWidth.toPx().coerceAtMost(size.minDimension)
    if (stroke <= 0f || size.minDimension <= 0f) return@drawWithCache onDrawBehind {}
    val radiusPx = radius.toPx().coerceAtMost(size.minDimension / 2f)
    val inset = stroke / 2f
    val lightEnd = biliReflectionEnd(size)
    val edge = Brush.linearGradient(
        0f to rim,
        0.34f to rim.copy(alpha = rim.alpha * 0.55f),
        0.82f to rim.copy(alpha = 0f),
        start = Offset.Zero,
        end = lightEnd,
    )
    val wash = Brush.linearGradient(
        colors = listOf(rim.glassWash(), Color.Transparent),
        start = Offset.Zero,
        end = lightEnd * 0.5f,
    )
    onDrawBehind {
        val alpha = strength().coerceIn(0f, 1f)
        drawRoundRect(brush = wash, cornerRadius = CornerRadius(radiusPx), alpha = alpha)
        drawRoundRect(
            brush = edge,
            topLeft = Offset(inset, inset),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius((radiusPx - inset).coerceAtLeast(0f)),
            style = Stroke(stroke),
            alpha = alpha,
        )
    }
}

/** Reading surface inside glass (no blur, no rim). */
fun Modifier.biliReadingSurface(fill: Color, radius: Dp = BiliTokens.CardRadius): Modifier =
    clip(RoundedCornerShape(radius)).background(fill)

// ------------------------------------------------------------------------------------
// Feedback: commit-only sound + haptic (zero hover noise)
// ------------------------------------------------------------------------------------

enum class BiliCue { Click, Select, On, Off, Success, Close, Failure }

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

/**
 * Gaze-hover + pinch click wrapper: clip → hover / press / focus feedback → click with sound/haptic.
 * The PICO system glow is used in spatial windows. [BiliIndication] covers flat windows, presses and focus.
 * Apply AFTER size/background so the hover glow follows the clipped shape.
 */
@Composable
fun Modifier.biliClickable(
    radius: Dp = BiliTokens.ControlRadius,
    enabled: Boolean = true,
    cue: BiliCue = BiliCue.Click,
    role: Role = Role.Button,
    interactionSource: MutableInteractionSource? = null,
    onClick: () -> Unit,
): Modifier {
    val feedback = rememberBiliFeedback()
    val source = interactionSource ?: remember { MutableInteractionSource() }
    return this
        .clip(RoundedCornerShape(radius))
        .biliSpatialHover(enabled)
        .clickable(
            interactionSource = source,
            indication = rememberBiliIndication(radius),
            enabled = enabled,
            role = role,
        ) {
            feedback(cue)
            onClick()
        }
}

fun Modifier.biliHitTarget(): Modifier = defaultMinSize(minWidth = BiliTokens.HitMin, minHeight = BiliTokens.HitMin)

/** Calm spring used for hover lift & selection morphs (no bounce: avoids vestibular discomfort). */
val BiliCalmSpring = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)

// ------------------------------------------------------------------------------------
// Shared small primitives
// ------------------------------------------------------------------------------------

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

/** Pink → blue rotating arc spinner (cheap Canvas, no indeterminate jank). */
@Composable
fun BiliSpinner(modifier: Modifier = Modifier, size: Dp = 44.dp, strokeWidth: Dp = 4.dp) {
    val palette = LocalBiliPalette.current
    val transition = rememberInfiniteTransition(label = "bili-spinner")
    val rotation by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(BiliMotion.SpinMs, easing = LinearEasing)),
        label = "bili-spinner-rotation",
    )
    val sweep by transition.animateFloat(
        initialValue = 40f,
        targetValue = 250f,
        animationSpec = infiniteRepeatable(tween(BiliMotion.SpinMs, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "bili-spinner-sweep",
    )
    Canvas(modifier.size(size).semantics {
        contentDescription = "加载中"
        progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
    }) {
        val px = strokeWidth.toPx()
        drawArc(
            color = palette.hairline,
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(px / 2, px / 2),
            size = Size(this.size.width - px, this.size.height - px),
            style = Stroke(px),
        )
        drawArc(
            brush = Brush.sweepGradient(listOf(palette.blue, palette.pink, palette.blue)),
            startAngle = rotation,
            sweepAngle = sweep,
            useCenter = false,
            topLeft = Offset(px / 2, px / 2),
            size = Size(this.size.width - px, this.size.height - px),
            style = Stroke(px, cap = StrokeCap.Round),
        )
    }
}

/** Small rounded pill (badges, duration, quality, level tags). */
@Composable
fun BiliPill(
    text: String,
    modifier: Modifier = Modifier,
    container: Color = Color(0x99000000),
    content: Color = Color.White,
    style: TextStyle = BiliType.caption(),
    @DrawableRes leadingIcon: Int? = null,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(BiliTokens.PillRadius))
            .background(container)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            BiliIcon(leadingIcon, tint = content, size = 14.dp, modifier = Modifier.padding(end = 4.dp))
        }
        Text(text = text, style = style, color = content, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Account level tag, readable in both themes. */
@Composable
fun BiliLevelBadge(level: Int, modifier: Modifier = Modifier) {
    val colors = LocalBiliPalette.current.levelBadge(level)
    BiliPill(text = "LV$level", modifier = modifier, container = colors.container, content = colors.ink)
}

/**
 * Gaze-friendly segmented chip (>= 56 dp tall) used by tabs, quality, speed and danmaku options.
 *
 * [selected] is published as the accessibility "selected" state on the same node as the click, so the merged
 * node a headset announces reports isSelected. Chips that are an action or a toggle rather than one option of a
 * group pass [option] = false: "selected" would then misdescribe them.
 */
@Composable
fun BiliChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color = LocalBiliPalette.current.pink,
    trailing: String? = null,
    minHeight: Dp = BiliTokens.HitCompact,
    option: Boolean = true,
) {
    val palette = LocalBiliPalette.current
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 72.dp, minHeight = minHeight)
            .clip(RoundedCornerShape(BiliTokens.PillRadius))
            .background(if (selected) accent.copy(alpha = 0.22f) else palette.controlFill)
            .semantics { if (option) this.selected = selected }
            .biliClickable(
                radius = BiliTokens.PillRadius,
                cue = BiliCue.Select,
                role = if (option) Role.Tab else Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = BiliType.meta().copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                color = if (selected) palette.primaryInk else palette.secondaryInk,
                maxLines = 1,
            )
            if (trailing != null) {
                Text(
                    text = trailing,
                    style = BiliType.caption(),
                    color = if (selected) accent else palette.tertiaryInk,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
        if (selected) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 6.dp)
                    .size(width = 18.dp, height = 3.dp)
                    .background(accent, CircleShape),
            )
        }
    }
}

/**
 * 60 dp circular icon action on top of PICO `IconButton` (system gaze hover + press states),
 * plus commit-only sound/haptic. [active] tints the glyph with the accent and fills a soft halo.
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
            containerColor = if (active) accent.copy(alpha = 0.22f) else palette.buttonFill(container),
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
    val colors = if (palette.isLight) {
        SwitchDefaults.switchColors(uncheckedTrackColor = palette.switchUncheckedTrack)
    } else {
        SwitchDefaults.switchColors()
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
    val contentColor = if (primary) palette.onAccent else palette.primaryInk
    val source = remember { MutableInteractionSource() }
    Button(
        interactionSource = source,
        onClick = {
            feedback(cue)
            onClick()
        },
        modifier = modifier.defaultMinSize(minHeight = BiliTokens.HitMin).picoFeedback(source),
        enabled = enabled,
        size = ButtonDefaults.Regular,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) palette.buttonFill(accent) else palette.controlFill,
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

// ------------------------------------------------------------------------------------
// Formatting helpers (pure JVM)
// ------------------------------------------------------------------------------------

/** 9876 → "9876", 12_345 → "1.2万", 123_456_789 → "1.2亿". */
fun formatBiliCount(count: Long): String = when {
    count < 0L -> "0"
    count < 10_000L -> count.toString()
    count < 100_000_000L -> trimDecimal(count / 10_000.0) + "万"
    else -> trimDecimal(count / 100_000_000.0) + "亿"
}

private fun trimDecimal(value: Double): String {
    val text = if (value >= 100) String.format(Locale.US, "%.0f", value) else String.format(Locale.US, "%.1f", value)
    return if (text.endsWith(".0")) text.dropLast(2) else text
}

/** Seconds → "MM:SS" or "H:MM:SS". */
fun formatBiliDuration(totalSec: Int): String {
    val safe = totalSec.coerceAtLeast(0)
    val h = safe / 3600
    val m = (safe % 3600) / 60
    val s = safe % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%02d:%02d", m, s)
}

/** Milliseconds → playback timestamp. */
fun formatPlaybackTime(ms: Long): String = formatBiliDuration((ms.coerceAtLeast(0L) / 1000L).toInt())

/** Unix seconds → “刚刚 / 5分钟前 / 3小时前 / 昨天 / 4天前 / 2024-05-01”. */
fun formatRelativeTime(epochSec: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (epochSec <= 0L) return ""
    val diffSec = (nowMs / 1000L - epochSec).coerceAtLeast(0L)
    return when {
        diffSec < 60L -> "刚刚"
        diffSec < 3600L -> "${diffSec / 60L}分钟前"
        diffSec < 86_400L -> "${diffSec / 3600L}小时前"
        diffSec < 2 * 86_400L -> "昨天"
        diffSec < 30 * 86_400L -> "${diffSec / 86_400L}天前"
        else -> {
            val cal = java.util.Calendar.getInstance().apply { timeInMillis = epochSec * 1000L }
            val nowCal = java.util.Calendar.getInstance().apply { timeInMillis = nowMs }
            val y = cal.get(java.util.Calendar.YEAR)
            val m = cal.get(java.util.Calendar.MONTH) + 1
            val d = cal.get(java.util.Calendar.DAY_OF_MONTH)
            if (y == nowCal.get(java.util.Calendar.YEAR)) {
                String.format(Locale.US, "%02d-%02d", m, d)
            } else {
                String.format(Locale.US, "%d-%02d-%02d", y, m, d)
            }
        }
    }
}

/** Bilibili user level hues (LV0–LV6+). As text they need [levelBadge]: amber on white is only 1.8:1. */
fun biliLevelColor(level: Int): Color = when {
    level >= 6 -> Color(0xFFFF4D6D)
    level == 5 -> Color(0xFFFF8A3D)
    level == 4 -> Color(0xFFFFB224)
    level == 3 -> Color(0xFF4CC38A)
    level == 2 -> Color(0xFF6FD3FA)
    else -> Color(0xFF9AA0AA)
}

@Immutable
internal data class BiliLevelColors(val container: Color, val ink: Color)

/** The container is opaque, so the room behind the glass cannot lower the contrast (>= 4.5:1 on every level). */
internal fun BiliSpatialPalette.levelBadge(level: Int): BiliLevelColors {
    val hue = biliLevelColor(level)
    if (!isLight) {
        return BiliLevelColors(
            container = hue.copy(alpha = 0.22f).compositeOver(cardSurface.copy(alpha = 1f)),
            ink = lerp(hue, Color.White, 0.4f),
        )
    }
    val ink = when {
        level >= 6 -> Color(0xFF8C1230)
        level == 5 -> Color(0xFF6E2F00)
        level == 4 -> Color(0xFF5C3A00)
        level == 3 -> Color(0xFF0B4A2E)
        level == 2 -> blueInk
        else -> tertiaryInk
    }
    return BiliLevelColors(container = hue.copy(alpha = 0.22f).compositeOver(Color.White), ink = ink)
}
