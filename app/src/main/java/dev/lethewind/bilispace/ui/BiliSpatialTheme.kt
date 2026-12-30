package dev.lethewind.bilispace.ui

import android.content.res.Configuration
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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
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
import dev.lethewind.bilispace.model.UserProfile
import java.util.Locale

// =====================================================================================
//  BiliSpace Spatial Theme v1.2 — Spatial Cinema smoked glass (default) / pearl Cloud Light.
//  Selection and primary actions are white glass. Bilibili pink is a point accent only: progress, live dots, lit glyphs.
//  Appearance is fully decoupled from cinema theater dimming.
//  See docs/SPATIAL_UI_DESIGN.md for rationale (1.75 m reading distance, gaze + pinch).
// =====================================================================================

@Immutable
data class GlassColors(
    val labelPrimary: Color,
    val labelSecondary: Color,
    val labelTertiary: Color,
    val labelQuaternary: Color,
    val labelPrimaryLight: Color,
    val fillPrimary: Color,
    val fillSecondary: Color,
    val fillTertiary: Color,
    val dividerLine: Color,
)

/** Cloud Crystal palette. Accents are used sparingly: pink = primary intent, blue = info/state. */
@Immutable
data class BiliSpatialPalette(
    /** true for Cloud Light: drives shadow strength and on-glass overlays. */
    val isLight: Boolean,
    /** Thin window tint laid over PICO system material so text keeps >= 7:1 contrast in bright rooms. */
    val windowTint: Color,
    /** Theater mode backdrop around the 16:9 canvas (near-opaque to kill passthrough glare). */
    val theaterBackdrop: Color,
    /** Rail plate. A thin tint that only works on the window canvas. Panels with no canvas behind use [floatingGlass]. */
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
    val picoColorScheme: GlassColors,
) {
    // v0.2 spec aliases (docs/SPATIAL_UI_DESIGN.md §2.1) — same tokens, design-review names.
    val cardHover: Color get() = cardSurfaceHover
    val inkPrimary: Color get() = primaryInk
    val inkSecondary: Color get() = secondaryInk
    val inkMuted: Color get() = tertiaryInk
    val subtleBorder: Color get() = hairline

    /** Full-depth press wash. Hover uses a fraction of it. */
    internal val interactionWash: Color get() = if (isLight) Color(0x24141821) else Color(0x33FFFFFF)
    /** Selected tab, chip or row: neutral frosted glass, never a brand-coloured fill. */
    internal val selectFill: Color get() = if (isLight) Color(0x24141821) else Color(0x2EFFFFFF)
    /** Solid transport key: white on smoked glass, ink on pearl. */
    internal val keyFill: Color get() = if (isLight) Color(0xFF1B1F29) else Color(0xFFF4F5F7)
    internal val onKey: Color get() = if (isLight) Color.White else Color(0xFF12141A)
    /** Video tiles sit straight on the canvas. The cover carries the weight, the plate is barely there. */
    internal val tileSurface: Color get() = if (isLight) cardSurface else Color(0x0DFFFFFF)
    internal val tileSurfaceHover: Color get() = if (isLight) cardSurfaceHover else Color(0x1FFFFFFF)
    /** Ray hover outline. Pink also reads on the dark pills over video in the light theme. */
    internal val hoverRim: Color get() = if (isLight) Color(0xB3E23873) else Color(0x73FFFFFF)
    /** Opaque hover ring drawn on a white halo by the light theme. */
    internal val hoverRing: Color get() = Color(0xFFE23873)
    /** Search suggestions float over covers, so they are nearly opaque. */
    internal val suggestionFill: Color get() = if (isLight) Color(0xFAF8F9FB) else Color(0xF5181A21)
    internal val modalScrim: Color get() = if (isLight) Color(0x88141821) else Color(0xB8090B11)
    /** Flattened against a neutral backing so even high-contrast cover text cannot bleed through. */
    internal val modalFill: Color get() =
        if (isLight) Color(0xF8FFFFFF).compositeOver(Color(0xFF6A707A))
        else Color(0xF516181F).compositeOver(Color(0xFF090A0E))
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
    val AvatarPink = listOf(BiliSpatialPalettes.Pink, Color(0xFFB45BFF))
    val AvatarBlue = listOf(BiliSpatialPalettes.Blue, Color(0xFF4C6FFF))
    val PreviewCover = listOf(Color(0xFF5F7DA6), Color(0xFFD9A887))
    /** Stand-in for the real room behind the appearance previews. */
    val PreviewRoom = listOf(Color(0xFF9DA7B5), Color(0xFFD9CFC2), Color(0xFF6F7A88))
}

