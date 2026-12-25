package dev.lethewind.bilispace.ui

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import dev.lethewind.bilispace.model.BiliSpaceActions

data class BiliTextSegment(val text: String, val timestampSec: Int? = null, val bvid: String? = null)

// Consume URLs and entire colon-separated numbers first. An invalid hour or minute
// must never leave a shorter, clickable suffix. Chinese prose can touch a link.
private const val URL = """(?i:(?<![a-z0-9])(?:[a-z][a-z0-9+.-]*:)?//|www\.|(?<![a-z0-9.-])(?:[a-z0-9-]+\.)++[a-z]{2,}/)[^\s，。！？；、【】（）<>]+"""
private const val VIDEO_ID = "BV1[a-zA-Z0-9]{9}"
private const val TIME = "(?<![0-9][:：])[0-9]+(?:[:：][0-9]+)++"
private val token = Regex("$URL|(?<![a-zA-Z0-9])(?:($VIDEO_ID)|($TIME))(?![a-zA-Z0-9])")

private fun timestampSeconds(value: String): Int? {
    val fields = value.split(':', '：', limit = 4)
    if (fields.size !in 2..3 || fields.takeLast(2).any { it.length != 2 || it.toInt() > 59 }) return null
    val hours = if (fields.size == 3) fields.first().toIntOrNull() ?: return null else 0
    val seconds = hours * 3600L + fields[fields.size - 2].toInt() * 60 + fields.last().toInt()
    return seconds.takeIf { it <= Int.MAX_VALUE }?.toInt()
}

fun parseBiliTextLinks(text: String, maxDurationSec: Int = 0): List<BiliTextSegment> = buildList {
    var start = 0
    for (match in token.findAll(text)) {
        val value = match.value
        val segment = when {
            match.groups[1] != null -> BiliTextSegment(value, bvid = value)
            match.groups[2] != null -> {
                val sec = timestampSeconds(value) ?: continue
                if (maxDurationSec > 0 && sec > maxDurationSec) continue
                BiliTextSegment(value, timestampSec = sec)
            }
            else -> continue
        }
        if (match.range.first > start) add(BiliTextSegment(text.substring(start, match.range.first)))
        add(segment)
        start = match.range.last + 1
    }
    if (start < text.length) add(BiliTextSegment(text.substring(start)))
}

@Composable
internal fun BiliLinkifiedText(
    text: String,
    maxDurationSec: Int,
    actions: BiliSpaceActions,
    style: TextStyle,
    color: Color,
    prefix: String = "",
    maxLines: Int = Int.MAX_VALUE,
    clickableLinks: Boolean = true,
) {
    val blue = LocalBiliPalette.current.blueInk
    val segments = remember(text, maxDurationSec) { parseBiliTextLinks(text, maxDurationSec) }
    val annotated = remember(segments, prefix, blue, actions, clickableLinks) {
        val linkSpan = SpanStyle(color = blue, fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline)
        val links = TextLinkStyles(
            style = linkSpan,
            hoveredStyle = SpanStyle(background = blue.copy(alpha = .14f)),
        )
        buildAnnotatedString {
            append(prefix)
            for (segment in segments) {
                val sec = segment.timestampSec
                val bvid = segment.bvid
                if (sec == null && bvid == null) {
                    append(segment.text)
                } else if (!clickableLinks) {
                    withStyle(SpanStyle(color = blue, fontWeight = FontWeight.SemiBold)) { append(segment.text) }
                } else {
                    withLink(LinkAnnotation.Clickable(segment.text, links) {
                        if (sec != null) actions.jumpToTimestamp(sec * 1000L)
                        else if (bvid != null) actions.openVideoByBvid(bvid)
                    }) { append(segment.text) }
                }
            }
        }
    }
    BasicText(annotated, style = style.copy(color = color), maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}
