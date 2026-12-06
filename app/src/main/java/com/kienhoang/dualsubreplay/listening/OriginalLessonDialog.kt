package com.kienhoang.dualsubreplay.listening

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.Html
import android.text.style.ImageSpan
import android.text.style.URLSpan
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Group lengths from the author's public course contents, in original numbered order. */
private val ltwfGroupLengths = listOf(
    listOf(4,4,3,4,4,5,3,4), listOf(3,3,4,3,5,4,4,4),
    listOf(4,4,4,4,4,3,4,4), listOf(4,3,3,4,4,4,4,4),
    listOf(4,4,4,4,4,3,4,4), listOf(4,4,4,4,4,4,3,3),
    listOf(4,4,5,3,3,4,4,4), listOf(4,3,5,4,4,4,4,3),
    listOf(4,3,4,4,3,4,4,4), listOf(4,4,4,4,4,3,4,4),
    listOf(4,3,4,3,4,4,4,4), listOf(3,4,4,4,4,4,4,4)
)
internal fun ltwfGroupForRecord(id: String): String? {
    if (!id.startsWith("original:ltwf-l-")) return null
    val parts = id.removePrefix("original:ltwf-l-").split('-')
    val lesson = parts.getOrNull(0)?.toIntOrNull() ?: return null
    val number = parts.getOrNull(1)?.toIntOrNull() ?: return null
    if (parts.size != 2 || number < 1) return null
    var end = 0
    val groups = ltwfGroupLengths.getOrNull(lesson - 1) ?: return null
    groups.forEachIndexed { index, count ->
        end += count
        if (number <= end) return lesson.toString() + ('A' + index)
    }
    return null
}

private fun trustedOriginal(uri: Uri): Boolean =
    uri.scheme == "https" && uri.host in setOf("learnthesewordsfirst.com", "www.learnthesewordsfirst.com") &&
        uri.userInfo == null && (uri.port == -1 || uri.port == 443)

/** Personal offline resource cache. No original page or image is uploaded or bundled in the APK. */
internal class OriginalLessonCache(context: Context) {
    private val dir = File(context.noBackupFilesDir, "ltwf-web-cache-v1").apply { mkdirs() }
    private fun mime(uri: Uri): String? = when (uri.path?.substringAfterLast('.', "")?.lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "css" -> "text/css"
        "js" -> "application/javascript"
        "html", "htm" -> "text/html"
        else -> if (uri.path == "/") "text/html" else null
    }
    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        if (request.method != "GET") return null
        return load(request.url)
    }
    fun load(uri: Uri): WebResourceResponse? {
        if (!trustedOriginal(uri)) return null
        val type = mime(uri) ?: return null
        val key = MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val file = File(dir, key)
        fun response() = WebResourceResponse(type, if (type.startsWith("image/")) null else "UTF-8", file.inputStream())
        if (file.isFile && file.length() in 1..2_000_000L) return runCatching { response() }.getOrNull()
        return runCatching {
            val conn = URL(uri.toString()).openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 10000
                conn.readTimeout = 15000
                if (conn.responseCode != 200) return@runCatching null
                val actualType = conn.contentType.orEmpty().substringBefore(';').trim().lowercase()
                if (type.startsWith("image/") && actualType != type) return@runCatching null
                if (type == "text/html" && actualType != "text/html") return@runCatching null
                val bytes = conn.inputStream.use { input ->
                    val buffer = java.io.ByteArrayOutputStream()
                    val block = ByteArray(8192)
                    while (true) {
                        val n = input.read(block)
                        if (n < 0) break
                        if (buffer.size() + n > 2_000_000) return@runCatching null
                        buffer.write(block, 0, n)
                    }
                    buffer.toByteArray()
                }
                if (bytes.isEmpty()) return@runCatching null
                synchronized(cacheLock) {
                    if (!file.exists() && dir.usableSpace > 128L * 1024 * 1024) {
                        val temp = File.createTempFile("ltwf-", ".tmp", dir)
                        try { temp.writeBytes(bytes); temp.renameTo(file) } finally { temp.delete() }
                    }
                }
                WebResourceResponse(type, if (type.startsWith("image/")) null else "UTF-8", bytes.inputStream())
            } finally { conn.disconnect() }
        }.getOrNull()
    }
    fun stored(uri: Uri): Boolean {
        if (!trustedOriginal(uri) || mime(uri) == null) return false
        val key = MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return File(dir, key).let { it.isFile && it.length() in 1..2_000_000L }
    }
    /** Fetch the actual page and statically referenced same-origin images, scripts and styles. */
    fun downloadGroup(group: String): Boolean {
        val page = URL(LTWF_SITE + "Lesson-" + group + ".html")
        val address = Uri.parse(page.toString())
        val html = load(address)?.data?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: return false
        val refs = Regex("""(?i)(?:src|href)\s*=\s*["']([^"']+)["']""").findAll(html)
            .mapNotNull { m -> runCatching { Uri.parse(URL(page, m.groupValues[1]).toString()) }.getOrNull() }
            .filter { trustedOriginal(it) && mime(it)?.let { type -> type.startsWith("image/") || type in setOf("text/css", "application/javascript") } == true }
            .distinct().toList()
        var complete = stored(address)
        for (uri in refs) {
            if (Thread.currentThread().isInterrupted) return false
            if (!stored(uri)) load(uri)?.data?.close()
            if (!stored(uri)) complete = false
        }
        return complete
    }
    companion object { private val cacheLock = Any() }
}

