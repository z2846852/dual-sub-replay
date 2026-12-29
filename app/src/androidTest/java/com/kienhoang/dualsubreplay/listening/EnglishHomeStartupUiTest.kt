package com.kienhoang.dualsubreplay.listening

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.kienhoang.dualsubreplay.ui.saveUiEvidence
import com.kienhoang.dualsubreplay.ui.closeSystemDialogs
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class EnglishHomeStartupUiTest {
    @get:Rule val compose = createComposeRule()

    @Before fun dismissKnownEmulatorSystemDialog() = closeSystemDialogs()

    @Test fun rootShortcutsAreAvailableWithoutLoadedStore() {
        var video = 0
        var vocab = 0
        var core = 0
        var pron = 0
        compose.setContent {
            MaterialTheme {
                EnglishHomeScreen(store = null, immersionDays = emptyList(), storeError = false,
                    onRetry = {}, onVocabulary = { vocab++ }, onRecall = {}, onReview = {},
                    onDetails = {}, onVideo = { video++ }, onVideoStats = {}, onSettings = {}, onTranslate = {},
                    onCoreLesson = { core++ }, onOpenPronunciation = { pron++ })
            }
        }
        val home = compose.onNodeWithTag("english_root_home")
        home.assertExists()
        compose.onNodeWithTag("check_for_updates").assertIsDisplayed()
        compose.onNodeWithTag("home_settings").assertIsDisplayed()
        val calendar = compose.onNodeWithTag("home_calendar").assertIsDisplayed()
        val today = compose.onNodeWithTag("daily_practice_card").assertIsDisplayed()
        check(calendar.fetchSemanticsNode().boundsInRoot.bottom <= today.fetchSemanticsNode().boundsInRoot.top)
        // Unread history is not a zero-count completed day.
        compose.onNodeWithTag("daily_practice_today").assertDoesNotExist()
        compose.onNodeWithTag("daily_practice_streak").assertDoesNotExist()

        // A first screen must expose the two modes the owner actually uses.
        compose.onNodeWithTag("home_core360_lesson").assertIsDisplayed().performClick()
        compose.onNodeWithTag("pronunciation_pool_open").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, core); assertEquals(1, pron) }
        closeSystemDialogs()
        compose.waitForIdle()
        saveUiEvidence("replay-home-unloaded")

        // YouTube and dictionary retain discoverable shortcuts, without competing
        // for the primary focus. Lazily composed offscreen children must be scrolled into view.
        home.performScrollToNode(hasTestTag("home_video"))
        compose.onNodeWithTag("home_video").assertIsDisplayed().performClick()
        home.performScrollToNode(hasTestTag("dictionary_goals_open"))
        compose.onNodeWithTag("dictionary_goals_open").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, video); assertEquals(1, vocab) }
    }
}
