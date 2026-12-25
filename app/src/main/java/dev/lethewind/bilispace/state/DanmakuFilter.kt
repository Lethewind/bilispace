package dev.lethewind.bilispace.state

import dev.lethewind.bilispace.model.DanmakuItem
import dev.lethewind.bilispace.model.DanmakuMode
import dev.lethewind.bilispace.model.DanmakuSettings

fun filterDanmaku(items: List<DanmakuItem>, settings: DanmakuSettings): List<DanmakuItem> {
    val keywords = settings.blockKeywords.map(String::trim).filter(String::isNotEmpty)
    if (settings.showTop && settings.showBottom && settings.showColor && keywords.isEmpty()) return items
    return items.filter { item ->
        (settings.showTop || item.mode != DanmakuMode.TOP) &&
            (settings.showBottom || item.mode != DanmakuMode.BOTTOM) &&
            (settings.showColor || (item.colorRgb and 0xffffff) == 0xffffff) &&
            keywords.none { item.text.contains(it, ignoreCase = true) }
    }
}
