package com.kienhoang.dualsubreplay.listening

import android.content.Context
import android.util.AtomicFile
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal const val PRONUNCIATION_POOL_SIZE = 362
internal const val POOL_SIZE = PRONUNCIATION_POOL_SIZE
internal const val SAMPLE_RATE = 16000
private const val CHUNK_SIZE = 10
private const val LEGACY_CHUNK_SIZE = 20
private const val MAX_BATCH_SIZE = 80
internal const val WORD_RECORD_SECONDS = 8
internal const val EXPRESSION_RECORD_SECONDS = 20
private const val EXPRESSION_CHUNK_SIZE = 3
private fun maxPronunciationAudioBytes(seconds: Int) = 44 + SAMPLE_RATE * seconds * 2
private const val MAX_JSON_BYTES = 3 * 1024 * 1024
private const val MAX_ZIP_BYTES = 6 * 1024 * 1024
private val pronunciationExchange = Mutex()
private const val REFERENCE_WINDOW_MILLIS = 10L * 60 * 1000
internal const val PRONUNCIATION_RETEST_AFTER_MILLIS = 3L * 24 * 60 * 60 * 1000

internal fun heardRecentReference(now: Long, at: Long): Boolean =
    at > 0 && now - at in 0..REFERENCE_WINDOW_MILLIS

internal fun validPronunciationWav(bytes: ByteArray): Boolean = validPronunciationWav(bytes, WORD_RECORD_SECONDS)

internal fun validPronunciationWav(bytes: ByteArray, maxSeconds: Int): Boolean {
    require(maxSeconds in WORD_RECORD_SECONDS..EXPRESSION_RECORD_SECONDS)
    if (bytes.size !in 46..maxPronunciationAudioBytes(maxSeconds) || bytes.size % 2 != 0) return false
    val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    fun ascii(at: Int, text: String) = text.indices.all { i -> bytes[at + i].toInt() == text[i].code }
    return ascii(0, "RIFF") && header.getInt(4) == bytes.size - 8 && ascii(8, "WAVEfmt ") &&
        header.getInt(16) == 16 && header.getShort(20).toInt() == 1 && header.getShort(22).toInt() == 1 &&
        header.getInt(24) == SAMPLE_RATE && header.getInt(28) == SAMPLE_RATE * 2 &&
        header.getShort(32).toInt() == 2 && header.getShort(34).toInt() == 16 &&
        ascii(36, "data") && header.getInt(40) == bytes.size - 44
}
private fun ByteArray.sha256(): String =
    MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
private fun ByteArray.gitBlobSha(): String {
    val digest = MessageDigest.getInstance("SHA-1")
    digest.update("blob ".plus(size).plus('\u0000').toByteArray(StandardCharsets.US_ASCII))
    return digest.digest(this).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
}
private fun java.io.InputStream.readBounded(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(count <= limit - out.size()) { "文件超出大小限制" }
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}
internal fun isPronunciationCandidate(word: String): Boolean =
    word.matches(Regex("[A-Za-z][A-Za-z'\\-]{0,47}"))

internal fun hasPronunciationEvidence(id: String, item: JSONObject, audioHashes: Map<String, String>): Boolean {
    val hash = audioHashes[id] ?: return false
    val evidence = (item.opt("evidence") as? String)?.trim().orEmpty()
    return item.opt("audio_reviewed") == true && (item.opt("audio_sha256") as? String) == hash && evidence.isNotBlank()
}

internal class PronunciationVoiceGate(private val rate: Int = SAMPLE_RATE) {
    private var voiced = 0
    private var consecutiveQuiet = 0
    private var samples = 0
    fun add(count: Int, rms: Float) {
        samples += count
        // Conservative signal check, not phoneme recognition or a pass/fail pronunciation score.
        if (rms >= 0.004f) { voiced += count; consecutiveQuiet = 0 }
        else if (voiced > 0) consecutiveQuiet += count
    }
    fun audible() = samples >= rate / 8 && voiced >= rate / 20
    fun readyToStop() = audible() && consecutiveQuiet >= rate * 3 / 4
}

internal fun JSONObject.withheld() = optBoolean("withheld")
// A frozen batch may already exist remotely, even when the local upload is incomplete.
internal fun JSONObject.isExpressionDraft(): Boolean =
    optString("batch_id").isBlank() && optJSONObject("result") == null
