package dev.lethewind.bilispace.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.Text
import dev.lethewind.bilispace.R
import dev.lethewind.bilispace.model.MainNavTab

// =====================================================================================
// Empty / login-required states. The action must stay reachable in the shortest window.
// =====================================================================================

@Composable
internal fun EmptyState(
    @DrawableRes icon: Int,
    title: String,
    hint: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    val palette = LocalBiliPalette.current
    CenteredState(
        icon = icon, iconTint = palette.secondaryInk, halo = SolidColor(palette.controlFill),
        title = title, hint = hint,
    ) {
        BiliTextButton(text = actionLabel, icon = R.drawable.ic_bili_refresh, primary = false, onClick = onAction)
    }
}

/** The banner above says why. This only must not claim that the list is empty. */
@Composable
internal fun LoadFailedState(onRetry: () -> Unit) = EmptyState(
    icon = R.drawable.ic_bili_warning,
    title = "内容没有加载出来",
    hint = "请检查网络后重试",
    actionLabel = "重试",
    onAction = onRetry,
)

@Composable
internal fun LoginRequiredState(tab: MainNavTab, onLogin: () -> Unit) {
    val palette = LocalBiliPalette.current
    val dynamic = tab == MainNavTab.DYNAMIC
    CenteredState(
        icon = R.drawable.ic_bili_qr,
        iconTint = palette.blue,
        halo = Brush.radialGradient(listOf(palette.blue.copy(alpha = 0.35f), palette.blue.copy(alpha = 0.05f))),
        title = if (dynamic) "登录后查看关注动态" else "登录后同步历史与收藏",
        hint = if (dynamic) "推荐网页登录：短信验证码即可，全程不用摘头显"
            else "观看进度、稍后再看与收藏夹将与手机、电脑端实时同步",
    ) {
        BiliTextButton(text = "登录哔哩哔哩", icon = R.drawable.ic_bili_qr, accent = palette.pink, onClick = onLogin)
    }
}

@Composable
private fun CenteredState(
    @DrawableRes icon: Int,
    iconTint: Color,
    halo: Brush,
    title: String,
    hint: String,
    action: @Composable () -> Unit,
) {
    val palette = LocalBiliPalette.current
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val compact = maxHeight < 340.dp
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .biliThemedGlass(fill = palette.cardSurface, radius = BiliTokens.WindowRadius)
                // Large font scales can still exceed the slot. Scroll instead of cutting off the button.
                .verticalScroll(rememberScrollState())
                .padding(horizontal = if (compact) 24.dp else 40.dp, vertical = if (compact) 14.dp else 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier.size(if (compact) 48.dp else 84.dp).clip(CircleShape).background(halo),
                contentAlignment = Alignment.Center,
            ) {
                BiliIcon(icon, tint = iconTint, size = if (compact) 24.dp else 38.dp)
            }
            Spacer(Modifier.height(if (compact) 8.dp else 18.dp))
            Text(
                text = title, style = if (compact) BiliType.subtitle() else BiliType.title(),
                color = palette.primaryInk, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(if (compact) 2.dp else 8.dp))
            Text(
                text = hint, style = if (compact) BiliType.meta() else BiliType.body(),
                color = palette.tertiaryInk, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(if (compact) 12.dp else BiliTokens.GapSection))
            action()
        }
    }
}
