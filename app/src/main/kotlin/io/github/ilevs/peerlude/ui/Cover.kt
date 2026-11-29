package io.github.ilevs.peerlude.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

private const val MEMORY_COVERS = 100

private val coverClient = OkHttpClient()

// Decoded covers, so a row scrolled back shows its art at once.
private val memory = LruCache<String, ImageBitmap>(MEMORY_COVERS)

/** Album art from [url]; a blank square while it loads or when there is none. */
@Composable
fun Cover(
    url: String,
    modifier: Modifier = Modifier,
) {
    val image by coverImage(url)
    Box(modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
        image?.let {
            Image(
                bitmap = it,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** The cover at [url], from memory, the disk or the network; null while it loads, or without one. */
@Composable
internal fun coverImage(url: String?): State<ImageBitmap?> {
    val dir = File(LocalContext.current.cacheDir, "covers")
    return produceState(url?.let { memory[it] }, url) {
        // Not the kept value: it is the last url's cover when this one replaces it (ilia, v0.1.51).
        value = url?.let { memory[it] }
        if (url == null || value != null) return@produceState
        value = withContext(Dispatchers.IO) { runCatching { loadCover(url, dir) }.getOrNull() }
        value?.let { memory.put(url, it) }
    }
}

// Covers stay on disk, in the cache the system may clear, so they also show without a network.
private fun loadCover(
    url: String,
    dir: File,
): ImageBitmap? {
    val file = File(dir, url.replace(Regex("\\W"), "_"))
    if (!file.exists()) {
        coverClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
            val bytes = response.body?.takeIf { response.isSuccessful }?.bytes() ?: return null
            dir.mkdirs()
            // Written aside and renamed, so a download cut short never leaves half a cover.
            val part = File(dir, "${file.name}.part")
            part.writeBytes(bytes)
            part.renameTo(file)
        }
    }
    return BitmapFactory.decodeFile(file.path)?.asImageBitmap()
}
