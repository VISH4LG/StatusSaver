package com.vish.statussaver

import android.content.ContentValues
import android.content.ContentResolver
import android.provider.MediaStore
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONTokener
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal fun reelCode(text: String) =
    Regex("""(?i)(?<![\w./-])https://(?:(?:www|m)\.)?instagram\.com/(?:reels?)/([a-z0-9_-]{5,40})(?=[/?#\s]|$)""")
        .find(text)?.groupValues?.get(1)

@Composable
internal fun ReelDialog(shared: String, close: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var link by rememberSaveable { mutableStateOf(shared) }
    var busy by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf("") }
    val code = reelCode(link)
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("Save Instagram Reel") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Paste a public Reel link or share it from Instagram. Save only videos you have permission to download.")
                OutlinedTextField(value = link, onValueChange = { link = it; message = "" },
                    enabled = !busy, label = { Text("Reel link") }, maxLines = 3,
                    isError = link.isNotBlank() && code == null)
                if (link.isNotBlank() && code == null) Text("Use an instagram.com/reel/ link.")
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (message.isNotEmpty()) Text(message)
            }
        },
        confirmButton = {
            TextButton(enabled = code != null && !busy, onClick = {
                if (code != null) {
                    busy = true
                    message = "Finding video…"
                    scope.launch {
                        try {
                            val video = withContext(Dispatchers.IO) { resolveVideo(code) }
                            if (video == null) {
                                message = "Instagram didn’t provide a public video. Try Download in Instagram’s Share menu."
                            } else {
                                message = "Downloading…"
                                withContext(Dispatchers.IO) { saveReel(resolver, code, video) }
                                message = "Saved to Movies/StatusSaver"
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            message = "Couldn’t save the Reel. Check your connection and free space, then retry."
                        } finally { busy = false }
                    }
                }
            }) { Text("Download") }
        },
        dismissButton = { TextButton(onClick = close, enabled = !busy) { Text("Close") } }
    )
}

private fun <T> request(url: URL, read: (HttpsURLConnection) -> T): T {
    val connection = url.openConnection() as HttpsURLConnection
    return try {
        connection.connectTimeout = 10000
        connection.readTimeout = 20000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
        check(connection.responseCode == 200)
        read(connection)
    } finally { connection.disconnect() }
}

internal fun mediaUrl(html: String): URL? {
    val meta = Regex("""<meta\b[^>]*\bproperty=["']og:video(?::url|:secure_url)?["'][^>]*>""", RegexOption.IGNORE_CASE)
        .find(html)?.value?.let { Regex("""content=["']([^"']+)""").find(it)?.groupValues?.get(1) }
    val quote = '"'.toString()
    val normalized = html.replace("\\\"", quote)
    val json = Regex(""""(?:video_url|video_versions"\s*:\s*\[\s*\{[^{}]*?"url)"\s*:\s*("[^"]+")""")
        .find(normalized)?.groupValues?.get(1)
    val raw = meta ?: json?.let { runCatching { JSONTokener(it).nextValue() as? String }.getOrNull() } ?: return null
    val url = runCatching { java.net.URI(raw.replace("&amp;", "&")).toURL() }.getOrNull() ?: return null
    return url.takeIf { it.protocol == "https" && it.userInfo == null && it.port in listOf(-1, 443) &&
        (it.host.endsWith(".cdninstagram.com") || it.host.endsWith(".fbcdn.net")) }
}

private fun resolveVideo(code: String): URL? {
    var reachedPage = false
    for (suffix in listOf("embed/", "")) {
        try {
            val html = request(URL("https://www.instagram.com/reel/$code/$suffix")) { conn ->
                conn.inputStream.bufferedReader().use { reader ->
                    val buffer = CharArray(8192)
                    buildString {
                        while (length < 6_000_000) {
                            val count = reader.read(buffer)
                            if (count < 0) break
                            append(String(buffer, 0, count))
                        }
                    }
                }
            }
            reachedPage = true
            mediaUrl(html)?.let { return it }
        } catch (_: java.io.IOException) {
            continue
        } catch (_: IllegalStateException) {
            continue
        }
    }
    check(reachedPage)
    return null
}

private suspend fun saveReel(resolver: ContentResolver, code: String, url: URL) {
    val job = currentCoroutineContext()
    request(url) { conn ->
        conn.inputStream.buffered().use { input ->
            val header = ByteArray(12)
            java.io.DataInputStream(input).readFully(header)
            check(String(header, 4, 4, Charsets.US_ASCII) == "ftyp")
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "Reel_$code.mp4")
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/StatusSaver")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            job.ensureActive()
            val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
            try {
                checkNotNull(resolver.openOutputStream(uri)).use { output ->
                    output.write(header)
                    val buffer = ByteArray(65536)
                    var total = header.size.toLong()
                    while (true) {
                        job.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        total += n
                    }
                    check(total > 12 && (conn.contentLengthLong < 0 || total == conn.contentLengthLong))
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                check(resolver.update(uri, values, null, null) == 1)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        }
    }
}
