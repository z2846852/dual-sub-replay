package com.kienhoang.dualsubreplay.translation

import org.junit.Assert.*
import org.junit.Test

class ReplaySubtitleLanguagesTest {
    @Test
    fun chineseOriginalUsesEnglish() {
        listOf("zh", "zh-CN", "zh-Hans", "zh-TW", "zh-Hant").forEach {
            assertTrue(TranslationLanguages.isReplaySubtitleLanguage(it))
            assertEquals("en", TranslationLanguages.replaySubtitleTarget(it))
        }
    }

    @Test
    fun englishOriginalUsesChinese() {
        listOf("en", "en-US", "en-GB").forEach {
            assertTrue(TranslationLanguages.isReplaySubtitleLanguage(it))
            assertEquals("zh", TranslationLanguages.replaySubtitleTarget(it))
        }
    }

    @Test
    fun otherLanguagesCannotBecomeSubtitleTargets() {
        listOf("ja", "ja-JP", "vi", "ko", "de", "auto", "").forEach {
            assertFalse(TranslationLanguages.isReplaySubtitleLanguage(it))
            assertNull(TranslationLanguages.replaySubtitleTarget(it))
        }
    }
}
