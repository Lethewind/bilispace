package dev.lethewind.bilispace.api

import dev.lethewind.bilispace.model.DanmakuItem
import org.json.JSONObject
import kotlin.math.abs

object HighEnergyCurve {
    private const val BUCKETS = 64

    fun fromPbp(data: JSONObject): List<Float> {
        val samples = data.optJSONObject("events")?.optJSONArray("default") ?: return emptyList()
        val size = samples.length()
        if (size == 0) return emptyList()
        val buckets = DoubleArray(BUCKETS)
        // On this integer timeline a sample spans BUCKETS ticks and a bucket spans size ticks.
        // Average by overlap so short arrays fill the timeline and invalid entries keep their slots.
        for (index in 0 until size) {
            val value = samples.optDouble(index, 0.0).takeIf { it.isFinite() && it > 0.0 } ?: 0.0
            var position = index.toLong() * BUCKETS
            val end = position + BUCKETS
            while (position < end) {
                val bucket = (position / size).toInt()
                val start = bucket.toLong() * size
                val next = minOf(end, start + size)
                val fraction = (next - position).toDouble() / (next - start)
                buckets[bucket] += (value - buckets[bucket]) * fraction
                position = next
            }
        }
        return smooth(buckets)
    }

    fun fromDanmaku(items: List<DanmakuItem>, durationMs: Long): List<Float> {
        if (durationMs <= 0 || items.isEmpty()) return emptyList()
        val buckets = DoubleArray(BUCKETS)
        for (item in items) {
            if (item.timeMs !in 0..durationMs) continue
            val index = (item.timeMs.toDouble() / durationMs * BUCKETS).toInt()
            buckets[index.coerceAtMost(BUCKETS - 1)]++
        }
        return smooth(buckets)
    }

    private fun smooth(buckets: DoubleArray): List<Float> {
        val sorted = buckets.sortedArrayDescending()
        if (sorted[0] == 0.0) return emptyList()
        // Limit a lone outlier without erasing the only activity in a sparse video.
        val cap = if (sorted[1] > 0.0) minOf(sorted[0], 2 * sorted[1]) else sorted[0]
        val smoothed = DoubleArray(BUCKETS) { i ->
            var sum = 0.0
            var weights = 0
            for (j in maxOf(0, i - 2)..minOf(buckets.lastIndex, i + 2)) {
                val weight = 3 - abs(j - i)
                sum += minOf(buckets[j], cap) / cap * weight
                weights += weight
            }
            sum / weights
        }
        val peak = smoothed.max()
        return smoothed.map { (it / peak).toFloat() }
    }
}
