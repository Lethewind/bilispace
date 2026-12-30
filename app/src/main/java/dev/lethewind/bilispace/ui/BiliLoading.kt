package dev.lethewind.bilispace.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** One shared sweep. Pass it to every block of a skeleton so they move together. */
@Stable
class BiliShimmer internal constructor(
    internal val progress: State<Float>,
    internal val base: Color,
    internal val highlight: Color,
)

// The outermost theme owns the clock. Nested themes and lazy subcompositions inherit it.
private class ShimmerClock : State<Float> {
    var subscribers by mutableIntStateOf(0)
    var animation by mutableStateOf<State<Float>?>(null)
    override val value: Float get() = animation?.value ?: 0f
}

private val LocalShimmerClock = staticCompositionLocalOf<ShimmerClock?> { null }

@Composable
internal fun BiliShimmerHost(content: @Composable () -> Unit) {
    if (LocalShimmerClock.current != null) {
        content()
        return
    }
    val clock = remember { ShimmerClock() }
    ShimmerDriver(clock)
    CompositionLocalProvider(LocalShimmerClock provides clock, content = content)
}

@Composable
private fun ShimmerDriver(clock: ShimmerClock) {
    if (clock.subscribers == 0) return
    val progress = rememberInfiniteTransition(label = "bili-shimmer").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(BiliMotion.ShimmerMs, easing = LinearEasing), RepeatMode.Restart),
        label = "bili-shimmer-progress",
    )
    DisposableEffect(clock, progress) {
        clock.animation = progress
        onDispose { clock.animation = null }
    }
}

@Composable
fun rememberBiliShimmer(): BiliShimmer {
    val palette = LocalBiliPalette.current
    val clock = LocalShimmerClock.current ?: remember { ShimmerClock() }
    DisposableEffect(clock) {
        clock.subscribers++
        onDispose { clock.subscribers-- }
    }
    return remember(clock, palette) { BiliShimmer(clock, palette.skeletonBase, palette.skeletonHighlight) }
}

/** The gradient is built once per size and slid across, so a frame costs one draw and no allocation. */
fun Modifier.biliShimmer(shimmer: BiliShimmer): Modifier = drawWithCache {
    val band = maxOf(size.width, 160.dp.toPx())
    val brush = Brush.linearGradient(
        listOf(shimmer.base, shimmer.highlight, shimmer.base),
        start = Offset.Zero, end = Offset(band, band * .25f),
    )
    onDrawBehind {
        val x = -band + (size.width + band) * shimmer.progress.value
        translate(left = x) { drawRect(brush, topLeft = Offset(-x, 0f), size = size) }
    }
}

@Composable
internal fun SkeletonBar(shimmer: BiliShimmer, widthFraction: Float, height: Dp) {
    Box(Modifier.fillMaxWidth(widthFraction).height(height).clip(RoundedCornerShape(6.dp)).biliShimmer(shimmer))
}
