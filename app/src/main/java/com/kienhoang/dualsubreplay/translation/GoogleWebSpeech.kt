package com.kienhoang.dualsubreplay.translation

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/*
 * Online voice: the speech endpoint Google Translate's web page reads text aloud with. Like the
 * translation endpoints it needs no key but is not an official API, so callers fall back to the
 * phone's own voices whenever it fails. Every language uses it while Google translates subtitles
 * (owner decision 2026-10-19): many phones lack a voice for the language learned, Chinese above all,
 * and Google's voices sound natural. When no address answers, the phone speaks at once for a while.
 */

/** Addresses in the order they are tried; the one that last answered is tried first. */
internal enum class GoogleSpeechEndpoint(
    val url: String,
    val client: String,
) {
    API("https://translate.googleapis.com/translate_tts", "gtx"),
    WEB("https://translate.google.com/translate_tts", "tw-ob"),
    EXTENSION("https://clients5.google.com/translate_tts", "gtx"),
}

/** Google reads at most about 200 characters per request; longer text is left to the phone. */
internal const val MAX_GOOGLE_SPEECH_CHARS = 200

/** A spoken word is a few kilobytes of MP3; anything far larger is not speech. */
internal const val MAX_GOOGLE_SPEECH_BYTES = 512 * 1024
private const val GOOGLE_SPEECH_TIMEOUT_MS = 8_000L

/** A short connect timeout, so an unreachable address hands over to the next one quickly. */
private const val GOOGLE_SPEECH_CONNECT_TIMEOUT_MS = 3_000L

/**
 * Google's voice for a subtitle [language], or null when the phone's voices are used instead.
 * Simplified or mainland Chinese is read with Google's mainland voice, traditional or Taiwanese
 * Chinese with its Taiwanese voice; Hong Kong and Macau text is often Cantonese, so it stays with
 * the phone. Other languages use Google's voice of that language; Google answers a language it has
 * no voice for with an error, and the phone speaks instead.
 */
internal fun googleSpeechLanguage(language: String): String? {
    val locale = Locale.forLanguageTag(language.trim().replace('_', '-'))
    return when {
        locale.language.isBlank() || locale.language in setOf("und", "auto", "yue") -> null
        locale.language != "zh" && locale.language != "cmn" -> locale.language
        locale.country in setOf("HK", "MO") -> null
        locale.script == "Hant" || locale.country == "TW" -> "zh-TW"
        else -> "zh-CN"
    }
}

/** Whether [text] in [language] is spoken by Google's voice: only while Google translates subtitles (the default). */
internal fun speaksWithGoogle(
    text: String,
    language: String,
    engine: TranslationEngine,
): Boolean =
    engine == TranslationEngine.GOOGLE_WEB &&
        text.isNotBlank() &&
        text.trim().length <= MAX_GOOGLE_SPEECH_CHARS &&
        googleSpeechLanguage(language) != null

internal fun googleSpeechUrl(
    text: String,
    googleLanguage: String,
    endpoint: GoogleSpeechEndpoint = GoogleSpeechEndpoint.API,
): HttpUrl =
    endpoint.url
        .toHttpUrl()
        .newBuilder()
        .addQueryParameter("ie", "UTF-8")
        .addQueryParameter("client", endpoint.client)
        .addQueryParameter("tl", googleLanguage)
        .addQueryParameter("q", text.trim())
        .build()

/** Whether [bytes] start like an MP3 file: an ID3 tag or an MPEG audio frame. */
internal fun looksLikeMp3(bytes: ByteArray): Boolean =
    bytes.size >= 3 &&
        (
            (bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()) ||
                (bytes[0] == 0xFF.toByte() && (bytes[1].toInt() and 0xE0) == 0xE0)
        )

/** What one address answered: audio, an answer without audio (no voice for the text), or nothing (unreachable or refused). */
private sealed interface SpeechReply {
    class Audio(
        val bytes: ByteArray,
    ) : SpeechReply

    data class Failure(
        val reason: String,
        val unavailable: Boolean,
        val code: Int? = null,
        val retryAfter: String? = null,
    ) : SpeechReply
}

