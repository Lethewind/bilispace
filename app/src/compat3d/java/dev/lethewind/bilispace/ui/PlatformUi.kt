package dev.lethewind.bilispace.ui

import android.view.WindowManager.LayoutParams
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties

internal const val hasPicoSpaceWindowAttributes = false
internal fun usesSystemHover() = false
internal fun Modifier.biliSpatialHover(enabled: Boolean) = this

internal object PlatformTypography {
    val titleLarge = TextStyle.Default
    val titleMedium = TextStyle.Default
    val bodyLargeMultiline = TextStyle.Default
    val labelMedium = TextStyle.Default
}
internal val platformTypography = PlatformTypography

@Composable
fun BiliSpatialTheme(
    appearanceMode: UiAppearanceMode = UiAppearanceMode.DARK,
    content: @Composable () -> Unit,
) {
    val palette = BiliSpatialPalettes.of(appearanceMode, isBiliSystemInDarkTheme())
    CompositionLocalProvider(
        LocalBiliPalette provides palette,
        LocalBiliAppearance provides appearanceMode,
        LocalIndication provides SilentIndication,
        content = { BiliShimmerHost(content) },
    )
}

private object RightOfPlayer : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ) = IntOffset(anchorBounds.right, anchorBounds.center.y - popupContentSize.height / 2)
}

@Composable
internal fun CompanionWindow(onBack: (() -> Unit)?, content: @Composable () -> Unit) {
    // Let a tap in the player go directly to its window, even while editing a comment.
    val flags = LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_LAYOUT_NO_LIMITS or
        (if (onBack == null) LayoutParams.FLAG_NOT_FOCUSABLE else 0)
    Popup(
        popupPositionProvider = RightOfPlayer,
        onDismissRequest = onBack,
        properties = PopupProperties(flags = flags, dismissOnClickOutside = false),
        content = content,
    )
}

class BiliFeedback internal constructor(private val view: android.view.View) {
    operator fun invoke(cue: BiliCue = BiliCue.Click) {
        view.playSoundEffect(android.view.SoundEffectConstants.CLICK)
    }
}

@Composable
fun rememberBiliFeedback(): BiliFeedback {
    val view = LocalView.current
    return remember(view) { BiliFeedback(view) }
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
    BasicText(text, modifier, style.copy(color = color, textAlign = textAlign),
        overflow = overflow, softWrap = softWrap, maxLines = maxLines, minLines = minLines)
}

@Composable
fun BiliIcon(
    @DrawableRes res: Int,
    modifier: Modifier = Modifier,
    tint: Color = LocalBiliPalette.current.primaryInk,
    size: Dp = BiliTokens.IconSize,
    contentDescription: String? = null,
) {
    Image(painterResource(res), contentDescription, modifier.size(size), colorFilter = ColorFilter.tint(tint))
}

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
    val glyph = when {
        !enabled -> palette.tertiaryInk
        contentColor != null -> contentColor
        active -> accent
        else -> palette.primaryInk
    }
    Box(
        modifier.size(BiliTokens.HitMin)
            .background(if (active) palette.selectFill else palette.buttonFill(container), CircleShape)
            .biliClickable(BiliTokens.PillRadius, enabled, cue, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        BiliIcon(icon, Modifier.graphicsLayer { rotationZ = iconRotation?.invoke() ?: 0f },
            glyph, iconSize, contentDescription)
    }
}

@Composable
internal fun BiliSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val palette = LocalBiliPalette.current
    Box(
        modifier.size(56.dp).toggleable(checked, enabled, Role.Switch, onValueChange = onCheckedChange),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(32.dp, 20.dp).clip(CircleShape)
            .background(if (checked) Color(0xFFC94A74) else palette.switchUncheckedTrack).padding(2.dp)) {
            Box(Modifier.align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                .size(16.dp).background(Color.White, CircleShape))
        }
    }
}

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
    val contentColor = when {
        !enabled -> palette.tertiaryInk
        primary -> palette.onAccent
        else -> palette.primaryInk
    }
    Row(
        modifier.defaultMinSize(BiliTokens.ButtonMinWidth, BiliTokens.HitMin)
            .background(if (primary && enabled) palette.buttonFill(accent) else palette.controlFill, CircleShape)
            .biliClickable(BiliTokens.PillRadius, enabled, cue, onClick = onClick)
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) BiliIcon(icon, tint = contentColor, size = 20.dp)
        Text(text, style = BiliType.body().copy(fontWeight = FontWeight.SemiBold), color = contentColor, maxLines = 1)
    }
}
