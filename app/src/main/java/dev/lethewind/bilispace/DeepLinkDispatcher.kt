package dev.lethewind.bilispace

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal fun ComponentActivity.bindVideoDeepLinks(
    savedInstanceState: Bundle?,
    openLink: (VideoLink) -> Unit,
    resolver: DeepLinkResolver = DeepLinkResolver(),
) {
    var pending: Job? = null
    fun dispatch(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        pending?.cancel()
        val data = intent.dataString
        pending = lifecycleScope.launch {
            val link = resolver.resolve(data)
            ensureActive()
            if (link != null) openLink(link)
            else Toast.makeText(this@bindVideoDeepLinks, "无法打开视频链接", Toast.LENGTH_SHORT).show()
        }
    }

    addOnNewIntentListener { incoming ->
        setIntent(incoming)
        dispatch(incoming)
    }
    if (savedInstanceState == null) dispatch(intent)
}
