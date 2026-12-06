package com.kienhoang.dualsubreplay.listening

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class EnglishHomeStartupUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun rootShortcutsAreAvailableWithoutLoadedStore() {
        var video = 0
        var vocab = 0
        compose.setContent {
            MaterialTheme {
                EnglishHomeScreen(store = null, immersionDays = emptyList(), storeError = false,
                    onRetry = {}, onVocabulary = { vocab++ }, onRecall = {}, onReview = {},
                    onDetails = {}, onVideo = { video++ }, onVideoStats = {}, onSettings = {}, onTranslate = {})
            }
        }
        compose.onNodeWithTag("english_root_home").assertExists()
        compose.onNodeWithTag("check_for_updates").assertIsDisplayed()
        compose.onNodeWithTag("home_settings").assertIsDisplayed()
        compose.onNodeWithTag("home_video").assertIsDisplayed().performClick()
        compose.onNodeWithTag("dictionary_goals_open").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, video); assertEquals(1, vocab) }
    }
}
