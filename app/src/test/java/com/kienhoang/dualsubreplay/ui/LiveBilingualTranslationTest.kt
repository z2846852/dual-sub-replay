package com.kienhoang.dualsubreplay.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class LiveBilingualTranslationTest {
    private suspend fun noBatch(source: String, target: String, text: List<String>): List<String?> =
        error("Unexpected $source to $target: $text")

    private suspend fun noAi(source: String, target: String, text: String): SelectedTranslation =
        error("Unexpected AI $source to $target: $text")

    @Test
    fun pureTargetTextIsNotSentAnywhere() = runBlocking {
        val result = translateLiveBilingual(
            "我想练习口语。", "zh", GOOGLE_TRANSLATION_CHOICE, ::noBatch, ::noBatch, ::noAi,
        )
        assertEquals(SelectedTranslation("我想练习口语。", "原文"), result)
    }

    @Test
    fun mixedEnglishFirstTriesTheWholeSentenceForContext() = runBlocking {
        val sourceText = "i want to impeove 复测能力"
        val result = translateLiveBilingual(
            sourceText, "en", GOOGLE_TRANSLATION_CHOICE,
            { source, target, texts ->
                assertEquals("auto", source)
                assertEquals("en", target)
                assertEquals(listOf(sourceText), texts)
                listOf("I want to improve my retesting skills.")
            },
            ::noBatch, ::noAi,
        )
        assertEquals(SelectedTranslation("I want to improve my retesting skills.", "Google"), result)
    }

    @Test
    fun googleAutoReturningInputGetsAnExplicitResidualTranslation() = runBlocking {
        val sourceText = "I want to improve 复测能力。"
        val calls = mutableListOf<Pair<String, List<String>>>()
        val result = translateLiveBilingual(
            sourceText, "zh", GOOGLE_TRANSLATION_CHOICE,
            { source, _, texts ->
                calls += source to texts
                if (source == "auto") listOf(sourceText) else listOf(null, "我想提高")
            },
            ::noBatch, ::noAi,
        )
        assertEquals(listOf("auto" to listOf(sourceText), "en" to listOf(sourceText, "I want to improve")), calls)
        assertEquals(SelectedTranslation("我想提高复测能力。", "Google"), result)
    }

    @Test
    fun observedGoogleMixedResponseUsesContextualForcedSourceWhenAvailable() = runBlocking {
        // Actual gtx endpoint fixture: auto classified the whole utterance as target-language zh
        // and returned it verbatim, even though the beginning was still English.
        val text = "i want to impeove 复测能力"
        val result = translateLiveBilingual(
            text, "zh", GOOGLE_TRANSLATION_CHOICE,
            { source, _, texts ->
                if (source == "auto") {
                    listOf(text)
                } else {
                    assertEquals("en", source)
                    assertEquals(listOf(text, "i want to impeove"), texts)
                    listOf("我想提高复测能力", "我想提高")
                }
            },
            ::noBatch, ::noAi,
        )
        assertEquals(SelectedTranslation("我想提高复测能力", "Google"), result)
    }

    @Test
    fun googleReturningWrongScriptFallsBackOnlyForTheCurrentPane() = runBlocking {
        val sourceText = "Try to提高口语。"
        val result = translateLiveBilingual(
            sourceText, "en", GOOGLE_TRANSLATION_CHOICE,
            { _, _, texts -> texts },
            { source, target, texts ->
                assertEquals("zh", source)
                assertEquals("en", target)
                assertEquals(listOf("提高口语"), texts)
                listOf("improve speaking")
            },
            ::noAi,
        )
        assertEquals(SelectedTranslation("Try to improve speaking.", "离线"), result)
    }

    @Test
    fun offlineSettingDoesNotCallEitherOnlineService() = runBlocking {
        val result = translateLiveBilingual(
            "中文和 English", "zh", LIVE_ON_DEVICE_CHOICE, ::noBatch,
            { source, target, texts ->
                assertEquals("en", source)
                assertEquals("zh", target)
                assertEquals(listOf("English"), texts)
                listOf("英语")
            },
            ::noAi,
        )
        assertEquals(SelectedTranslation("中文和英语", "离线"), result)
    }

    @Test
    fun standardLabelsAndUrlsAreNotSentAsStrayWords() {
        assertTrue(liveForeignRuns("我们用 ChatGPT、WiFi 和 API，访问 https://example.com。", "zh").isEmpty())
        val text = "I WANT TO IMPROVE 复测能力\nSpeak again!"
        assertEquals(
            listOf("I WANT TO IMPROVE", "Speak again"),
            liveForeignRuns(text, "zh").map { text.substring(it.start, it.end) },
        )
    }

    @Test
    fun aProviderKeepingMixedSegmentsDoesNotReportSuccess() = runBlocking {
        val outcome = runCatching {
            translateLiveBilingual(
                "中文和 English", "zh", LIVE_ON_DEVICE_CHOICE, ::noBatch, { _, _, texts -> texts }, ::noAi,
            )
        }
        assertTrue(outcome.exceptionOrNull() is IOException)
    }

    @Test
    fun oldCancelledRequestsAreNotRecoveredAsOfflineResults() = runBlocking {
        val outcome = runCatching {
            translateLiveBilingual(
                "练口语", "en", GOOGLE_TRANSLATION_CHOICE,
                { _, _, _ -> throw CancellationException("stale") }, ::noBatch, ::noAi,
            )
        }
        assertTrue(outcome.exceptionOrNull() is CancellationException)
    }
}
