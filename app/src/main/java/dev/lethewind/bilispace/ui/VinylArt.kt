package dev.lethewind.bilispace.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

// =====================================================================================
//  One vinyl record for the shelf, the mini player and the ambient turntable.
//  The grooves belong to the disc and may rotate. The sheen belongs to the room and never does.
// =====================================================================================

private const val GrooveStart = 0.40f
private const val GrooveEnd = 0.965f
private const val GrooveCount = 38

/** Lacquer, fine concentric grooves with darker track gaps, and the pressed outer edge. */
internal fun Modifier.vinylGrooves(): Modifier = drawWithCache {
    val radius = size.minDimension / 2f
    val center = Offset(size.width / 2f, size.height / 2f)
    val lacquer = Brush.radialGradient(
        0f to Color(0xFF2A2C32), 0.4f to Color(0xFF1C1E22), 0.8f to Color(0xFF141519), 1f to Color(0xFF1D1F24),
        center = center, radius = radius.coerceAtLeast(1f),
    )
    val hair = Stroke((radius * 0.006f).coerceIn(0.6f, 1.6f))
    val gap = Stroke((radius * 0.012f).coerceIn(1f, 3f))
    onDrawBehind {
        drawCircle(lacquer, radius, center)
        for (i in 0 until GrooveCount) {
            val r = radius * (GrooveStart + (GrooveEnd - GrooveStart) * i / (GrooveCount - 1))
            if (i % 9 == 8) drawCircle(Color(0x73000000), r, center, style = gap)
            else drawCircle(Color.White.copy(alpha = if (i % 3 == 0) .10f else .05f), r, center, style = hair)
        }
        drawCircle(Color.White.copy(alpha = .30f), radius - hair.width, center, style = Stroke(hair.width * 1.4f))
    }
}

/** Two opposed light cones across the grooved band, as a lamp up-left would leave them. */
internal fun Modifier.vinylSheen(strength: Float = 1f): Modifier = drawWithCache {
    val radius = size.minDimension / 2f
    val center = Offset(size.width / 2f, size.height / 2f)
    fun white(alpha: Float) = Color.White.copy(alpha = alpha * strength)
    // Sweep starts at three o'clock and runs clockwise.
    val cones = Brush.sweepGradient(
        0f to white(.02f), 0.06f to white(.04f), 0.125f to white(.24f), 0.19f to white(.04f), 0.27f to white(0f),
        0.52f to white(0f), 0.57f to white(.05f), 0.625f to white(.28f), 0.68f to white(.05f), 0.76f to white(0f),
        // A fainter second lamp, so the exposed half of a shelved record catches light at both ends.
        0.84f to white(.02f), 0.89f to white(.15f), 0.94f to white(.03f), 1f to white(.02f),
        center = center,
    )
    val band = Stroke(radius * (GrooveEnd - GrooveStart))
    onDrawBehind { drawCircle(cones, radius * (GrooveStart + GrooveEnd) / 2f, center, style = band) }
}

/** Uncoated paper label with a single brand dot and the spindle hole. */
internal fun Modifier.vinylPaperLabel(): Modifier = drawWithCache {
    val radius = size.minDimension / 2f
    val center = Offset(size.width / 2f, size.height / 2f)
    val label = radius * .33f
    val paper = Brush.linearGradient(
        listOf(Color(0xFFD8D2C6), Color(0xFF9F988C)), center - Offset(label, label), center + Offset(label, label),
    )
    onDrawBehind {
        drawCircle(paper, label, center)
        drawCircle(Color(0x33000000), label * .8f, center, style = Stroke((radius * .006f).coerceAtLeast(.6f)))
        drawCircle(BiliSpatialPalettes.Pink, label * .13f, center + Offset(label * .52f, 0f))
        drawCircle(Color(0xFF0B0C10), label * .14f, center)
    }
}

/** Raking light over a printed sleeve: a soft diagonal streak, the spine crease and a lit top-left corner. */
internal fun Modifier.sleeveGloss(): Modifier = drawWithCache {
    val light = biliReflectionEnd(size)
    val streak = Brush.linearGradient(
        0f to Color.White.copy(alpha = .16f), 0.24f to Color.White.copy(alpha = .05f), 0.40f to Color.White.copy(alpha = .02f),
        0.405f to Color.White.copy(alpha = .11f), 0.54f to Color.White.copy(alpha = .03f), 0.545f to Color.Transparent,
        1f to Color.Transparent,
        start = Offset.Zero, end = light,
    )
    val spine = 9.dp.toPx().coerceAtMost(size.width)
    val crease = Brush.horizontalGradient(
        0f to Color.White.copy(alpha = .18f), 0.35f to Color.Black.copy(alpha = .28f), 0.6f to Color.White.copy(alpha = .10f),
        1f to Color.Transparent, endX = spine,
    )
    onDrawBehind {
        drawRect(streak)
        drawRect(crease, size = Size(spine, size.height))
    }
}
