package com.kienhoang.dualsubreplay.listening

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID

class PronunciationDataTest {
    @get:Rule val tmp = TemporaryFolder()
    // No microphone, PAT, GitHub writes, or user recordings. Use an ASCII-only synthetic roster.
    private val core = (1..358).map { "word" + alphabetic(it) } + listOf("decide", "language")

    private fun alphabetic(input: Int): String {
        var value = input
        val output = StringBuilder()
        while (value > 0) { output.append(('a'.code + value.mod(26)).toChar()); value /= 26 }
        return output.toString()
    }

    private fun syntheticWav(): ByteArray = ByteBuffer.allocate(44 + 8000).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(36 + 8000).put("WAVEfmt ".toByteArray())
        .putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000)
        .putShort(2).putShort(16).put("data".toByteArray()).putInt(8000)
        .apply { repeat(4000) { putShort(if (it % 16 < 8) 1600.toShort() else (-1600).toShort()) } }.array()

    private fun hash(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun item(word: JSONObject, attempt: JSONObject, status: String): JSONObject =
        JSONObject().put("attempt_id", attempt.getString("attempt_id"))
            .put("word_id", word.wordId()).put("word", word.wordText())
            .put("status", status).put("audio_reviewed", true).put("audio_sha256", hash(syntheticWav()))
            .put("evidence", "测试标记，不代表真实语音判断").put("note", "测试")

    private fun result(batch: String, vararg items: JSONObject, candidates: List<String> = emptyList()): JSONObject =
        JSONObject().put("schema_version", 1).put("batch_id", batch).put("items", JSONArray(items.toList()))
            .put("candidates", JSONArray(candidates))

    private fun uploadSynthetic(store: PronunciationStore): String {
        val ids = store.snapshot().allAttempts().mapTo(HashSet()) { (_, a) -> a.getString("attempt_id") }
        return store.prepareBatches(ids).last().also { store.markUploaded(it) }
    }

    @Test fun deferredWordsFreeCapacityWithoutDeletingHistoryOrChangingSubmission() {
        val dir = tmp.newFolder()
        val roster = core + "skylight"
        var store = PronunciationStore.isolated(dir, roster)
        val wav = syntheticWav()
        store.addAttempt(1, "unchanged", false, wav, false)
        val before = store.snapshot().words().first().attempts().single()
        val parked = store.setDeferred(1, true)
        assertEquals(361, parked.activeWords().size)
        store.refillFromRankedRoster(emptyList())
        val after = store.snapshot()
        assertEquals(362, after.activeWords().size)
        assertEquals(363, after.activeWords().last().wordId())
        assertEquals("skylight", after.activeWords().last().wordText())
        assertEquals(listOf(1), after.deferredWords().map { it.wordId() })
        assertEquals(before.toString(), after.deferredWords().single().attempts().single().toString())
        store = PronunciationStore.isolated(dir, roster)
        assertArrayEquals(wav, store.readAudio(before))
        val batch = uploadSynthetic(store)
        val restored = store.setDeferred(1, false)
        assertEquals(363, restored.activeWords().size)
        assertEquals(1, restored.activeWords().first().wordId())
        assertTrue(restored.deferredWords().isEmpty())
        assertEquals(batch, restored.activeWords().first().attempts().single().getString("batch_id"))
    }

    @Test fun onlyNewVerifiedEvidenceCanScorePriorBlindListeningOfDeferredWord() {
        val store = PronunciationStore.isolated(tmp.newFolder(), core)
        store.addAttempt(2, "", true, syntheticWav(), false)
        val batch = uploadSynthetic(store)
        val word = store.setDeferred(2, true).deferredWords().single()
        val attempt = word.attempts().single()
        val id = attempt.getString("attempt_id")
        val hashes = mapOf(id to hash(syntheticWav()))
        val blind = item(word, attempt, "uncertain").put("heard",
            PronunciationHeard("ipa_estimate", "dʒɑvə", "", emptyList()).asJson())
        val first = result(batch, blind)
        assertEquals(1, store.importResult(batch, first, hashes))
        assertEquals(0, store.importResult(batch, result(batch, item(word, attempt, "green")), hashes))
        val later = item(word, attempt, "green").put("evidence", "有新的原音判断依据")
        assertEquals(0, store.importResult(batch, result(batch, later), emptyMap()))
        assertEquals(1, store.importResult(batch, result(batch, later), hashes))
        val revised = store.snapshot().deferredWords().single().latest()!!.getJSONObject("result")
        assertEquals("assisted", revised.getString("status"))
        assertEquals("uncertain", revised.getJSONObject("prior_listening").getString("status"))
        assertEquals("dʒɑvə", revised.getJSONObject("heard").getString("ipa"))
        assertEquals(0, store.importResult(batch, result(batch, later.put("status", "red")), hashes))
    }

    @Test fun bundledPhonemeCanOpenAsAnUncompressedAndroidAsset() {
        val assets = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.assets
        val paths = assets.list("pronunciation-phones").orEmpty().filter { it.endsWith(".ogg") }
        assertTrue(paths.size > 39)
        paths.forEach { file ->
            assets.openFd("pronunciation-phones/$file").use { assertTrue(it.length > 1024) }
            assets.open("pronunciation-phones/$file").use {
                assertEquals("OggS", String(it.readNBytes(4), Charsets.US_ASCII))
            }
        }
    }

    @Test fun firstInstallNumbersEveryOriginalWord() {
        val store = PronunciationStore.isolated(tmp.newFolder(), core)
        val words = store.snapshot().activeWords()
        assertEquals(362, words.size)
        assertEquals((1..362).toList(), words.map { it.wordId() })
        assertEquals(listOf("driver", "Java") + core, words.map { it.wordText() })
    }

    @Test fun legacyMigrationPreservesIdsAndQueuesCandidatesUntilExplicitRefill() {
        val dir = tmp.newFolder()
        val words = (listOf("driver", "Java") + core).take(360).mapIndexed { index, word ->
            JSONObject().put("word_id", index + 1).put("word", word).put("attempts", JSONArray())
        }
        val attempt = JSONObject().put("attempt_id", UUID.randomUUID().toString())
            .put("transcript", "").put("reference_played", false).put("created_at", "2026-12-01T02:30:00Z")
        words[1].getJSONArray("attempts").put(attempt)
        val old = JSONObject().put("schema_version", 1).put("next_word_id", 361).put("words", JSONArray(words))
            .put("candidates", JSONArray(listOf("decide", "language", "drizzle"))).put("batches", JSONArray())
        File(dir, "state.json").writeText(old.toString())
        val wav = File(dir, attempt.getString("attempt_id") + ".wav")
        wav.writeBytes(syntheticWav())
        val upgraded = PronunciationStore.isolated(dir, core)
        val state = upgraded.snapshot()
        assertEquals(360, state.activeWords().size)
        assertEquals(361, state.getInt("next_word_id"))
        assertEquals(listOf("decide", "language", "drizzle"), state.getJSONArray("candidates").strings())
        assertEquals(attempt.toString(), state.words()[1].attempts().single().toString())
        assertArrayEquals(syntheticWav(), wav.readBytes())
        assertEquals(state.toString(), PronunciationStore.isolated(dir, core).snapshot().toString())
    }

    @Test fun oldGreenCannotHideNewAttemptAndAssistedDoesNotArchive() {
        val store = PronunciationStore.isolated(tmp.newFolder(), core)
        store.addAttempt(1, "", false, syntheticWav(), false)
        val oldBatch = uploadSynthetic(store)
        store.addAttempt(1, "IME ignored", true, syntheticWav(), false)
        val newBatch = uploadSynthetic(store)
        val word = store.snapshot().activeWords().first()
        val first = word.attempts().first()
        val last = word.attempts().last()
        val hashes = word.attempts().associate { it.getString("attempt_id") to hash(syntheticWav()) }
        store.importResult(oldBatch, result(oldBatch, item(word, first, "green")), hashes)
        assertEquals("pending", store.snapshot().displayStatus(store.snapshot().words().first()))
        store.importResult(newBatch, result(newBatch, item(word, last, "green")), hashes)
        assertEquals("assisted", store.snapshot().words().first().outcome())
        assertTrue(store.snapshot().completedWords().isEmpty())
        assertEquals("green", store.snapshot().words().first().attempts().first().getJSONObject("result").getString("status"))
    }

    @Test fun noEvidenceNoGreenAndVerifiedCorrectionArchivesThenRetestDoesNotReopen() {
        val store = PronunciationStore.isolated(tmp.newFolder(), core)
        store.addAttempt(1, "", false, syntheticWav(), false)
        val batch = uploadSynthetic(store)
        val word = store.snapshot().words().first()
        val attempt = word.attempts().single()
        val id = attempt.getString("attempt_id")
        val good = item(word, attempt, "green").put("score", 96)
        val bad = JSONObject(good.toString()).put("audio_sha256", "wrong")
        val hashes = mapOf(id to hash(syntheticWav()))
        assertEquals(1, store.importResult(batch, result(batch, bad), hashes))
        assertEquals("uncertain", store.snapshot().words().first().outcome())
        assertEquals(362, store.snapshot().activeWords().size)
        assertEquals(1, store.importResult(batch, result(batch, good, candidates = listOf("drive", "driver")), hashes))
        assertTrue(store.snapshot().completedWords().isEmpty())
        assertEquals(96, store.snapshot().activeWords().first().wordScore())
        store.setMembership(setOf(1), "completed")
        assertEquals(361, store.snapshot().activeWords().size)
        store.refillFromRankedRoster(listOf("drive"))
        assertEquals("green", store.snapshot().completedWords().single().outcome())
        assertEquals("drive", store.snapshot().activeWords().last().wordText())
        assertEquals(363, store.snapshot().activeWords().last().wordId())
        assertEquals(0, store.importResult(batch, result(batch, item(word, attempt, "red")), hashes))
        store.addAttempt(1, "", false, syntheticWav(), true)
        val retestBatch = uploadSynthetic(store)
        val archived = store.snapshot().completedWords().single()
        val retest = archived.attempts().last()
        store.importResult(retestBatch, result(retestBatch, item(archived, retest, "yellow")),
            mapOf(retest.getString("attempt_id") to hash(syntheticWav())))
        assertEquals(362, store.snapshot().activeWords().size)
        assertEquals("yellow", store.snapshot().completedWords().single().latestRetest()?.getJSONObject("result")?.getString("status"))
    }

    @Test fun numericScoreAcceptsZeroAndHundredButRejectsUnverifiedOrInvalid() {
        val grade = JSONObject().put("status", "green")
        assertTrue(grade.numericPronunciationScore() == null)
        assertTrue(grade.put("score", 0).numericPronunciationScore() == 0)
        assertTrue(grade.put("score", 100).numericPronunciationScore() == 100)
        assertTrue(grade.put("score", 101).numericPronunciationScore() == null)
        assertTrue(grade.put("score", -1).numericPronunciationScore() == null)
        assertTrue(grade.put("score", "90").numericPronunciationScore() == null)
        assertTrue(grade.put("score", 90).put("provisional", true).numericPronunciationScore() == null)
        assertTrue(grade.put("provisional", false).put("status", "uncertain").numericPronunciationScore() == null)
    }

    @Test fun explicitBatchArchivePreservesIdsAndWaitsForRefill() {
        val store = PronunciationStore.isolated(tmp.newFolder(), core + "skylight")
        val before = store.snapshot().words().map { it.wordId() }
        store.setMembership(setOf(1, 2), "completed")
        assertEquals(listOf(1, 2), store.snapshot().completedWords().map { it.wordId() })
        assertEquals(360, store.snapshot().activeWords().size)
        assertEquals(before, store.snapshot().words().map { it.wordId() })
        store.setMembership(setOf(1, 2), "active")
        assertEquals(362, store.snapshot().activeWords().size)
        assertTrue(store.snapshot().completedWords().isEmpty())
        assertEquals(before, store.snapshot().words().map { it.wordId() })
    }

    @Test fun capsNewBatchesAndSkipsMissingOrWithheldAudio() {
        val store = PronunciationStore.isolated(tmp.newFolder(), core)
        for (i in 1..84) store.addAttempt(i, "", false, syntheticWav(), false)
        val entries = store.snapshot().allAttempts().map { it.second }
        val ids = entries.mapTo(HashSet()) { it.getString("attempt_id") }
        store.setWithheld(entries.first().getString("attempt_id"), true)
        store.audioFile(entries[1].getString("attempt_id")).delete()
        val chunks = store.prepareBatches(ids)
        assertEquals(2, chunks.size)
        val stored = store.snapshot().allAttempts().map { it.second }
        assertEquals(80, stored.count { it.optString("batch_id") == chunks[0] })
        assertEquals(2, stored.count { it.optString("batch_id") == chunks[1] })
        assertEquals(2, stored.count { it.optString("batch_id").isEmpty() })
        assertEquals(chunks, store.prepareBatches(ids))
    }

    @Test fun silentOrBriefCaptureNeverQualifies() {
        val silent = PronunciationVoiceGate()
        repeat(250) { silent.add(512, 0f) }
        assertFalse(silent.audible())
        assertFalse(silent.readyToStop())
        val voiced = PronunciationVoiceGate()
        voiced.add(512, 0.05f)
        assertFalse(voiced.audible())
        repeat(4) { voiced.add(512, 0.05f) }
        assertTrue(voiced.audible())
        assertFalse(voiced.readyToStop())
        repeat(24) { voiced.add(512, 0f) }
        assertTrue(voiced.readyToStop())
    }
    private class FakeGitHub {
        val written = LinkedHashMap<String, ByteArray>()
        val calls = ArrayList<Pair<String, String>>()
        var timeoutAfterChunkPut = false
        var isPrivate = true
        val errors = HashMap<String, Int>()

        private fun ghSha(bytes: ByteArray): String {
            val prefix = ("blob " + bytes.size + "\u0000").toByteArray()
            return MessageDigest.getInstance("SHA-1").digest(prefix + bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        }

        fun open(url: java.net.URL): java.net.HttpURLConnection = object : java.net.HttpURLConnection(url) {
            val sent = java.io.ByteArrayOutputStream()
            var response = ByteArray(0)
            override fun connect() = Unit
            override fun usingProxy() = false
            override fun disconnect() = Unit
            override fun getOutputStream() = sent
            override fun getInputStream() = response.inputStream()
            private fun metadata(bytes: ByteArray) = JSONObject().put("sha", ghSha(bytes)).put("size", bytes.size)
            override fun getResponseCode(): Int {
                check(url.host == "api.github.com")
                check(getRequestProperty("Authorization") == "Bearer test-token")
                val prefix = "/repos/z2846852/english"
                val suffix = url.path.removePrefix(prefix)
                check(url.path.startsWith(prefix))
                calls.add(requestMethod to suffix)
                errors[suffix]?.let { return it }
                if (suffix.isBlank()) {
                    response = JSONObject().put("full_name", "z2846852/english").put("private", isPrivate).toString().toByteArray()
                    return 200
                }
                check(suffix.startsWith("/contents/"))
                if (requestMethod == "GET") {
                    val file = written[suffix] ?: return 404
                    response = if (getRequestProperty("Accept") == "application/vnd.github.raw+json") file else metadata(file).toString().toByteArray()
                    return 200
                }
                check(requestMethod == "PUT")
                if (written.containsKey(suffix)) return 409
                val json = JSONObject(sent.toString(Charsets.UTF_8.name()))
                check(json.getString("branch") == "main" && !json.has("sha"))
                val bytes = java.util.Base64.getDecoder().decode(json.getString("content"))
                written[suffix] = bytes
                if (timeoutAfterChunkPut && suffix.endsWith(".zip")) {
                    timeoutAfterChunkPut = false
                    throw java.net.SocketTimeoutException("synthetic accepted-then-timeout")
                }
                response = JSONObject().put("content", metadata(bytes)).toString().toByteArray()
                return 201
            }
        }
    }

    @Test fun pullingWithoutAnyUploadedAudioStaysLocal() = kotlinx.coroutines.runBlocking {
        val store = PronunciationStore.isolated(tmp.newFolder(), core)
        store.addAttempt(1, "", false, syntheticWav(), false)
        val cloud = PronunciationCloud({ error("must not ask for a credential") }, { error("must not connect") })
        assertTrue(cloud.pull(store).contains("先上传录音"))
        assertTrue(cloud.pull(store, "absent").contains("尚未确认上传"))
    }

    @Test fun pullDistinguishesMissingFailedPartialAndUnchangedWithoutInventingScores() = kotlinx.coroutines.runBlocking {
        val store = PronunciationStore.isolated(tmp.newFolder(), core)
        store.addAttempt(1, "", false, syntheticWav(), false)
        store.addAttempt(2, "", false, syntheticWav(), false)
        val batch = uploadSynthetic(store)
        val git = FakeGitHub()
        val cloud = PronunciationCloud({ "test-token" }, git::open)
        val path = "/contents/data/pronunciation/results/$batch.json"
        val revision = store.changes.value
        git.errors[path] = 503
        val failed = cloud.pull(store)
        assertTrue(failed, failed.contains("失败") && !failed.contains("未读到评分文件"))
        assertEquals(revision, store.changes.value)
        git.errors[path] = 403
        val forbidden = cloud.pull(store)
        assertTrue(forbidden, forbidden.contains("仓库权限") && !forbidden.contains("未读到评分文件"))
        assertEquals(revision, store.changes.value)
        git.errors.clear()
        val missing = cloud.pull(store)
        assertTrue(missing, missing.contains("未读到评分文件") && missing.contains("2 条已传录音"))
        assertEquals(revision, store.changes.value)
        val (one, attempt) = store.snapshot().allAttempts().first()
        git.written[path] = result(batch, item(one, attempt, "green").put("score", 87)).toString().toByteArray()
        val partial = cloud.pull(store)
        assertTrue(partial, partial.contains("1 条新分析") && partial.contains("1 条已传录音"))
        val reviewed = store.changes.value
        val again = cloud.pull(store)
        assertTrue(again, again.contains("没有新增") && again.contains("1 条已传录音"))
        assertEquals(reviewed, store.changes.value)
        assertEquals(listOf(87, null), store.snapshot().words().take(2).map { it.wordScore() })
        assertTrue(git.calls.all { (method, _) -> method == "GET" })
    }

    @Test fun syntheticRoundTripAndVerifiedRetryUseRealTransportCode() = kotlinx.coroutines.runBlocking {
        val store = PronunciationStore.isolated(tmp.newFolder(), core)
        store.addAttempt(1, "", false, syntheticWav(), false)
        val a = store.snapshot().allAttempts().single().second
        val id = a.getString("attempt_id")
        val git = FakeGitHub()
        val cloud = PronunciationCloud({ "test-token" }, git::open)
        git.isPrivate = false
        assertTrue(runCatching { cloud.upload(store, setOf(id)) {} }.isFailure)
        assertFalse(git.calls.any { (method, _) -> method == "PUT" })
        git.isPrivate = true
        git.timeoutAfterChunkPut = true
        assertTrue(cloud.upload(store, setOf(id)) {}.contains("已验证上传 1 条"))
        val files = git.written.keys.toList()
        assertTrue(files[0].endsWith("chunk-001.zip"))
        assertTrue(files[1].endsWith("manifest.json"))
        val remote = JSONObject(git.written.getValue(files[1]).toString(Charsets.UTF_8))
        val batch = remote.getString("batch_id")
        val entry = remote.getJSONArray("attempts").getJSONObject(0)
        assertEquals(id, entry.getString("attempt_id"))
        assertEquals(hash(syntheticWav()), entry.getString("audio_sha256"))
        assertEquals(hash(git.written.getValue(files[0])), entry.getString("chunk_sha256"))
        val zip = java.util.zip.ZipInputStream(git.written.getValue(files[0]).inputStream())
        zip.use { assertEquals(id + ".wav", it.nextEntry.name); assertArrayEquals(syntheticWav(), it.readBytes()) }

        val word = store.snapshot().words().first()
        git.written["/contents/data/pronunciation/results/" + batch + ".json"] =
            result(batch, item(word, a, "green"), candidates = listOf("drive")).toString().toByteArray()
        assertTrue(cloud.pull(store).contains("1 条新分析"))
        assertTrue(store.snapshot().completedWords().isEmpty())
        store.setMembership(setOf(1), "completed")
        assertTrue(cloud.pull(store).contains("没有新增评分"))
        assertEquals("green", store.snapshot().completedWords().single().outcome())
        assertEquals(361, store.snapshot().activeWords().size)
        assertEquals(362, store.snapshot().words().size)
        assertTrue(cloud.pull(store).contains("没有新增评分"))
        assertEquals(2, git.calls.count { (method, _) -> method == "PUT" })
    }


    @Test fun expressionCatalogAndRawTransportStaySeparateFromWordIds() = kotlinx.coroutines.runBlocking {
        val dir = tmp.newFolder()
        val store = PronunciationStore.isolatedExpressions(dir)
        val words = PronunciationStore.isolated(tmp.newFolder(), core)
        val originalWordState = words.snapshot().toString()
        val git = FakeGitHub()
        val cloud = PronunciationCloud({ "test-token" }, git::open)
        git.written["/contents/content/expression-id-registry.json"] =
            """{"schema_version":1,"prefix":"E","digits":6,"next_number":3,"allocations":[{"first":"E000001","last":"E000001","count":1,"pack_id":"synthetic","path":"content/drills/synthetic.json","expression_type":"sentence"},{"first":"E000002","last":"E000002","count":1,"pack_id":"synthetic","path":"content/drills/synthetic.json","expression_type":"phrase"}]}""".toByteArray()
        git.written["/contents/content/manifest.json"] =
            """{"schema_version":1,"packs":[{"id":"synthetic","path":"content/drills/synthetic.json"}]}""".toByteArray()
        val packPath = "/contents/content/drills/synthetic.json"
        val pack = """{"schema_version":1,"id":"synthetic","lines":[{"id":"E000001","expression_type":"sentence","text_en":"Synthetic test sentence.","target_word_ids":[1]},{"id":"E000002","expression_type":"phrase","text_en":"test phrase"}]}"""
        git.written[packPath] = pack.toByteArray()
        assertEquals(2, cloud.syncExpressionCatalog(store))
        assertEquals(0, cloud.syncExpressionCatalog(store))
        assertEquals(listOf("E000001", "E000002"), store.snapshot().words().map { it.expressionId() })
        assertEquals(listOf("sentence", "phrase"), store.snapshot().words().map { it.expressionType() })
        store.addAttempt(1, "", false, syntheticWav(), false)
        val attempts = store.snapshot().allAttempts().map { it.second }
        val id = attempts.first().getString("attempt_id")
        git.written[packPath] = pack.replace("Synthetic test sentence.", "Changed identity.").toByteArray()
        assertTrue(runCatching { cloud.syncExpressionCatalog(store) }.isFailure)
        git.written[packPath] = pack.toByteArray()
        assertEquals(0, cloud.syncExpressionCatalog(store))
        assertEquals(1, store.snapshot().words().first().attempts().size)
        assertTrue(cloud.upload(store, setOf(id)) {}.contains("已验证上传 1 条"))
        store.addAttempt(1, "", true, syntheticWav(), false)
        val files = git.written.keys.filter { it.contains("/submissions/") }
        assertEquals(2, files.size)
        assertTrue(files.all { it.startsWith("/contents/data/expression-pronunciation/") })
        val manifest = JSONObject(git.written.getValue(files.last()).toString(Charsets.UTF_8))
        val batch = manifest.getString("batch_id")
        val entry = manifest.getJSONArray("attempts").getJSONObject(0)
        assertEquals("E000001", entry.getString("expression_id"))
        assertEquals("sentence", entry.getString("expression_type"))
        assertEquals("Synthetic test sentence.", entry.getString("text_en"))
        assertEquals(1, entry.getJSONArray("target_word_ids").getInt(0))
        assertFalse(entry.has("word_id"))
        assertEquals(hash(syntheticWav()), entry.getString("audio_sha256"))
        val grade = JSONObject(entry.toString()).put("status", "green").put("score", 91)
            .put("audio_reviewed", true).put("evidence", "synthetic test proof")
            .put("heard_text", "Synthetic test sentence.")
            .put("subscores", JSONObject().put("target_words", 90).put("intelligibility", 93).put("fluency", 89))
        val resultPath = "/contents/data/expression-pronunciation/results/" + batch + ".json"
        git.written[resultPath] = result(batch, grade).toString().toByteArray()
        assertTrue(cloud.pull(store).contains("1 条新分析"))
        assertTrue(cloud.pull(store).contains("没有新增评分"))
        val restored = PronunciationStore.isolatedExpressions(dir)
        val history = restored.snapshot().words().first().attempts()
        assertEquals(2, history.size)
        assertEquals(91, history.first().getJSONObject("result").numericPronunciationScore())
        assertEquals(89, history.first().getJSONObject("result").getJSONObject("subscores").getInt("fluency"))
        assertTrue(history.last().optJSONObject("result") == null)
        assertTrue(history.last().optBoolean("reference_played"))
        assertArrayEquals(syntheticWav(), restored.readAudio(history.first()))
        assertEquals(originalWordState, words.snapshot().toString())
    }

    @Test fun expressionRerecordReplacesOnlyUnfrozenDraftAndDeleteNeverTouchesFrozen() {
        val dir = tmp.newFolder()
        val store = PronunciationStore.isolatedExpressions(dir)
        store.mergeExpressions(listOf(ExpressionPrompt("E000001", "sentence", "Synthetic sentence.")))
        fun ids() = store.snapshot().allAttempts().map { it.second.getString("attempt_id") }
        store.addAttempt(1, "", false, syntheticWav(), false)
        val first = ids().single()
        assertTrue(runCatching { store.addAttempt(1, "", true, byteArrayOf(), false) }.isFailure)
        assertEquals(listOf(first), ids())
        assertTrue(store.audioFile(first).exists())
        store.addAttempt(1, "", true, syntheticWav(), false)
        val replacement = ids().single()
        assertNotEquals(first, replacement)
        assertFalse(store.audioFile(first).exists())
        assertTrue(store.audioFile(replacement).exists())
        assertEquals(1, store.prepareBatches(setOf(replacement)).size)
        assertTrue(runCatching { store.deleteExpressionDraft(replacement) }.isFailure)
        store.addAttempt(1, "", false, syntheticWav(), false)
        val draft = ids().last()
        assertEquals(listOf(replacement, draft), ids())
        assertTrue(store.deleteExpressionDraft(draft))
        assertFalse(store.audioFile(draft).exists())
        assertEquals(listOf(replacement), ids())
        assertTrue(store.audioFile(replacement).exists())
        assertEquals(listOf(replacement), PronunciationStore.isolatedExpressions(dir)
            .snapshot().allAttempts().map { it.second.getString("attempt_id") })
    }

    @Test fun bothAnalysisButtonsKeepVacanciesEvenWithCandidatesOrMissingResults() = kotlinx.coroutines.runBlocking {
        for (targeted in listOf(false, true)) {
            val dir = tmp.newFolder()
            val roster = core + "skylight"
            val store = PronunciationStore.isolated(dir, roster)
            store.addAttempt(1, "my draft", false, syntheticWav(), false)
            val batch = uploadSynthetic(store)
            store.setMembership(setOf(1), "completed")
            store.setDeferred(2, true)
            val before = store.snapshot()
            val word = before.completedWords().single()
            val attempt = word.attempts().single()
            val git = FakeGitHub()
            val cloud = PronunciationCloud({ "test-token" }, git::open)
            val requested = if (targeted) batch else null
            val path = "/contents/data/pronunciation/results/$batch.json"
            git.written["/contents/content/vocabulary/ngsl-derived-top3000-v1.json"] =
                """{"words":[{"rank":1,"word":"water"}]}""".toByteArray()
            assertTrue(cloud.pull(store, requested).contains("未读到评分文件"))
            assertEquals(before.toString(), store.snapshot().toString())
            git.written[path] = result(batch, item(word, attempt, "green").put("score", 93),
                candidates = if (targeted) listOf("drive") else emptyList()).toString().toByteArray()
            assertTrue(cloud.pull(store, requested).contains("1 条新分析"))
            val after = store.snapshot()
            assertEquals(93, after.completedWords().single().wordScore())
            assertEquals(before.words().map { it.wordId() to it.wordText() }, after.words().map { it.wordId() to it.wordText() })
            assertEquals(before.getInt("next_word_id"), after.getInt("next_word_id"))
            assertEquals(listOf("skylight"), after.getJSONArray("candidates").strings())
            assertEquals(listOf(1), after.completedWords().map { it.wordId() })
            assertEquals(listOf(2), after.deferredWords().map { it.wordId() })
            assertEquals(360, after.activeWords().size)
            assertEquals("my draft", after.completedWords().single().attempts().single().getString("transcript"))
            assertArrayEquals(syntheticWav(), store.readAudio(attempt))
            assertTrue(cloud.pull(store, requested).contains("没有新增评分"))
            assertEquals(after.toString(), PronunciationStore.isolated(dir, roster).snapshot().toString())
            assertFalse(git.calls.any { (method, url) -> method != "GET" || url.contains("vocabulary/") })
        }
    }

    @Test fun syncingWhileAllWordsAreArchivedNeverRepopulatesThePool() = kotlinx.coroutines.runBlocking {
        val store = PronunciationStore.isolated(tmp.newFolder(), core)
        store.addAttempt(1, "", false, syntheticWav(), false)
        val batch = uploadSynthetic(store)
        val all = store.snapshot().words().mapTo(HashSet()) { it.wordId() }
        val word = store.setMembership(all, "completed").words().first()
        val git = FakeGitHub()
        git.written["/contents/data/pronunciation/results/$batch.json"] =
            result(batch, item(word, word.attempts().single(), "yellow").put("score", 66),
                candidates = listOf("drive")).toString().toByteArray()
        val cloud = PronunciationCloud({ "test-token" }, git::open)
        assertTrue(cloud.pull(store).contains("1 条新分析"))
        assertTrue(store.snapshot().activeWords().isEmpty())
        assertEquals(66, store.snapshot().completedWords().first().wordScore())
        assertEquals(all, store.snapshot().completedWords().mapTo(HashSet()) { it.wordId() })
        assertEquals(0, store.snapshot().getJSONArray("candidates").length())
    }

    @Test fun onlyExplicitRefillUsesTheQueueAndRankedRoster() = kotlinx.coroutines.runBlocking {
        val store = PronunciationStore.isolated(tmp.newFolder(), core + "skylight")
        store.setMembership(setOf(1, 2), "completed")
        val git = FakeGitHub()
        val roster = "/contents/content/vocabulary/ngsl-derived-top3000-v1.json"
        git.written[roster] = """{"words":[{"rank":3,"word":"late"},{"rank":2,"word":"water"},{"rank":1,"word":"Driver"}]}""".toByteArray()
        val cloud = PronunciationCloud({ "test-token" }, git::open)
        assertEquals(2, cloud.refillOnRequest(store))
        assertEquals(listOf(363 to "skylight", 364 to "water"), store.snapshot().words().takeLast(2).map { it.wordId() to it.wordText() })
        assertEquals(listOf(1, 2), store.snapshot().completedWords().map { it.wordId() })
        assertEquals(0, cloud.refillOnRequest(store))
        assertEquals(1, git.calls.count { (_, path) -> path == roster })
        assertTrue(git.calls.all { (method, _) -> method == "GET" })
    }

    @Test fun incompatibleChunkDoesNotStopGoodBatchOrPublishWrongManifest() = kotlinx.coroutines.runBlocking {
        val store = PronunciationStore.isolated(tmp.newFolder(), core)
        for (id in 1..81) store.addAttempt(id, "", false, syntheticWav(), false)
        val consented = store.snapshot().allAttempts().mapTo(HashSet()) { it.second.getString("attempt_id") }
        val batches = store.prepareBatches(consented)
        val git = FakeGitHub()
        val cloud = PronunciationCloud({ "test-token" }, git::open)
        val root = "/contents/data/pronunciation/submissions/"
        val zipped = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(zipped).use { zip ->
            for (attemptId in consented.take(10)) {
                zip.putNextEntry(java.util.zip.ZipEntry(attemptId + ".wav"))
                zip.write(syntheticWav())
                zip.closeEntry()
            }
        }
        val source = zipped.toByteArray()
        git.written[root + batches[0] + "/chunk-001.zip"] = source.copyOf(source.size - 22)
        assertTrue(cloud.upload(store, consented) {}.contains("已验证上传 1 条"))
        assertFalse(git.written.containsKey(root + batches[0] + "/manifest.json"))
        assertTrue(git.written.containsKey(root + batches[1] + "/manifest.json"))
        assertFalse(store.snapshot().batches().first().optBoolean("uploaded"))
        assertTrue(store.snapshot().batches().last().optBoolean("uploaded"))
    }
    @Test fun indexedWithdrawalRechecksOldCompletedBatchWithoutTouchingWaveOrIds() = kotlinx.coroutines.runBlocking {
        val store = PronunciationStore.isolated(tmp.newFolder(), core)
        store.addAttempt(1, "", false, syntheticWav(), false)
        val firstBatch = uploadSynthetic(store)
        val word = store.snapshot().words().first()
        val attempt = word.attempts().single()
        val id = attempt.getString("attempt_id")
        val hashes = mapOf(id to hash(syntheticWav()))
        val original = result(firstBatch, item(word, attempt, "green"), candidates = listOf("drive"))
            .put("summary", "old analysis").put("reinforcement", "old guidance")
        store.importResult(firstBatch, original, hashes)
        store.setMembership(setOf(1), "completed")
        store.refillFromRankedRoster(listOf("drive"))
        assertEquals(363, store.snapshot().words().size)
        assertEquals("green", store.snapshot().words().first().outcome())
        store.addAttempt(2, "", false, syntheticWav(), false)
        val later = uploadSynthetic(store)
        assertNotEquals(firstBatch, later)
        val idsBefore = store.snapshot().words().map { it.wordId() }
        val git = FakeGitHub()
        val cloud = PronunciationCloud({ "test-token" }, git::open)
        val root = "/contents/data/pronunciation/"
        val withdrawalItem = item(word, attempt, "uncertain").put("audio_reviewed", false).put("evidence", "")
        val withdrawal = result(firstBatch, withdrawalItem).put("review_withdrawn", true)
            .put("withdrawal_reason", "synthetic withdrawal, original not heard")
        git.written[root + "results/" + firstBatch + ".json"] = withdrawal.toString().toByteArray()
        val indexPath = root + "review-withdrawals.json"
        git.written[indexPath] = JSONObject().put("schema_version", 1)
            .put("batches", JSONArray(listOf(firstBatch, UUID.randomUUID().toString()))).toString().toByteArray()
        assertTrue(cloud.pull(store).contains("已撤回 1 条"))
        val after = store.snapshot()
        assertEquals(idsBefore, after.words().map { it.wordId() })
        assertEquals(362, after.activeWords().size)
        assertEquals(listOf(1), after.completedWords().map { it.wordId() })
        assertEquals("uncertain", after.words().first().outcome())
        val changed = after.words().first().attempts().single().getJSONObject("result")
        assertTrue(changed.getBoolean("provisional"))
        assertTrue(changed.getBoolean("withdrawn"))
        assertEquals("", changed.getString("evidence"))
        assertEquals(0, changed.getJSONArray("error_tags").length())
        assertEquals("synthetic withdrawal, original not heard", after.batches().first().getString("summary"))
        assertFalse(after.batches().first().has("reinforcement"))
        assertEquals("pending", after.displayStatus(after.words()[1]))
        assertArrayEquals(syntheticWav(), store.audioFile(id).readBytes())
        assertFalse(cloud.pull(store).contains("已撤回"))
        assertEquals(after.toString(), store.snapshot().toString())

        git.written[root + "results/" + firstBatch + ".json"] = original.toString().toByteArray()
        assertTrue(cloud.pull(store).contains("1 条新分析"))
        assertEquals("green", store.snapshot().words().first().outcome())
        assertEquals(362, store.snapshot().activeWords().size)
        // Replaying the same old correction cannot revoke a new verified result.
        assertEquals(0, store.importResult(firstBatch, withdrawal, hashes))
        assertEquals("green", store.snapshot().words().first().outcome())
    }

    @Test fun withdrawalRejectsAnyBadDigestThenCanStripKnownScoreWithoutLocalWav() {
        val store = PronunciationStore.isolated(tmp.newFolder(), core)
        store.addAttempt(1, "", false, syntheticWav(), false)
        store.addAttempt(2, "", false, syntheticWav(), false)
        val batch = uploadSynthetic(store)
        val w = store.snapshot().words().take(2)
        val a = w.map { it.attempts().single() }
        val hashes = a.associate { it.getString("attempt_id") to hash(syntheticWav()) }
        store.importResult(batch, result(batch, item(w[0], a[0], "green"), item(w[1], a[1], "red")),
            hashes)
        val one = item(w[0], a[0], "uncertain").put("audio_reviewed", false).put("evidence", "")
        val two = item(w[1], a[1], "uncertain").put("audio_reviewed", false).put("evidence", "")
        val bad = JSONObject(two.toString()).put("audio_sha256", "0".repeat(64))
        val before = store.snapshot().toString()
        assertTrue(runCatching { store.importResult(batch, result(batch, one, bad).put("review_withdrawn", true),
            hashes) }.isFailure)
        assertEquals(before, store.snapshot().toString())
        store.audioFile(a[0].getString("attempt_id")).delete()
        assertEquals(2, store.importResult(batch, result(batch, one, two).put("review_withdrawn", true),
            emptyMap()))
        assertEquals(listOf("uncertain", "uncertain"), store.snapshot().words().take(2).map { it.outcome() })
    }

    @Test fun verifiedHearingSupplementsAnOldGradeWithoutReplacingIt() = kotlinx.coroutines.runBlocking {
        val store = PronunciationStore.isolated(tmp.newFolder(), core)
        store.addAttempt(1, "", false, syntheticWav(), false)
        val batch = uploadSynthetic(store)
        val word = store.snapshot().words().first()
        val attempt = word.attempts().single()
        val id = attempt.getString("attempt_id")
        val hashes = mapOf(id to hash(syntheticWav()))
        val old = result(batch, item(word, attempt, "green"), candidates = listOf("drive")).put("summary", "old summary")
        store.importResult(batch, old, hashes)
        val oldAnalysis = JSONObject(store.snapshot().words().first().latest()!!.getJSONObject("result").toString())
        store.addAttempt(2, "", false, syntheticWav(), false)
        val later = uploadSynthetic(store)
        assertNotEquals(batch, later)

        val heard = JSONObject().put("mode", "ipa_estimate").put("provenance", "dot_verified_wav_input")
            .put("ipa", "dɹaɪvʌ").put("description", "synthetic")
        val noProof = item(word, attempt, "red").put("audio_reviewed", false).put("heard", heard)
        assertEquals(0, store.importResult(batch, result(batch, noProof), hashes))
        assertFalse(store.snapshot().words().first().latest()!!.getJSONObject("result").has("heard"))

        val good = item(word, attempt, "red").put("heard", heard)
        val git = FakeGitHub()
        val cloud = PronunciationCloud({ "test-token" }, git::open)
        val resultPath = "/contents/data/pronunciation/results/" + batch + ".json"
        git.written[resultPath] = result(batch, good).put("summary", "unwanted overwrite").toString().toByteArray()
        assertTrue(cloud.pull(store).contains("1 条新分析"))
        assertTrue(cloud.pull(store, requestedBatchId = batch).contains("没有新增评分"))
        val after = store.snapshot().words().first().latest()!!.getJSONObject("result")
        assertEquals("dɹaɪvʌ", parsePronunciationHeard(after.optJSONObject("heard"))?.ipa)
        val preserved = JSONObject(after.toString()).apply { remove("heard") }
        assertEquals(oldAnalysis.toString(), preserved.toString())
        assertEquals("old summary", store.snapshot().batches().first().getString("summary"))
        assertTrue(cloud.pull(store, requestedBatchId = batch).contains("没有新增评分"))
    }
}