internal fun speechRetryAfterMs(header: String?, nowMs: Long): Long? {
    val value = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (value.all { it in '0'..'9' }) {
        val seconds = value.toLongOrNull() ?: return null
        return seconds.takeIf { it in 1..((Long.MAX_VALUE - nowMs) / 1000L) }?.times(1000L)
    }
    val date = runCatching {
        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    }.getOrNull() ?: return null
    return date.takeIf { it > nowMs }?.minus(nowMs)
}

internal data class SpeechCooldown(
    val reason: String,
    val untilMs: Long,
    val limited: Boolean = false,
    val serverDelay: Boolean = false,
) {
    fun remainingSeconds(nowMs: Long): Long = (untilMs - nowMs).coerceAtLeast(0L).let {
        it / 1000L + if (it % 1000L == 0L) 0 else 1
    }

    fun explanation(): String = when {
        limited -> "HTTP 429 · Google 限流，建议调长间隔"
        else -> reason
    } + if (serverDelay) " · 按服务端要求等待" else " · 本机保护暂停"
}

/**
 * Remembers, for every [GoogleWebSpeech] in the app, when no Google address answered, so the phone
 * speaks at once for [restMs] instead of waiting for Google on every word.
 */
internal class GoogleSpeechHealth(
    private val restMs: Long = GOOGLE_RECHECK_INTERVAL_MS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val pause = MutableStateFlow<SpeechCooldown?>(null)
    val cooldown = pause.asStateFlow()

    @Volatile var preferred = 0
        private set

    @Volatile private var memory: GoogleAddressMemory? = null

    /** Starts from the address [memory] kept before a restart, and keeps the next one that works there. */
    fun rememberIn(memory: GoogleAddressMemory) {
        if (this.memory != null) return
        this.memory = memory
        preferred = rememberedAddress(memory, GoogleSpeechEndpoint.entries)
    }

    fun activePause(): SpeechCooldown? = pause.value?.takeIf { it.untilMs > now() }
    fun isResting(): Boolean = activePause() != null

    @Synchronized fun markDown(reason: String = "", code: Int? = null, retryAfter: String? = null) {
        val start = now()
        val delay = speechRetryAfterMs(retryAfter, start)
        val previous = activePause()
        // An older request can finish after a 429. It must not cancel the newer pause.
        if (previous != null && (previous.limited || previous.serverDelay) && code != 429 && delay == null) return
        pause.value = SpeechCooldown(
            if (previous?.limited == true && code != 429) previous.reason else reason,
            maxOf(start + (delay ?: restMs), previous?.untilMs ?: 0L),
            limited = code == 429 || previous?.limited == true,
            serverDelay = delay != null || previous?.serverDelay == true,
        )
    }

    fun cooldownReason(): String = pause.value?.reason.orEmpty()

    @Synchronized fun markUp(endpoint: Int) {
        val previous = activePause()
        if (previous == null || (!previous.limited && !previous.serverDelay)) pause.value = null
        if (endpoint == preferred) return
        preferred = endpoint
        memory?.write(GoogleSpeechEndpoint.entries[endpoint].name)
    }

    companion object {
        val Shared = GoogleSpeechHealth()
    }
}