private const val REMOTE_ROOT = "data/pronunciation"
private const val EXPRESSION_REMOTE_ROOT = "data/expression-pronunciation"
private const val DEFAULT_WITHDRAWAL_REASON = "此前分析已撤回，必须重新听辨原始录音。"
private val pronunciationDigest = Regex("[a-f0-9]{64}")
internal fun JSONArray.rows(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
internal fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
internal fun JSONObject.words() = getJSONArray("words").rows()
internal fun JSONObject.attempts() = getJSONArray("attempts").rows()
internal fun JSONObject.latest() = attempts().lastOrNull { !it.withheld() && !it.optBoolean("retest") }
internal fun JSONObject.latestRetest() = attempts().lastOrNull { it.optBoolean("retest") && !it.withheld() }
internal fun JSONObject.retestDue(now: Long): Boolean {
    if (!completed()) return false
    if (latestRetest()?.let { it.optJSONObject("result") == null && !it.optBoolean("withheld") } == true) return false
    val anchor = latestRetest() ?: latest() ?: return false
    val stamp = anchor.optJSONObject("result")?.optString("received_at").orEmpty()
        .ifBlank { anchor.optString("created_at") }
    val millis = runCatching { Instant.parse(stamp).toEpochMilli() }.getOrDefault(now)
    return now - millis >= PRONUNCIATION_RETEST_AFTER_MILLIS
}
internal fun JSONObject.outcome() = latest()?.optJSONObject("result")?.optString("status").orEmpty()
internal fun JSONObject.deferred() = optBoolean("deferred")
internal fun JSONObject.completed() = optBoolean("completed")
internal fun JSONObject.activeWords() = words().filter { !it.deferred() && !it.completed() }
internal fun JSONObject.deferredWords() = words().filter { it.deferred() && !it.completed() }
internal fun JSONObject.completedWords() = words().filter { it.completed() }

// A numeric grade must come from verified audio analysis, never a status-to-score guess.
internal fun JSONObject.numericPronunciationScore(): Int? {
    if (optBoolean("provisional") || optBoolean("withdrawn") || optString("status") == "uncertain") return null
    val n = opt("score") as? Number ?: return null
    val value = n.toDouble()
    return if (value.isFinite() && value in 0.0..100.0 && value % 1.0 == 0.0) value.toInt() else null
}
internal fun JSONObject.wordScore() = latest()?.optJSONObject("result")?.numericPronunciationScore()
internal fun JSONObject.wordId() = getInt("word_id")
internal fun JSONObject.wordText() = getString("word")
internal fun JSONObject.expressionId() = getString("expression_id")
internal fun JSONObject.expressionType() = getString("expression_type")

internal fun expressionNumber(id: String): Int {
    require(id.matches(Regex("E[0-9]{6}"))) { "表达编号无效" }
    return id.substring(1).toInt().also { require(it > 0) { "表达编号无效" } }
}

internal data class ExpressionPrompt(
    val id: String, val type: String, val text: String, val targetWordIds: List<Int> = emptyList(),
) {
    val number: Int get() = expressionNumber(id)
    init {
        expressionNumber(id)
        require(type in setOf("sentence", "phrase") && text.isNotBlank() && text.length <= 1000) { "表达题目格式无效" }
        require(targetWordIds.all { it > 0 } && targetWordIds.distinct().size == targetWordIds.size) { "目标词编号无效" }
    }
}

internal val expressionScoreKeys = listOf("target_words", "intelligibility", "fluency")
internal fun expressionSubscores(item: JSONObject): JSONObject {
    val source = item.optJSONObject("subscores") ?: return JSONObject()
    return JSONObject().also { out ->
        for (key in expressionScoreKeys) {
            val score = (source.opt(key) as? Number)?.toDouble() ?: continue
            if (score.isFinite() && score in 0.0..100.0 && score % 1.0 == 0.0) out.put(key, score.toInt())
        }
    }
}
/** Local evidence that a score or supplement still merits checking; never a remote-availability flag. */
internal fun JSONObject.needsPronunciationScorePull(attempt: JSONObject, expressionMode: Boolean): Boolean {
    val result = attempt.optJSONObject("result") ?: return true
    return result.optBoolean("provisional") || result.optBoolean("withdrawn") ||
        result.optString("status") == "uncertain" ||
        (!completed() && result.numericPronunciationScore() == null) ||
        (expressionMode && expressionScoreKeys.any { !expressionSubscores(result).has(it) })
}

internal fun JSONObject.batches() = getJSONArray("batches").rows()
internal fun JSONObject.allAttempts() = words().flatMap { word ->
    word.attempts().map { attempt -> word to attempt }
}
internal fun JSONObject.displayStatus(word: JSONObject) = attemptStatus(word.latest())
internal fun JSONObject.attemptStatus(attempt: JSONObject?) = pronunciationAttemptStatus(attempt) { id ->
    batches().any { it.optString("batch_id") == id && it.optBoolean("uploaded") }
}
internal fun pronunciationAttemptStatus(attempt: JSONObject?, uploaded: (String) -> Boolean): String {
    attempt ?: return "new"
    if (attempt.withheld()) return "local"
    val result = attempt.optJSONObject("result")?.optString("status").orEmpty()
    if (result in setOf("green", "assisted") && attempt.has("user_shadow"))
        return if (attempt.reviewShadow()) "assisted" else "green"
    if (result.isNotBlank()) return result
    val batch = attempt.optString("batch_id")
    return if (batch.isNotBlank() && uploaded(batch)) "pending" else "recorded"
}

/** Separate from the existing vocabulary scores; all attempt IDs and word IDs are immutable. */
internal class PronunciationStore private constructor(
    private val dir: File, rosterWords: List<String>, val expressionMode: Boolean = false,
) {
    val remoteRoot: String get() = if (expressionMode) EXPRESSION_REMOTE_ROOT else REMOTE_ROOT
    private val recordSeconds = if (expressionMode) EXPRESSION_RECORD_SECONDS else WORD_RECORD_SECONDS
    val audioByteLimit: Int get() = maxPronunciationAudioBytes(recordSeconds)
    val chunkSize: Int get() = if (expressionMode) EXPRESSION_CHUNK_SIZE else CHUNK_SIZE

    fun identity(item: JSONObject): JSONObject = if (expressionMode) {
        JSONObject().put("expression_id", item.expressionId()).put("expression_type", item.expressionType())
            .put("text_en", item.wordText())
    } else JSONObject().put("word_id", item.wordId()).put("word", item.wordText())

    fun matchesIdentity(word: JSONObject, item: JSONObject): Boolean =
        if (expressionMode) word.expressionId() == item.getString("expression_id") &&
            word.expressionType() == item.getString("expression_type") && word.wordText() == item.getString("text_en")
        else word.wordId() == item.getInt("word_id") && word.wordText() == item.getString("word")
    init { check(dir.exists() || dir.mkdirs()) { "无法创建录音目录" } }
    private val stateFile = AtomicFile(File(dir, "state.json"))
    companion object {
        private var instance: PronunciationStore? = null
        private var expressionInstance: PronunciationStore? = null

        @Synchronized fun open(context: Context): PronunciationStore =
            instance ?: PronunciationStore(File(context.noBackupFilesDir, "pronunciation-v1"), core360Roster()).also { instance = it }

        @Synchronized fun openExpressions(context: Context): PronunciationStore =
            expressionInstance ?: PronunciationStore(File(context.noBackupFilesDir, "expression-pronunciation-v1"), emptyList(), true)
                .also { expressionInstance = it }

        internal fun isolated(dir: File, rosterWords: List<String>): PronunciationStore = PronunciationStore(dir, rosterWords)
        internal fun isolatedExpressions(dir: File): PronunciationStore = PronunciationStore(dir, emptyList(), true)
    }
    private val roster = if (expressionMode) emptyList() else (listOf("driver", "Java") + rosterWords).distinctBy { it.lowercase(Locale.ROOT) }
    private var state = if (stateFile.baseFile.exists() || File(dir, "state.json.bak").exists()) {
        JSONObject(stateFile.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }).also {
            require(it.getInt("schema_version") == 1) { "不支持的发音记录版本" }
            it.words(); it.batches(); it.getJSONArray("candidates")
            require(it.optBoolean("expression_mode") == expressionMode) { "录音库类型不匹配" }
            // Preserve old completed words once; subsequent AI results never change membership.
            if (!expressionMode && !it.optBoolean("manual_archive_v1")) {
                it.words().forEach { word ->
                    if (word.outcome() == "green") {
                        word.put("completed", true)
                        word.remove("deferred")
                    }
                }
                it.put("manual_archive_v1", true)
                save(it)
            }
            if (expressionMode && normalizeExpressionDrafts(it)) save(it)
            if (!expressionMode && it.optInt("pool_capacity") != POOL_SIZE) {
                // Keep migration candidates queued; reopening a cleared pool must not assign IDs.
                val known = it.words().mapTo(HashSet()) { word -> word.wordText().lowercase(Locale.ROOT) }
                val old = it.getJSONArray("candidates").strings()
                val preferred = (roster + old).filter { word -> known.add(word.lowercase(Locale.ROOT)) }
                it.put("candidates", JSONArray(preferred)).put("pool_capacity", POOL_SIZE)
                save(it)
            }
        }
    } else {
        JSONObject().put("schema_version", 1).put("next_word_id", 1).put("pool_capacity", POOL_SIZE)
            .put("manual_archive_v1", true)
            .put("words", JSONArray()).put("batches", JSONArray()).put("candidates", JSONArray(roster))
            .also {
                if (expressionMode) it.put("expression_mode", true)
                else refill(it)
                save(it)
            }
    }

    // Upgrade from 3.0.244 without deleting older local recordings: only the newest
    // unfrozen draft per expression remains eligible for upload. The old drafts can
    // still be reviewed and explicitly deleted via history.
    private fun normalizeExpressionDrafts(root: JSONObject): Boolean {
        var changed = false
        for (prompt in root.words()) {
            val drafts = prompt.attempts().filter { it.isExpressionDraft() && !it.withheld() }
            for (older in drafts.dropLast(1)) {
                older.put("withheld", true).put("superseded_draft", true)
                changed = true
            }
        }
        return changed
    }

    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()
    @Synchronized fun snapshot() = JSONObject(state.toString())

    fun audioFile(attemptId: String): File {
        require(runCatching { UUID.fromString(attemptId).toString() == attemptId }.getOrDefault(false))
        return File(dir, attemptId + ".wav")
    }

    private fun save(next: JSONObject) {
        val stream = stateFile.startWrite()
        try {
            stream.write(next.toString().toByteArray(Charsets.UTF_8))
            stateFile.finishWrite(stream)
        } catch (e: Exception) {
            stateFile.failWrite(stream)
            throw e
        }
    }

    @Synchronized private fun change(block: (JSONObject) -> Unit) =
        changeIf { next -> block(next); true }

    @Synchronized private fun changeIf(block: (JSONObject) -> Boolean) {
        val next = JSONObject(state.toString())
        if (!block(next)) return
        save(next)
        state = next
        revision.value++
    }

    // Catalog merges only add immutable IDs; removed/retired remote rows never erase local recordings.
    @Synchronized fun mergeExpressions(prompts: List<ExpressionPrompt>): Int {
        require(expressionMode)
        require(prompts.map { it.id }.distinct().size == prompts.size) { "表达编号重复" }
        val known = state.words().associateBy { it.wordId() }
        for (prompt in prompts) {
            known[prompt.number]?.let { existing ->
                require(existing.expressionId() == prompt.id && existing.expressionType() == prompt.type &&
                    existing.wordText() == prompt.text) { "表达编号内容冲突，保留本地记录：" + prompt.id }
            }
        }
        val additions = prompts.filter { it.number !in known }
        if (additions.isEmpty()) return 0
        change { root ->
            for (prompt in additions.sortedBy { it.number }) {
                root.getJSONArray("words").put(JSONObject().put("word_id", prompt.number).put("word", prompt.text)
                    .put("expression_id", prompt.id).put("expression_type", prompt.type)
                    .put("target_word_ids", JSONArray(prompt.targetWordIds)).put("attempts", JSONArray()))
            }
        }
        return additions.size
    }

    @Synchronized fun addAttempt(id: Int, transcript: String, referencePlayed: Boolean, wav: ByteArray, retest: Boolean, plannedShadow: Boolean? = null, recentReference: Boolean = referencePlayed): String {
        require(validPronunciationWav(wav, recordSeconds)) { "没有有效录音" }
        val word = state.words().firstOrNull { it.wordId() == id } ?: error("词条不存在")
        require(word.completed() == retest) { "此词状态已变化，请重新选择" }
        require(retest || !word.deferred()) { "请先把词放回练习" }
        // Word attempts retain their original append-only behavior. Expression drafts
        // can be replaced only after a new valid WAV and metadata have been saved.
        val replaced = if (expressionMode) word.attempts()
            .filter { it.isExpressionDraft() && !it.withheld() }
            .mapTo(HashSet()) { it.getString("attempt_id") } else emptySet()
        val attemptId = UUID.randomUUID().toString()
        val audio = AtomicFile(audioFile(attemptId))
        val stream = audio.startWrite()
        try {
            stream.write(wav)
            audio.finishWrite(stream)
        } catch (e: Exception) {
            audio.failWrite(stream)
            throw e
        }
        try {
            change { root ->
                val entry = root.words().first { it.wordId() == id }
                if (replaced.isNotEmpty()) {
                    // A valid recording was real practice even if today's re-record replaces
                    // yesterday's unsent draft. Preserve only its activity provenance in the
                    // same transaction, not the old WAV, transcript or upload eligibility.
                    val history = entry.optJSONArray("practice_history") ?: JSONArray().also {
                        entry.put("practice_history", it)
                    }
                    val known = history.rows().mapTo(HashSet()) { it.optString("attempt_id") }
                    entry.attempts().filter { it.getString("attempt_id") in replaced }.forEach { old ->
                        val oldId = old.getString("attempt_id")
                        if (known.add(oldId)) history.put(JSONObject()
                            .put("attempt_id", oldId)
                            .put("created_at", old.optString("created_at"))
                            .put("audio_sha256", old.optString("audio_sha256")))
                    }
                    entry.put("attempts", JSONArray(entry.attempts().filterNot { it.getString("attempt_id") in replaced }))
                }
                entry.getJSONArray("attempts")
                    .put(JSONObject().put("attempt_id", attemptId)
                        .put("transcript", transcript.trim().take(500))
                        .put("reference_played", referencePlayed)
                        .also { a ->
                            if (plannedShadow != null) a.put("practice_mode", if (plannedShadow) "shadow" else "solo")
                                .put("recent_reference", recentReference)
                        }
                        .put("retest", retest)
                        .put("audio_sha256", wav.sha256())
                        .put("created_at", Instant.now().toString()))
            }
        } catch (e: Exception) {
            audio.delete()
            throw e
        }
        // State is already durable; a failed re-record cannot delete the previous draft.
        replaced.forEach { oldId -> runCatching { AtomicFile(audioFile(oldId)).delete() } }
        return attemptId
    }

    // Local-only sidecar, deliberately excluded from manifests, transcripts and scores.
    // A slow decoder cannot attach an old take to a replacement or resurrect a deletion.
    @Synchronized fun saveLocalPhones(id: String, hash: String, report: JSONObject) = changeIf { root ->
        val a = root.allAttempts().firstOrNull { (_, attempt) ->
            attempt.optString("attempt_id") == id && hash.isNotBlank() && attempt.optString("audio_sha256") == hash
        }?.second ?: return@changeIf false
        a.put("local_phones", JSONObject(report.toString()).put("hash", hash))
        true
    }

    // User labels live alongside immutable evidence. Pulling a grade never clears them.
    @Synchronized fun setReviewChoices(id: String, shadow: Boolean?, cause: ReadingCause?) = change { root ->
        val a = root.allAttempts().single { it.second.getString("attempt_id") == id }.second
        if (shadow == null) a.remove("user_shadow") else a.put("user_shadow", shadow)
        if (cause == null) a.remove("user_cause") else a.put("user_cause", cause.name)
        Unit
    }

    @Synchronized fun importReadingDetails(input: JSONObject, hashes: Map<String, String>): Int {
        var changes = 0
        changeIf { root ->
            changes = root.applyReadingSupplements(input, hashes)
            changes > 0
        }
        return changes
    }

    @Synchronized fun deleteExpressionDraft(attemptId: String): Boolean {
        require(expressionMode) { "只能删除未上传的表达草稿" }
        val (prompt, attempt) = state.allAttempts().firstOrNull { (_, a) -> a.getString("attempt_id") == attemptId }
            ?: error("录音不存在")
        require(attempt.isExpressionDraft()) { "已入上传批次的原音不可删除" }
        change { root ->
            val entry = root.words().first { it.wordId() == prompt.wordId() }
            entry.put("attempts", JSONArray(entry.attempts().filterNot { it.getString("attempt_id") == attemptId }))
        }
        val file = audioFile(attemptId)
        return runCatching { AtomicFile(file).delete(); !file.exists() }.getOrDefault(false)
    }

    // Membership is an explicit, atomic user action, not a consequence of AI grades.
    // Only an explicit refill may consume vacancies. Never remove attempts or IDs.
    @Synchronized fun setMembership(ids: Set<Int>, target: String): JSONObject {
        require(target in setOf("active", "completed", "deferred"))
        if (ids.isEmpty()) return snapshot()
        change { root ->
            val selected = root.words().filter { it.wordId() in ids }
            require(selected.size == ids.size) { "词条不存在，请重新选择" }
            selected.forEach { word ->
                word.put("completed", target == "completed")
                word.put("deferred", target == "deferred")
            }
        }
        return snapshot()
    }

    @Synchronized fun setDeferred(wordId: Int, deferred: Boolean): JSONObject =
        setMembership(setOf(wordId), if (deferred) "deferred" else "active")

    @Synchronized fun setWithheld(id: String, value: Boolean) = change { root ->
        val attempt = root.allAttempts().first { (_, a) -> a.getString("attempt_id") == id }.second
        require(attempt.optString("batch_id").isEmpty()) { "已入上传批次，不能更改纳入状态" }
        attempt.put("withheld", value)
    }

    private fun hasLocalAudio(attempt: JSONObject): Boolean = runCatching {
        readAudio(attempt).isNotEmpty()
    }.getOrDefault(false)

    /** Freeze at most 80 eligible attempts for each new immutable manifest, not the entire history. */
    @Synchronized fun prepareBatches(consented: Set<String>): List<String> {
        val unassigned = state.allAttempts().map { it.second }.filter {
            it.optString("batch_id").isBlank() && !it.withheld() && it.getString("attempt_id") in consented
        }.filter { hasLocalAudio(it) }.chunked(MAX_BATCH_SIZE)
        if (unassigned.isNotEmpty()) change { root ->
            val byId = root.allAttempts().associate { (_, a) -> a.getString("attempt_id") to a }
            for (group in unassigned) {
                val id = UUID.randomUUID().toString()
                group.forEach { byId.getValue(it.getString("attempt_id")).put("batch_id", id) }
                root.getJSONArray("batches").put(JSONObject().put("batch_id", id)
                    .put("chunk_size", chunkSize).put("uploaded", false))
            }
        }
        return state.batches().filter { !it.optBoolean("uploaded") }.map { it.getString("batch_id") }
    }

    fun readAudio(attempt: JSONObject): ByteArray {
        val id = attempt.getString("attempt_id")
        val file = audioFile(id)
        check(file.isFile && file.length() in 45L..audioByteLimit.toLong()) { "本地录音缺失或无效 " + id.take(8) }
        val bytes = file.inputStream().use { it.readBounded(audioByteLimit) }
        check(validPronunciationWav(bytes, recordSeconds)) { "录音格式错误 " + id.take(8) }
        val digest = attempt.optString("audio_sha256")
        check(digest.isBlank() || digest == bytes.sha256()) { "本地录音校验失败 " + id.take(8) }
        return bytes
    }

    @Synchronized fun markUploaded(id: String) = change { root ->
        root.batches().first { it.getString("batch_id") == id }.put("uploaded", true)
    }

    // Analysis is evidence for existing attempts only. Ignore even legacy result candidates.
    @Synchronized fun importResult(batchId: String, incoming: JSONObject, trustedHashes: Map<String, String>): Int {
        require(incoming.getInt("schema_version") == 1 && incoming.getString("batch_id") == batchId) { "分析批次或版本不匹配" }
        val rows = incoming.getJSONArray("items").rows()
        require(rows.size <= 5000) { "分析条数过多" }
        if (incoming.opt("review_withdrawn") == true) {
            return withdrawReview(batchId, rows, incoming.optString("withdrawal_id"),
                incoming.optString("withdrawal_reason"), trustedHashes)
        }
        var added = 0
        changeIf { root ->
            val batch = root.batches().first { it.getString("batch_id") == batchId && it.optBoolean("uploaded") }
            val known = root.allAttempts().filter { (_, a) -> a.optString("batch_id") == batchId }
                .associateBy { (_, a) -> a.getString("attempt_id") }
            val seen = HashSet<String>()
            var trusted = 0
            var scoreChanges = 0
            for (item in rows) {
                val id = item.getString("attempt_id")
                require(seen.add(id)) { "分析包含重复的尝试 ID" }
                val (word, attempt) = known[id] ?: error("分析包含未知的尝试 ID")
                require(matchesIdentity(word, item)) { "分析练习项不匹配" }
                val status = item.getString("status")
                require(status in setOf("green", "yellow", "red", "uncertain")) { "未知分析状态" }
                val evidence = item.optString("evidence").trim().take(1200)
                val verified = hasPronunciationEvidence(id, item, trustedHashes)
                if (verified) trusted++
                val provisional = !verified
                val effectiveStatus = when {
                    provisional -> "uncertain"
                    status == "green" && attempt.optBoolean("reference_played") -> "assisted"
                    else -> status
                }
                val old = attempt.optJSONObject("result")
                // A blind listen is not a score. Allow an explicitly synced, newly evidenced
                // grade for that WAV; never revise an existing grade through this path.
                val newGrade = old != null && old.optString("status") == "uncertain" &&
                    verified && effectiveStatus != "uncertain" &&
                    evidence != old.optString("evidence")
                val mayReplace = old == null || (old.optBoolean("provisional") && !provisional) || newGrade
                var changed = false
                if (mayReplace) {
                    val note = if (provisional && status != "uncertain") "缺少可核对的原音摘要或听辨依据，暂不判定。" else item.optString("note").take(2400)
                    val tags = if (verified) item.optJSONArray("error_tags")?.let { values ->
                        (0 until minOf(16, values.length())).mapNotNull { index ->
                            (values.opt(index) as? String)?.trim()?.take(80)?.takeIf { it.isNotEmpty() }
                        }
                    }.orEmpty() else emptyList()
                    val replacement = JSONObject().put("status", effectiveStatus)
                        .put("note", note).put("evidence", if (verified) evidence else "")
                        .put("received_at", Instant.now().toString())
                        .put("provisional", provisional).put("error_tags", JSONArray(tags))
                    if (newGrade && !old!!.optBoolean("provisional")) {
                        replacement.put("prior_listening", old)
                        val previousHeard = parsePronunciationHeard(old.optJSONObject("heard"))
                        val newHeard = parsePronunciationHeard(item.optJSONObject("heard"))
                        (newHeard?.takeIf { it.mode != "uncertain" } ?: previousHeard)?.let {
                            replacement.put("heard", it.asJson())
                        }
                    }
                    if (verified && effectiveStatus != "uncertain") {
                        item.numericPronunciationScore()?.let { replacement.put("score", it) }
                        if (expressionMode) replacement.put("subscores", expressionSubscores(item))
                    }
                    if (verified && expressionMode) {
                        replacement.put("heard_text", item.optString("heard_text").take(1500))
                    }
                    attempt.put("result", replacement)
                    scoreChanges++
                    changed = true
                }
                // A supplement to an already scored attempt must never replace its grade,
                // note, old evidence, or timestamps. It must independently carry audio proof.
                if (verified) {
                    val heard = parsePronunciationHeard(item.optJSONObject("heard"))
                    val existing = attempt.optJSONObject("result")
                    // Allow a missing numeric score to be added later without rewriting the grade.
                    val numeric = item.numericPronunciationScore()
                    if (existing != null && numeric != null &&
                        existing.optString("status") == effectiveStatus &&
                        !existing.optBoolean("provisional") && !existing.optBoolean("withdrawn") &&
                        existing.numericPronunciationScore() == null) {
                        existing.put("score", numeric)
                        changed = true
                    }
                    if (expressionMode && existing != null && !existing.optBoolean("provisional") &&
                        !existing.optBoolean("withdrawn") && existing.optString("status") == effectiveStatus) {
                        val scores = existing.optJSONObject("subscores") ?: JSONObject()
                        val incomingScores = expressionSubscores(item)
                        if (effectiveStatus != "uncertain") for (key in expressionScoreKeys) {
                            if (!scores.has(key) && incomingScores.has(key)) {
                                scores.put(key, incomingScores.getInt(key))
                                existing.put("subscores", scores)
                                changed = true
                            }
                        }
                        val heardText = item.optString("heard_text").trim().take(1500)
                        if (existing.optString("heard_text").isBlank() && heardText.isNotBlank()) {
                            existing.put("heard_text", heardText)
                            changed = true
                        }
                    }
                    item.optJSONObject("review_detail")?.let { detail ->
                        if (existing?.optString("status") == effectiveStatus &&
                            attempt.applyReadingDetail(word.wordText(), detail)) changed = true
                    }
                    val previous = parsePronunciationHeard(existing?.optJSONObject("heard"))
                    if (heard != null && existing != null && (previous == null ||
                            (previous.mode == "uncertain" && heard.mode != "uncertain"))) {
                        existing.put("heard", heard.asJson())
                        changed = true
                    }
                }
                if (changed) added++
            }
            val withdrawalStillInEffect = known.values.any { (_, a) -> a.optJSONObject("result")?.optBoolean("withdrawn") == true }
            if (trusted > 0 && scoreChanges > 0 && !withdrawalStillInEffect) {
                batch.remove("review_withdrawn")
                if (incoming.has("summary")) batch.put("summary", incoming.optString("summary").take(12000))
                if (incoming.has("reinforcement")) batch.put("reinforcement", incoming.optString("reinforcement").take(12000))
            }
            added > 0 // An unchanged pull must not rewrite the store or invalidate the visible queue.
        }
        return added
    }

    // Unlike a new score, withdrawing bad evidence doesn't require a playable local file:
    // a digest persisted when the original WAV was saved still binds the exact attempt.
    private fun withdrawReview(
        batchId: String, rows: List<JSONObject>, withdrawalId: String, reason: String, trustedHashes: Map<String, String>,
    ): Int {
        require(withdrawalId.isBlank() || runCatching { UUID.fromString(withdrawalId).toString() == withdrawalId }.getOrDefault(false)) {
            "撤回标识无效"
        }
        val receipt = withdrawalId.ifBlank { "initial" }
        require(rows.isNotEmpty()) { "撤回条目为空" }
        val note = reason.trim().take(1200).ifBlank { DEFAULT_WITHDRAWAL_REASON }
        val known = state.allAttempts().filter { (_, a) -> a.optString("batch_id") == batchId }
            .associateBy { (_, a) -> a.getString("attempt_id") }
        require(state.batches().any { it.getString("batch_id") == batchId && it.optBoolean("uploaded") }) { "撤回批次未上传" }
        val selected = HashSet<String>()
        for (item in rows) {
            val id = item.getString("attempt_id")
            require(selected.add(id)) { "撤回包含重复尝试 ID" }
            val (word, attempt) = known[id] ?: error("撤回包含未知的尝试 ID")
            require(matchesIdentity(word, item)) { "撤回练习项不匹配" }
            val original = attempt.optString("audio_sha256").takeIf { pronunciationDigest.matches(it) } ?: trustedHashes[id]
            require(original != null && original == item.opt("audio_sha256") &&
                item.opt("status") == "uncertain" && item.opt("audio_reviewed") == false &&
                item.optString("evidence").isBlank()) { "撤回原音摘要或标志不匹配" }
        }
        val changed = selected.filterTo(HashSet()) {
            receipt !in known.getValue(it).second.optJSONArray("review_withdrawals")?.strings().orEmpty()
        }
        if (changed.isEmpty()) return 0
        change { root ->
            for ((_, attempt) in root.allAttempts().filter { it.second.getString("attempt_id") in changed }) {
                val previous = attempt.optJSONArray("review_withdrawals") ?: JSONArray()
                previous.put(receipt)
                attempt.put("review_withdrawals", previous)
                attempt.put("result", JSONObject().put("status", "uncertain")
                    .put("note", note).put("evidence", "").put("error_tags", JSONArray())
                    .put("provisional", true).put("withdrawn", true).put("received_at", Instant.now().toString()))
            }
            val entry = root.batches().first { it.getString("batch_id") == batchId }
            entry.put("review_withdrawn", true).put("summary", note)
            entry.remove("reinforcement")
        }
        return changed.size
    }

    // Only explicit day-level approvals, never inferred from feedback or score files.
    @Synchronized fun mergeJournalWords(approved: List<String>): Int {
        require(!expressionMode && approved.all(::isPronunciationCandidate))
        val known = state.words().mapTo(HashSet()) { it.wordText().lowercase(Locale.ROOT) }
        val additions = approved.filter { known.add(it.lowercase(Locale.ROOT)) }
        if (additions.isEmpty()) return 0
        change { root ->
            val pending = root.getJSONArray("candidates").strings().filterNot { it.lowercase(Locale.ROOT) in known }
            root.put("candidates", JSONArray(pending))
            val words = root.getJSONArray("words")
            additions.forEach { word ->
                val id = root.getInt("next_word_id")
                root.put("next_word_id", id + 1)
                words.put(JSONObject().put("word_id", id).put("word", word).put("attempts", JSONArray()))
            }
        }
        return additions.size
    }

    @Synchronized fun refillFromRankedRoster(fallbackWords: List<String>): Int {
        require(!expressionMode) { "表达题库由 English 分配，不能本机补编号" }
        val before = state.activeWords().size
        if (before >= POOL_SIZE) return 0
        change { root ->
            val known = root.words().mapTo(HashSet()) { it.wordText().lowercase(Locale.ROOT) }
            val candidates = root.getJSONArray("candidates")
            known.addAll(candidates.strings().map { it.lowercase(Locale.ROOT) })
            val shortage = (POOL_SIZE - before - candidates.length()).coerceAtLeast(0)
            fallbackWords.asSequence().filter(::isPronunciationCandidate)
                .filter { known.add(it.lowercase(Locale.ROOT)) }.take(shortage).forEach { candidates.put(it) }
            refill(root)
        }
        return state.activeWords().size - before
    }

    private fun refill(root: JSONObject) {
        val words = root.getJSONArray("words")
        var capacity = POOL_SIZE - root.activeWords().size
        val candidates = root.getJSONArray("candidates").strings().toMutableList()
        while (capacity > 0 && candidates.isNotEmpty()) {
            val word = candidates.removeAt(0)
            val id = root.getInt("next_word_id")
            root.put("next_word_id", id + 1)
            words.put(JSONObject().put("word_id", id).put("word", word).put("attempts", JSONArray()))
            capacity--
        }
        root.put("candidates", JSONArray(candidates))
    }
}

