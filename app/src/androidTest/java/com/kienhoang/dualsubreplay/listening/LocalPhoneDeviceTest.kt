package com.kienhoang.dualsubreplay.listening

import androidx.test.platform.app.InstrumentationRegistry
import com.kienhoang.dualsubreplay.data.EnglishIpa
import com.kienhoang.dualsubreplay.data.LearnerData
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalPhoneDeviceTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun syntheticSpeechThroughRealZipaAndDraftReplacement() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val assets = inst.context.assets
        org.junit.Assume.assumeTrue("CI ZIPA fixtures", assets.list("").orEmpty().contains("zipa-test.zip"))
        val pack = tmp.newFolder()
        assets.open("zipa-test.zip").use { ZipaPack.install(it, pack) {} }
        val audio = assets.open("zipa-test.wav").use { it.readBytes() }
        val tokens = ZipaPack.recognize(pack, audio)
        assertTrue("non-empty IPA from real JNI inference", broadPhones(tokens.joinToString("")).length >= 5)
        LearnerData.useAssets(inst.targetContext.assets)
        assertTrue(EnglishIpa.awaitReady())
        val text = "I have another question about the price."
        val report = phoneReport(text, tokens, EnglishIpa::of)
        assertEquals(7, report.getString("marks").length)
        assertTrue(report.getJSONArray("reference").optString(3).isNotBlank())
        val folder = tmp.newFolder()
        val store = PronunciationStore.isolatedExpressions(folder)
        store.mergeExpressions(listOf(ExpressionPrompt("E000001", "sentence", text)))
        val first = store.addAttempt(1, "", false, audio, false)
        val hash = store.snapshot().allAttempts().single().second.getString("audio_sha256")
        store.saveLocalPhones(first, hash, report)
        val saved = PronunciationStore.isolatedExpressions(folder).snapshot().allAttempts().single().second
        assertEquals(report.getString("raw"), saved.localPhones()!!.getString("raw"))
        assertEquals("", saved.getString("transcript"))
        assertFalse(saved.has("result"))
        store.addAttempt(1, "", false, audio, false)
        store.saveLocalPhones(first, hash, report)
        assertNull(store.snapshot().allAttempts().single().second.localPhones())
    }
}