class GoogleWebSpeech internal constructor(
    private val client: OkHttpClient,
    private val health: GoogleSpeechHealth,
) {
    /** [addressMemory] keeps the address that last worked across restarts. */
    constructor(addressMemory: GoogleAddressMemory? = null) : this(
        OkHttpClient
            .Builder()
            .connectTimeout(GOOGLE_SPEECH_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(GOOGLE_SPEECH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(GOOGLE_SPEECH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build(),
        GoogleSpeechHealth.Shared.apply { addressMemory?.let(::rememberIn) },
    )

    /**
     * Writes Google's MP3 of [text] in [language] to [file], trying each address; false when Google has
     * no voice for it, or no address answered (then the next words skip Google for a while).
     */
    suspend fun record(text: String, language: String, file: File): Boolean =
        recordWithReason(text, language, file) {}

    internal suspend fun recordWithReason(
        text: String,
        language: String,
        file: File,
        onFailureReason: (String) -> Unit,
    ): Boolean {
        fun fail(reason: String): Boolean { onFailureReason(reason); return false }
        val googleLanguage = googleSpeechLanguage(language) ?: return fail("Google 不支持此语音语言")
        if (text.isBlank() || text.trim().length > MAX_GOOGLE_SPEECH_CHARS) return fail("语音片段为空或超过长度限制")

        val endpoints = GoogleSpeechEndpoint.entries
        var answered = false
        val failures = mutableListOf<String>()
        for (index in googleClientOrder(health.preferred, endpoints.size)) {
            health.activePause()?.let { return fail(it.explanation()) }
            val request =
                Request
                    .Builder()
                    .url(googleSpeechUrl(text, googleLanguage, endpoints[index]))
                    .get()
                    .build()
            when (val reply = download(request)) {
                is SpeechReply.Audio -> {
                    health.markUp(index)
                    val written = withContext(Dispatchers.IO) { runCatching { file.writeBytes(reply.bytes) }.isSuccess }
                    return if (written) true else fail("已收到音频，但写入本机文件失败")
                }
                is SpeechReply.Failure -> {
                    failures.add(reply.reason)
                    answered = answered || !reply.unavailable
                    // Respect explicit service throttling. Do not retry the same audio across hosts.
                    if (reply.code == 429 || (reply.code == 503 && reply.retryAfter != null)) {
                        health.markDown(reply.reason, reply.code, reply.retryAfter)
                        return fail(health.activePause()?.explanation() ?: reply.reason)
                    }
                }
            }
        }
        // An address that answered without audio has no voice for this text; that is not an outage.
        val reasons = failures.distinct().joinToString(" / ").ifBlank { "没有可用音频" }
        if (!answered) health.markDown(reasons)
        return fail(reasons)
    }

    private suspend fun download(request: Request): SpeechReply =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        error: IOException,
                    ) {
                        if (continuation.isActive) continuation.resume(SpeechReply.Failure(googleSpeechNetworkReason(error), true))
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        val reply = response.use(::readSpeechReply)
                        if (continuation.isActive) continuation.resume(reply)
                    }
                },
            )
        }

    private fun readSpeechReply(response: Response): SpeechReply {
        if (!response.isSuccessful) return SpeechReply.Failure(
            googleSpeechHttpReason(response.code), isBlockedGoogleStatus(response.code) || response.code >= 500,
            response.code, response.header("Retry-After"),
        )
        val stream = response.body?.byteStream() ?: return SpeechReply.Failure("Google 回传空音频", false)
        val bytes = try { readBytesWithLimit(stream) }
        catch (error: IOException) { return SpeechReply.Failure(googleSpeechNetworkReason(error), true) }
        return bytes?.takeIf(::looksLikeMp3)?.let(SpeechReply::Audio)
            ?: SpeechReply.Failure("Google 回传的不是可用 MP3", false)
    }
}

internal fun googleSpeechHttpReason(code: Int): String = when (code) {
    403 -> "HTTP 403：Google 拒绝请求"
    429 -> "HTTP 429：请求过于频繁"
    in 500..599 -> "HTTP $code：Google 服务异常"
    else -> "HTTP $code"
}

internal fun googleSpeechNetworkReason(error: IOException): String = when (error) {
    is java.net.UnknownHostException -> "DNS：找不到 Google 域名"
    is java.io.InterruptedIOException -> "连接或读取超时"
    is javax.net.ssl.SSLException -> "与 Google 的 TLS 连接失败"
    is java.net.ConnectException -> "无法连接 Google"
    else -> "下载时网络连接中断"
}

/** The whole of [input], or null once it passes [maxBytes]. */
internal fun readBytesWithLimit(
    input: InputStream,
    maxBytes: Int = MAX_GOOGLE_SPEECH_BYTES,
): ByteArray? {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) return output.toByteArray()
        if (output.size() + count > maxBytes) return null
        output.write(buffer, 0, count)
    }
}
