package dev.lethewind.bilispace.state

import android.content.Context
import androidx.core.content.edit
import kotlinx.serialization.json.Json

internal class SearchHistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("bilispace", Context.MODE_PRIVATE)
    private val key = "searchHistory"

    fun load(): List<String> = runCatching {
        normalize(Json.decodeFromString<List<String>>(prefs.getString(key, null) ?: "[]"))
    }.getOrDefault(emptyList())

    fun record(keyword: String) = save(listOf(keyword) + load())
    fun remove(keyword: String) = save(load() - keyword.trim())
    fun clear() = save(emptyList())

    private fun normalize(items: List<String>) =
        items.map(String::trim).filter(String::isNotEmpty).distinct().take(16)

    private fun save(items: List<String>) = normalize(items).also {
        prefs.edit { putString(key, Json.encodeToString(it)) }
    }
}