/** Small immutable batches; explicit retries verify written data before publishing a manifest. */
internal class PronunciationCloud internal constructor(
    private val readToken: () -> String?,
    private val openConnection: (URL) -> HttpURLConnection,
) {
    constructor(context: Context) : this(ListeningVault(context)::read, { url -> url.openConnection() as HttpURLConnection })
    private val base = "https://api.github.com/repos/z2846852/english"
    private fun token(): String = readToken() ?: error("请先配置 English GitHub PAT")
    private class HttpFailure(val status: Int) : java.io.IOException(
        when (status) {
            401 -> "GitHub 登录凭据无效或已过期，请检查 English 的凭据（401）"
            403 -> "GitHub 拒绝访问，请检查 English 仓库权限或稍后重试（403）"
            429 -> "GitHub 请求过多，稍后重试（429）"
            in 500..599 -> "GitHub 暂时不可用，稍后重试（$status）"
            else -> "GitHub HTTP $status"
        },
    )

    private fun request(method: String, suffix: String, token: String, body: JSONObject? = null,
                        raw: Boolean = false, maxBytes: Int = MAX_JSON_BYTES): ByteArray? {
        val connection = openConnection(java.net.URI(base + suffix).toURL())
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.requestMethod = method
            connection.connectTimeout = 10000
            connection.readTimeout = 25000
            connection.setRequestProperty("Authorization", "Bearer " + token)
            connection.setRequestProperty("Accept", if (raw) "application/vnd.github.raw+json" else "application/vnd.github+json")
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            body?.let {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                val bytes = it.toString().toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { out -> out.write(bytes) }
            }
            val code = connection.responseCode
            if (code == 404 && method == "GET") return null
            if (code !in 200..299) throw HttpFailure(code)
            return connection.inputStream.use { it.readBounded(maxBytes) }
        } finally {
            connection.disconnect()
        }
    }

    private fun verify(token: String) {
        val raw = request("GET", "", token) ?: error("无法访问 English 仓库")
        val repo = JSONObject(raw.toString(Charsets.UTF_8))
        check(repo.getString("full_name").equals("z2846852/english", true) && repo.optBoolean("private")) {
            "只允许向私有 English 仓库传输录音"
        }
    }

    private fun metadata(token: String, path: String): JSONObject? =
        request("GET", "/contents/" + path + "?ref=main", token)?.let { JSONObject(it.toString(Charsets.UTF_8)) }

    private fun remoteFile(token: String, path: String, limit: Int): ByteArray? =
        request("GET", "/contents/" + path + "?ref=main", token, raw = true, maxBytes = limit)

    private fun createOnce(token: String, path: String, bytes: ByteArray) {
        val body = JSONObject().put("branch", "main").put("message", "Replay pronunciation submission")
            .put("content", Base64.encodeToString(bytes, Base64.NO_WRAP))
        val expected = bytes.gitBlobSha()
        try {
            val response = request("PUT", "/contents/" + path, token, body)
                ?: error("写入未返回结果")
            val saved = JSONObject(response.toString(Charsets.UTF_8)).getJSONObject("content")
            check(saved.getString("sha") == expected && saved.getLong("size") == bytes.size.toLong()) { "服务器写入校验失败" }
        } catch (e: java.io.IOException) {
            // A timeout/409 can mean the write was committed. Reconcile, never pass a SHA to overwrite.
            if (e is HttpFailure && e.status in setOf(401, 403, 429)) throw e
            val saved = runCatching { metadata(token, path) }.getOrNull()
            if (saved?.optString("sha") != expected || saved.optLong("size") != bytes.size.toLong()) throw e
        }
    }

    private fun makeZip(audio: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, bytes) in audio) {
                // Fixed ZIP local timestamp, independent of wall clock or device time-zone.
                zip.putNextEntry(ZipEntry(name).apply { time = java.util.GregorianCalendar(2000, 0, 1, 0, 0, 0).timeInMillis })
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun verifyZipDirectory(bytes: ByteArray, expected: Set<String>) {
        // ZIP readers such as ZipFile require a consistent central directory, even if
        // ZipInputStream can still recover entries from a truncated archive.
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun u16(offset: Int) = header.getShort(offset).toInt() and 0xffff
        val last = bytes.size - 22
        val end = (last downTo maxOf(0, last - 65535)).firstOrNull { offset ->
            header.getInt(offset) == 0x06054b50 && offset + 22 + u16(offset + 20) == bytes.size
        } ?: error("远端 ZIP 缺少完整的目录尾")
        check(u16(end + 4) == 0 && u16(end + 6) == 0 && u16(end + 8) == expected.size &&
            u16(end + 10) == expected.size) { "远端 ZIP 目录项数不匹配" }
        val directorySize = header.getInt(end + 12)
        val directoryStart = header.getInt(end + 16)
        check(directoryStart >= 0 && directorySize >= 0 &&
            directoryStart.toLong() + directorySize.toLong() == end.toLong()) { "远端 ZIP 目录边界不正确" }
        val names = HashSet<String>()
        var i = directoryStart
        repeat(expected.size) {
            check(i <= end - 46 && header.getInt(i) == 0x02014b50) { "远端 ZIP 目录项损坏" }
            val nameLength = u16(i + 28)
            val next = i + 46 + nameLength + u16(i + 30) + u16(i + 32)
            val local = header.getInt(i + 42)
            check(next <= end && local in 0..(directoryStart - 30) &&
                header.getInt(local) == 0x04034b50 && u16(local + 26) == nameLength &&
                local + 30 + nameLength <= directoryStart) { "远端 ZIP 目录项边界不一致" }
            val name = String(bytes, i + 46, nameLength, StandardCharsets.US_ASCII)
            check(name in expected && names.add(name) && name == String(bytes, local + 30, nameLength, StandardCharsets.US_ASCII)) {
                "远端 ZIP 目录项与录音不一致"
            }
            i = next
        }
        check(i == end && names == expected) { "远端 ZIP 目录不完整" }
    }

    private fun verifyZip(bytes: ByteArray, audio: Map<String, ByteArray>, audioByteLimit: Int): String {
        verifyZipDirectory(bytes, audio.keys)
        val seen = HashSet<String>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val expected = audio[entry.name]
                check(!entry.isDirectory && seen.add(entry.name) && expected != null) { "远端录音分包条目不匹配" }
                check(zip.readBounded(audioByteLimit).contentEquals(expected)) { "远端 WAV 与本地不同" }
                zip.closeEntry()
            }
        }
        check(seen == audio.keys) { "远端录音分包缺少条目" }
        return bytes.sha256()
    }

    private fun verifyManifest(remote: ByteArray, local: JSONObject, legacy: Boolean, expressionMode: Boolean) {
        val stored = JSONObject(remote.toString(Charsets.UTF_8))
        val keys = listOf("schema_version", "batch_id")
        check(keys.all { stored.get(it) == local.get(it) }) { "远端清单标识不同" }
        val actual = stored.getJSONArray("attempts").rows()
        val expected = local.getJSONArray("attempts").rows()
        check(actual.size == expected.size) { "远端清单条数不同" }
        for ((a, b) in actual.zip(expected)) {
            val identityFields = if (expressionMode) listOf("expression_id", "expression_type", "text_en") else listOf("word_id", "word")
            val names = listOf("attempt_id", "transcript", "reference_played", "created_at", "chunk", "audio") + identityFields
            val checked = if (legacy && !a.has("audio_sha256")) names else names + listOf("audio_sha256", "chunk_sha256", "retest")
            check(checked.all { a.get(it) == b.get(it) }) { "远端清单与本地不符" }
            if (b.has("practice_mode")) check(a.opt("practice_mode") == b.opt("practice_mode") &&
                a.opt("recent_reference") == b.opt("recent_reference")) { "远端练习方式不一致" }
            if (expressionMode) check(a.optJSONArray("target_word_ids")?.toString() == b.optJSONArray("target_word_ids")?.toString()) {
                "远端清单目标词与本地不符"
            }
        }
    }

    suspend fun upload(store: PronunciationStore, consented: Set<String>, progress: suspend (String) -> Unit): String =
        pronunciationExchange.withLock {
            withContext(Dispatchers.IO) {
                val token = token()
                verify(token)
                currentCoroutineContext().ensureActive()
                val pendingBatchIds = store.prepareBatches(consented)
                val snapshot = store.snapshot()
                val attempts = snapshot.allAttempts()
                val batchIds = pendingBatchIds.filter { id ->
                    attempts.filter { (_, a) -> a.optString("batch_id") == id }
                        .all { (_, a) -> a.getString("attempt_id") in consented }
                }
                val failed = ArrayList<String>()
                val missing = attempts.count { (_, a) ->
                    a.getString("attempt_id") in consented && a.optString("batch_id").isBlank()
                }
                var done = 0
                for (id in batchIds) {
                    currentCoroutineContext().ensureActive()
                    try {
                        val count = uploadBatch(store, token, snapshot, id, progress)
                        currentCoroutineContext().ensureActive()
                        store.markUploaded(id)
                        done += count
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed.add(id.take(8) + "：" + (e.message ?: "未知错误"))
                        if (e is HttpFailure && e.status in setOf(401, 403, 429)) break
                    }
                }
                buildString {
                    append("已验证上传 ").append(done).append(" 条")
                    if (missing > 0) append(" · ").append(missing).append(" 条本地文件缺失或无效，未上传")
                    if (failed.isNotEmpty()) append("\n未完成，录音保留：").append(failed.take(3).joinToString("；"))
                    if (done > 0) append("\n请让 Dot 分析；完成后，点「拉取评分」。")
                }
            }
        }

    private suspend fun uploadBatch(store: PronunciationStore, token: String, snapshot: JSONObject, id: String,
                                    progress: suspend (String) -> Unit): Int {
        val chunkSize = snapshot.batches().first { it.getString("batch_id") == id }.optInt("chunk_size", LEGACY_CHUNK_SIZE)
        check(if (store.expressionMode) chunkSize == store.chunkSize else chunkSize in listOf(CHUNK_SIZE, LEGACY_CHUNK_SIZE)) { "分包格式未知" }
        val pairs = snapshot.allAttempts().filter { (_, a) -> a.optString("batch_id") == id }
        check(pairs.isNotEmpty()) { "空批次" }
        val path = store.remoteRoot + "/submissions/" + id
        val entries = JSONArray()
        val groups = pairs.chunked(chunkSize)
        for ((index, group) in groups.withIndex()) {
            currentCoroutineContext().ensureActive()
            val local = group.associate { (_, a) -> a.getString("attempt_id") + ".wav" to store.readAudio(a) }
            val name = "chunk-%03d.zip".format(Locale.ROOT, index + 1)
            val remotePath = path + "/" + name
            val localZip = makeZip(local)
            val prev = metadata(token, remotePath)
            val digest = if (prev == null) {
                currentCoroutineContext().ensureActive()
                createOnce(token, remotePath, localZip)
                localZip.sha256()
            } else if (prev.optString("sha") == localZip.gitBlobSha() && prev.optLong("size") == localZip.size.toLong()) {
                localZip.sha256()
            } else {
                // Legacy ZIP names and timestamps already on GitHub cannot be overwritten.
                val remote = remoteFile(token, remotePath, MAX_ZIP_BYTES) ?: error("远端分包不可读")
                verifyZip(remote, local, store.audioByteLimit)
            }
            for ((word, attempt) in group) {
                val attemptId = attempt.getString("attempt_id")
                val audioName = attemptId + ".wav"
                val entry = store.identity(word)
                if (store.expressionMode) entry.put("target_word_ids", word.optJSONArray("target_word_ids") ?: JSONArray())
                if (attempt.has("practice_mode")) entry.put("practice_mode", attempt.getString("practice_mode"))
                    .put("recent_reference", attempt.optBoolean("recent_reference"))
                entries.put(entry.put("attempt_id", attemptId)
                    .put("transcript", attempt.optString("transcript"))
                    .put("reference_played", attempt.optBoolean("reference_played"))
                    .put("retest", attempt.optBoolean("retest")).put("created_at", attempt.getString("created_at"))
                    .put("chunk", name).put("audio", audioName)
                    .put("audio_sha256", local.getValue(audioName).sha256()).put("chunk_sha256", digest))
            }
            progress("正在上传 " + id.take(8) + " · " + (index + 1) + "/" + groups.size + " 包")
        }
        currentCoroutineContext().ensureActive()
        val data = JSONObject().put("schema_version", 1).put("batch_id", id).put("attempts", entries)
        val manifestPath = path + "/manifest.json"
        val prevManifest = remoteFile(token, manifestPath, MAX_JSON_BYTES)
        currentCoroutineContext().ensureActive()
        if (prevManifest == null) createOnce(token, manifestPath, data.toString().toByteArray(Charsets.UTF_8))
        else verifyManifest(prevManifest, data, !store.expressionMode && chunkSize == LEGACY_CHUNK_SIZE, store.expressionMode)
        return pairs.size
    }

    private fun readJson(token: String, path: String): JSONObject? =
        remoteFile(token, path, MAX_JSON_BYTES)?.let { JSONObject(it.toString(Charsets.UTF_8)) }

    // Only registered immutable expression IDs are imported. No local numbering or word records are touched.
    suspend fun syncExpressionCatalog(store: PronunciationStore): Int = pronunciationExchange.withLock {
        withContext(Dispatchers.IO) {
            require(store.expressionMode)
            val token = token()
            verify(token)
            val registry = readJson(token, "content/expression-id-registry.json") ?: error("找不到表达题库登记")
            val manifest = readJson(token, "content/manifest.json") ?: error("找不到题库清单")
            require(registry.getInt("schema_version") == 1 && registry.getString("prefix") == "E" &&
                registry.getInt("digits") == 6 && manifest.getInt("schema_version") == 1) { "题库版本不支持" }
            val packs = manifest.getJSONArray("packs").rows().associateBy { it.getString("id") }
            val loaded = HashMap<String, JSONObject>()
            val all = ArrayList<ExpressionPrompt>()
            val allocated = HashSet<Int>()
            for (allocation in registry.getJSONArray("allocations").rows()) {
                currentCoroutineContext().ensureActive()
                val first = expressionNumber(allocation.getString("first"))
                val last = expressionNumber(allocation.getString("last"))
                require(last >= first && last - first < 10000 && last - first + 1 == allocation.getInt("count")) { "编号登记范围无效" }
                require((first..last).all { allocated.add(it) }) { "表达编号重复登记" }
                val packId = allocation.getString("pack_id")
                val entry = packs[packId] ?: continue // A retired pack may be absent; local recordings remain.
                val path = allocation.getString("path")
                require(path == entry.getString("path") && path.matches(Regex("content/drills/[A-Za-z0-9_-]+\\.json"))) { "题库路径不匹配" }
                val type = allocation.getString("expression_type")
                val pack = loaded.getOrPut(path) { readJson(token, path) ?: error("找不到题库：" + packId) }
                require(pack.getInt("schema_version") == 1 && pack.getString("id") == packId) { "题库标识不匹配" }
                val rows = pack.getJSONArray("lines").rows().filter { line ->
                    val id = line.getString("id")
                    id.matches(Regex("E[0-9]{6}")) && expressionNumber(id) in first..last
                }
                require(rows.size == last - first + 1 && rows.map { it.getString("id") }.distinct().size == rows.size) { "题库编号缺失或重复" }
                for (line in rows) {
                    require(line.getString("expression_type") == type) { "表达类型不一致" }
                    val ids = line.optJSONArray("target_word_ids")?.let { a -> (0 until a.length()).map { a.getInt(it) } }.orEmpty()
                    all.add(ExpressionPrompt(line.getString("id"), type, line.getString("text_en"), ids))
                }
            }
            require(allocated.all { it < registry.getInt("next_number") }) { "表达编号登记进度错误" }
            currentCoroutineContext().ensureActive()
            store.mergeExpressions(all)
        }
    }

    // Called only after the separate refill confirmation, never by a score sync.
    suspend fun refillOnRequest(store: PronunciationStore): Int = pronunciationExchange.withLock {
        withContext(Dispatchers.IO) {
            require(!store.expressionMode)
            val state = store.snapshot()
            val vacancies = POOL_SIZE - state.activeWords().size
            if (vacancies <= 0) return@withContext 0
            val ranked = if (state.getJSONArray("candidates").length() >= vacancies) emptyList() else {
                val token = token()
                verify(token)
                val roster = readJson(token, "content/vocabulary/ngsl-derived-top3000-v1.json")
                    ?: error("找不到 NGSL 词表")
                roster.getJSONArray("words").rows().sortedBy { it.getInt("rank") }.map { it.getString("word") }
            }
            currentCoroutineContext().ensureActive()
            store.refillFromRankedRoster(ranked)
        }
    }

    suspend fun pull(store: PronunciationStore, requestedBatchId: String? = null): String = pronunciationExchange.withLock {
        withContext(Dispatchers.IO) {
            val state = store.snapshot()
            val uploaded = state.batches().filter { it.optBoolean("uploaded") }
            val uploadedIds = uploaded.map { it.getString("batch_id") }
            if (requestedBatchId != null && requestedBatchId !in uploadedIds) {
                return@withContext "这批录音尚未确认上传。"
            }
            if (uploadedIds.isEmpty()) return@withContext "还没有已上传的录音。先上传录音，再拉取评分。"
            val token = token()
            verify(token)
            val entries = state.allAttempts()
            val pending = entries.asSequence().filter { (word, a) ->
                !a.withheld() && word.needsPronunciationScorePull(a, store.expressionMode)
            }.map { it.second.optString("batch_id") }.toHashSet()
            val attemptsByBatch = entries.map { it.second }.groupBy { it.optString("batch_id") }
            val failed = ArrayList<String>()
            val reviewWithdrawals = if (requestedBatchId != null) emptySet() else try {
                val index = readJson(token, store.remoteRoot + "/review-withdrawals.json")
                if (index == null) emptySet() else {
                    require(index.getInt("schema_version") == 1) { "撤回索引版本未知" }
                    val entries = index.getJSONArray("batches")
                    require(entries.length() <= 5000) { "撤回索引过大" }
                    entries.strings().toSet().intersect(uploadedIds.toSet())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed.add("撤回索引：" + (e.message ?: "读取失败"))
                emptySet()
            }
            // Check a private withdrawal index even for older batches that locally appear complete.
            val batchIds = requestedBatchId?.let { listOf(it) } ?: (
                uploadedIds.filter { it in reviewWithdrawals } + uploadedIds.filter {
                    it in pending || it == uploadedIds.lastOrNull()
                }
            ).distinct()
            var imported = 0
            var withdrawn = 0
            var found = 0
            var notPublished = 0
            for (id in batchIds) {
                currentCoroutineContext().ensureActive()
                try {
                    val incoming = readJson(token, store.remoteRoot + "/results/" + id + ".json")
                    if (incoming == null) { notPublished++; continue }
                    val isWithdrawal = incoming.opt("review_withdrawn") == true
                    val hashes = attemptsByBatch[id].orEmpty().mapNotNull { a ->
                        // Verify against the local WAV, not a hash echoed by an analysis file.
                        runCatching { a.getString("attempt_id") to store.readAudio(a).sha256() }.getOrNull()
                    }.toMap()
                    currentCoroutineContext().ensureActive()
                    val changed = store.importResult(id, incoming, hashes)
                    if (isWithdrawal) withdrawn += changed else imported += changed
                    found++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed.add(id.take(8) + "：" + (e.message ?: "未知错误"))
                    if (e is HttpFailure && e.status in setOf(401, 403, 429)) break
                }
            }
            currentCoroutineContext().ensureActive()
            // Optional supplementary annotations cover already downloaded grades without touching
            // their original scores. Read only matching WAVs, and skip details already present.
            var supplements = 0
            if (requestedBatchId == null) try {
                val details = readJson(token, store.remoteRoot + "/review-details-v1.json")
                if (details != null) {
                    val wanted = details.getJSONArray("items").rows().mapTo(hashSetOf()) { it.getString("attempt_id") }
                    val hashes = store.snapshot().allAttempts().mapNotNull { (_, a) ->
                        val id = a.getString("attempt_id")
                        if (id !in wanted || a.validReview()?.has("review_detail") != false) return@mapNotNull null
                        currentCoroutineContext().ensureActive()
                        runCatching { id to store.readAudio(a).sha256() }.getOrNull()
                    }.toMap()
                    currentCoroutineContext().ensureActive()
                    if (hashes.isNotEmpty()) supplements = store.importReadingDetails(details, hashes)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed.add("逐词标注暂不可用，已保留评分") }
            // Count recordings with no local result separately from old evidence that may be supplemented.
            // A successful GET/404 is not proof that somebody has (or hasn't) analysed other recordings.
            val scopedIds = requestedBatchId?.let { setOf(it) } ?: uploadedIds.toSet()
            val missingLocal = store.snapshot().allAttempts().count { (_, a) ->
                !a.withheld() && a.optString("batch_id") in scopedIds && a.optJSONObject("result") == null
            }
            buildString {
                when {
                    found == 0 && notPublished == 0 -> append("拉取评分失败，本机已有结果保留。")
                    imported > 0 -> append("本次已拉取 ").append(imported).append(" 条新分析或听辨补充。")
                    withdrawn > 0 -> append("已收到分析撤回通知。")
                    found > 0 -> append("已检查，没有新增评分或听辨补充。")
                }
                if (supplements > 0) append("\n已补充 ").append(supplements).append(" 条原因或逐词标注。")
                if (notPublished > 0) append("已检查的 ").append(notPublished).append(" 批录音未读到评分文件，稍后再查。")
                if (withdrawn > 0) append("\n已撤回 ").append(withdrawn).append(" 条原分析；录音与编号保留。")
                if (missingLocal > 0) append("\n").append(missingLocal).append(" 条已传录音本机还没有结果。")
                if (failed.isNotEmpty()) append("\n以下项目检查失败，可重试：").append(failed.take(3).joinToString("；"))
            }
        }
    }
}
