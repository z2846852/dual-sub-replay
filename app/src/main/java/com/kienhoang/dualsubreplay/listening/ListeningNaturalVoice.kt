package com.kienhoang.dualsubreplay.listening

import android.content.Context
import com.kienhoang.dualsubreplay.translation.GoogleWebSpeech
import com.kienhoang.dualsubreplay.translation.MAX_GOOGLE_SPEECH_CHARS
import com.kienhoang.dualsubreplay.translation.looksLikeMp3
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.security.MessageDigest

/**
 * The same Google Translate web voice used by the original Practice word card.
 *
 * A first listen requires the network; saved MP3 files can play offline afterwards. This is not
 * an official stable API; callers may offer Android TTS when unavailable.
 * The YouTube Practice sentence clip is different: that is recorded *real video audio* and cannot
 * be synthesized from an unrelated offline listening script.
 */
internal class ListeningNaturalVoice(context: Context) {
    private val folder = File(context.applicationContext.filesDir, "listening-natural-voice")
    private val google = GoogleWebSpeech()
    companion object {
        // Playback and the batch preloader share the files and must not race on *.part.
        private val downloadLock = Mutex()
    }

    fun cached(text: String): File? {
        if (text.isBlank()) return null
        val file = File(folder, filename(text))
        return file.takeIf(::validMp3)
    }

    private fun validMp3(file: File): Boolean = runCatching {
        if (!file.isFile || file.length() < 3) return@runCatching false
        file.inputStream().use { input ->
            val header = ByteArray(3)
            var offset = 0
            while (offset < header.size) {
                val n = input.read(header, offset, header.size - offset)
                if (n <= 0) return@use false
                offset += n
            }
            looksLikeMp3(header)
        }
    }.getOrDefault(false)

    private fun filename(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) } + ".mp3"

    suspend fun cachedOrDownload(text: String): File? {
        // A prefetch may hold the network mutex for seconds. A cached demonstration needs no lock.
        val file = withContext(Dispatchers.IO) { cached(text) } ?: cachedOrDownloadWithReason(text) {}
        if (file != null) PronunciationVoiceCache.available(text)
        return file
    }

    suspend fun cachedOrDownloadWithReason(
        text: String,
        onRequest: () -> Unit = {},
        onFailureReason: (String) -> Unit,
    ): File? = downloadLock.withLock {
        withContext(Dispatchers.IO) {
        fun fail(reason: String): File? { onFailureReason(reason); return null }
        if (text.isBlank() || text.length > MAX_GOOGLE_SPEECH_CHARS) return@withContext fail("片段为空或超过长度限制")
        val target = File(folder, filename(text))
        if (validMp3(target)) {
            target.setLastModified(System.currentTimeMillis())
            return@withContext target
        }
        if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory)
            return@withContext fail("无法建立本机音频目录")
        // Avoid creating files on a nearly full device. Existing audio is never deleted on a sync.
        if (folder.usableSpace < 128L * 1024 * 1024) return@withContext fail("本机可用空间不足 128 MB")
        val temp = File(folder, target.nameWithoutExtension + ".part")
        val ok = try {
            onRequest()
            google.recordWithReason(text, "en", temp, onFailureReason)
        } catch (cancelled: CancellationException) {
            temp.delete()
            throw cancelled
        } catch (_: Exception) {
            onFailureReason("保存音频时发生本机错误")
            false
        }
        if (!ok || !validMp3(temp)) {
            temp.delete()
            if (ok) onFailureReason("下载文件不是可用 MP3")
            return@withContext null
        }
        val saved = temp.renameTo(target)
        if (!saved) {
            temp.delete()
            return@withContext fail("音频已下载，但无法保存到本机")
        }
        target
        }
    }
}