/** Fills and inks on top of video or covers. The picture sets the contrast, so the theme never changes them. */
internal object BiliMediaColors {
    /** Edge of the top bar and cover gradients, and the pills on the top bar. */
    val ScrimStrong = Color(0xB3000000)
    val ScrimMid = Color(0x52000000)
    val Pill = Color(0x99000000)
    /** Smoked button plate over the picture. */
    val Plate = Color(0x8C14161C)
    val CoverAction = Color(0x66101216)
    /** Status tag on a cover (4K and so on). */
    val CoverTag = Color(0x80101216)
    val PausedGlyph = Color(0x73000000)
    val Subtitle = Color(0xA6000000)
    val SponsorPill = Color(0xCC000000)
    val SponsorIcon = Color(0xFFFFC24D)
    val BoostPill = Color(0xE6161421)
    val GestureHint = Color(0xB0101118)
    val CloseFill = Color(0x8C14161C)
    val SecondaryInk = Color(0xD9FFFFFF)
    /** Eased vignette under cover metadata. It replaces the solid pills and has no visible upper edge. */
    val CoverVignette = arrayOf(
        0f to Color.Transparent, 0.35f to Color(0x1F000000), 0.68f to Color(0x80000000), 1f to Color(0xD1000000),
    )
    val QualityFill = Color(0x8C14161C)
    val QualityInk = Color.White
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
     * Cloud Light — pearl glass with deep ink for bright living-room MR passthrough. No surface is pure white:
     * a full-field white panel glares inside a headset.
     */
    val CloudLight = BiliSpatialPalette(
        isLight = true,
        windowTint = Color(0xD6E4E7ED),
        theaterBackdrop = Color(0xF2050608),
        railGlass = Color(0x8CF7F8FA),
        floatingGlass = Color(0xEBF8F9FB),
        cardSurface = Color(0xE8F6F7F9),
        cardSurfaceHover = Color(0xF8FDFDFE),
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
        picoColorScheme = GlassColors(
            labelPrimary = Color(0xFF141821),
            labelSecondary = lightSecondary,
            labelTertiary = lightMuted,
            labelQuaternary = Color(0xFF9AA2B2),
            labelPrimaryLight = Color.White,
            fillPrimary = Color(0xFF1B1F29),
            fillSecondary = Color(0x1A141821),
            fillTertiary = Color(0x0F141821),
            dividerLine = Color(0x24141821),
        ),
    )