/** Resolve images from the real group HTML, not guesses based on English spelling. */
private fun OriginalLessonCache.wordIllustrations(cardId: String): List<Bitmap> {
    val group = ltwfGroupForRecord(cardId) ?: return emptyList()
    val number = cardId.removePrefix("original:ltwf-l-")
    val page = URL(LTWF_SITE + "Lesson-" + group + ".html")
    val html = load(Uri.parse(page.toString()))?.data?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: return emptyList()
    val body = Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY)
    val start = body.toString().indexOf(number + ".")
    if (start < 0) return emptyList()
    val parts = number.split('-')
    val nextNumber = parts[0] + "-" + ((parts[1].toIntOrNull() ?: return emptyList()) + 1).toString().padStart(2, '0') + "."
    val end = body.toString().indexOf(nextNumber, start + number.length).takeIf { it >= 0 } ?: body.length
    val images = body.getSpans(start, end, ImageSpan::class.java).mapNotNull { span ->
        val source = span.source ?: return@mapNotNull null
        runCatching { Uri.parse(URL(page, source).toString()) }.getOrNull()
    }.filter { uri -> trustedOriginal(uri) && uri.path.orEmpty().substringAfterLast('/').startsWith("Word-") }
        .distinct().take(6)
    return images.mapNotNull { uri ->
        runCatching {
            val bytes = load(uri)?.data?.use { it.readBytes() } ?: return@runCatching null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }
}

@Composable
internal fun OriginalWordIllustrations(cardId: String) {
    val context = LocalContext.current.applicationContext
    val cache = remember(context) { OriginalLessonCache(context) }
    val pictures by produceState<List<Bitmap>?>(null, cardId) {
        value = null
        value = withContext(Dispatchers.IO) { runCatching { cache.wordIllustrations(cardId) }.getOrDefault(emptyList()) }
    }
    if (pictures == null) Text("Loading original illustrations…", style = MaterialTheme.typography.labelSmall)
    pictures.orEmpty().forEachIndexed { index, bitmap ->
        Image(bitmap.asImageBitmap(), contentDescription = "Original illustration " + (index + 1),
            modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp))
    }
}


@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun OriginalLessonDialog(group: String?, onClose: () -> Unit) {
    val context = LocalContext.current
    val cache = remember(context) { OriginalLessonCache(context.applicationContext) }
    val start = if (group == null) LTWF_SITE else LTWF_SITE + "Lesson-" + group + ".html"
    var web by remember { mutableStateOf<WebView?>(null) }
    var error by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(8.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    Text("Original lesson " + group.orEmpty(), modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onClose) { Text("Return to study") }
                }
                Text("David Bullock · Learn These Words First · original questions and illustrations", style = MaterialTheme.typography.labelSmall)
                Row {
                    TextButton(onClick = { web?.goBack() }) { Text("Back") }
                    TextButton(onClick = { error = false; web?.reload() }) { Text("Reload") }
                    TextButton(onClick = { error = false; web?.loadUrl(start) }) { Text("Group") }
                }
                if (error) Text("Page unavailable. Previously downloaded resources are kept.", color = MaterialTheme.colorScheme.error)
                AndroidView(modifier = Modifier.weight(1f).fillMaxWidth(), factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true // Original quiz uses JavaScript and cookies.
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.cacheMode = android.webkit.WebSettings.LOAD_CACHE_ELSE_NETWORK
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                !trustedOriginal(request.url)
                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                                if (trustedOriginal(request.url)) cache.intercept(request)
                                else WebResourceResponse("text/plain", "UTF-8", ByteArray(0).inputStream())
                            override fun onReceivedError(view: WebView, request: WebResourceRequest, failure: android.webkit.WebResourceError) {
                                if (request.isForMainFrame) error = true
                            }
                        }
                        loadUrl(start)
                        web = this
                    }
                }, update = {})
            }
        }
    }
    DisposableEffect(Unit) { onDispose { web?.stopLoading(); web?.destroy() } }
}
