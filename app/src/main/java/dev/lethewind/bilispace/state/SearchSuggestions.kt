package dev.lethewind.bilispace.state

import kotlinx.coroutines.*

internal class SearchSuggestions(
    private val scope: CoroutineScope,
    private val fetch: suspend (String) -> List<String>,
    private val publish: (List<String>) -> Unit,
) {
    private var job: Job? = null

    fun cancel() = job?.cancel() ?: Unit

    fun update(query: String) {
        cancel()
        publish(emptyList())
        if (query.isBlank()) return
        job = scope.launch {
            delay(250)
            try {
                val items = fetch(query.trim())
                ensureActive()
                publish(items)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                diagnostic("suggest", e)
            }
        }
    }
}