    /** Obsidian Dark — smoked cinema glass. [windowTint] is the mean of the [biliCinemaCanvas] gradient. */
    val ObsidianDark = BiliSpatialPalette(
        isLight = false,
        windowTint = Color(0xF20F1015),
        theaterBackdrop = Color(0xF2050608),
        railGlass = Color(0x12FFFFFF),
        floatingGlass = Color(0xE6181A20),
        cardSurface = Color(0xE41C1E25),
        cardSurfaceHover = Color(0xEB282A32),
        insetSurface = Color(0xB823252C),
        controlFill = Color(0x14FFFFFF),
        controlFillHover = Color(0x29FFFFFF),
        skeletonBase = Color(0x12FFFFFF),
        skeletonHighlight = Color(0x24FFFFFF),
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
        onAccent = Color(0xFF12141A),
        rimLight = Color(0x59FFFFFF),
        hairline = Color(0x17FFFFFF),
        tooltipFill = Color(0xF5FFFFFF),
        tooltipInk = Color(0xFF141821),
        trackBase = Color(0x33FFFFFF),
        trackBuffered = Color(0x4DFFFFFF),
        shadowAmbient = Color(0x66000000),
        shadowSpot = Color(0x73000000),
        picoColorScheme = GlassColors(
            labelPrimary = Color(0xFFF4F5F7),
            labelSecondary = Color(0xFFC3C7CF),
            labelTertiary = darkMuted,
            labelQuaternary = Color(0xFF6B7079),
            labelPrimaryLight = Color.White,
            fillPrimary = Color(0xFFF4F5F7),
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
    val ButtonMinWidth = 96.dp
    val CompactButtonMinWidth = 72.dp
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
    val RailWidth = 88.dp
    val ContentInset = 28.dp
    val IconSize = 24.dp
    val IconSizeSmall = 18.dp
    val CardSpacing = 20.dp
    /** Following and hot-search grids. Video tiles size their own gaps, see [VideoGridLayout]. */
    val GridGapH = 20.dp
    val GridGapV = 20.dp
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
    @Composable fun hero(): TextStyle = platformTypography.titleLarge.copy(fontSize = 30.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold)
    @Composable fun title(): TextStyle = platformTypography.titleLarge.copy(fontSize = 22.sp, lineHeight = 29.sp, fontWeight = FontWeight.SemiBold)
    @Composable fun subtitle(): TextStyle = platformTypography.titleMedium.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    @Composable fun body(): TextStyle = platformTypography.bodyLargeMultiline.copy(fontSize = 17.sp, lineHeight = 25.sp, fontWeight = FontWeight.Medium)
    @Composable fun cardTitle(): TextStyle = platformTypography.bodyLargeMultiline.copy(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    /** v0.2 high-density card title (4/5 columns): 16 sp SemiBold, tight 21 sp leading, fixed 2 lines. */
    @Composable fun cardTitleDense(): TextStyle = platformTypography.bodyLargeMultiline.copy(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
    /** Page heading in the v0.2 compact top bar (replaces the 30 sp hero to win back vertical space). */
    @Composable fun pageTitle(): TextStyle = platformTypography.titleLarge.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold)
    /** Gaze tooltip label. */
    @Composable fun tooltip(): TextStyle = platformTypography.labelMedium.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
    @Composable fun meta(): TextStyle = platformTypography.labelMedium.copy(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)
    @Composable fun caption(): TextStyle = platformTypography.labelMedium.copy(fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold)
    @Composable fun mono(): TextStyle = platformTypography.labelMedium.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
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

/**
 * The window canvas. Smoked glass is a deep charcoal gradient with a faint overhead glow and a soft vignette,
 * so covers read as lit exhibits. Pearl only darkens slightly towards the floor.
 */
internal fun Modifier.biliCinemaCanvas(palette: BiliSpatialPalette): Modifier =
    if (palette.isLight) background(Brush.verticalGradient(listOf(PearlTop, PearlBottom))) else drawWithCache {
        val base = Brush.verticalGradient(listOf(CanvasTop, CanvasBottom))
        val reach = size.maxDimension.coerceAtLeast(1f)
        val glow = Brush.radialGradient(
            0f to Color(0x12DCE3F5), 0.45f to Color(0x08DCE3F5), 1f to Color.Transparent,
            center = Offset(size.width * .42f, -size.height * .12f), radius = reach * .72f,
        )
        val vignette = Brush.radialGradient(
            0f to Color.Transparent, 0.62f to Color.Transparent, 1f to Color(0x59000000),
            center = Offset(size.width / 2f, size.height * .46f), radius = reach * .68f,
        )
        onDrawBehind {
            drawRect(base)
            drawRect(glow)
            drawRect(vignette)
        }
    }

private val PearlTop = Color(0xD6EDEFF4)
private val PearlBottom = Color(0xD6DADEE6)
private val CanvasTop = Color(0xF20B0C10)
private val CanvasBottom = Color(0xF213151B)

/** Directional mirror edge: lit along the top-left only, gone by the middle of the diagonal. */
fun Modifier.biliRimHighlight(
    rim: Color,
    radius: Dp,
    strokeWidth: Dp = 1.dp,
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
        0.18f to rim.copy(alpha = rim.alpha * 0.45f),
        0.52f to rim.copy(alpha = 0f),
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
    clipContent: Boolean = true,
    onClick: () -> Unit,
): Modifier {
    val feedback = rememberBiliFeedback()
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val target = if (clipContent) clip(RoundedCornerShape(radius)) else this
    return target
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

/** Neutral rotating arc spinner (cheap Canvas, no indeterminate jank). */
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
            brush = Brush.sweepGradient(listOf(Color.Transparent, palette.primaryInk)),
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
    container: Color = BiliMediaColors.CoverTag,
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

@Composable
internal fun RowScope.AccountBadges(user: UserProfile) {
    val palette = LocalBiliPalette.current
    if (user.level > 0) {
        BiliPill("LV${user.level}", Modifier.padding(start = 8.dp), palette.controlFill, palette.secondaryInk)
    }
    if (user.isVip) {
        BiliPill(user.vipLabel.ifBlank { "大会员" }, Modifier.padding(start = 6.dp), palette.selectFill, palette.secondaryInk)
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
    /** Tabs that sit straight on a bar: only the selected one has a plate. */
    quiet: Boolean = false,
) {
    val palette = LocalBiliPalette.current
    val fill = if (selected) palette.selectFill else if (quiet) Color.Transparent else palette.controlFill
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = if (quiet) 80.dp else 72.dp, minHeight = minHeight)
            .background(fill, RoundedCornerShape(BiliTokens.PillRadius))
            .semantics { if (option) this.selected = selected }
            .biliClickable(
                radius = BiliTokens.PillRadius,
                cue = BiliCue.Select,
                role = if (option) Role.Tab else Role.Button,
                // The tab owns its entire rectangle, including the corners outside the painted pill.
                clipContent = !quiet,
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
