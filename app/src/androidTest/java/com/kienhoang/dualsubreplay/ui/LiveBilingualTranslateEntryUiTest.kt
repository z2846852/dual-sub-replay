package com.kienhoang.dualsubreplay.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.kienhoang.dualsubreplay.data.VocabularyRepository
import com.kienhoang.dualsubreplay.ui.theme.DualSubTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Offline instrumentation of the actual drawer item, real translation dialog, and mode picker. */
class LiveBilingualTranslateEntryUiTest {
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseName = "test-live-translation-entry.db"
    private val vocabulary = VocabularyRepository(context, databaseName)

    private val preferences = context.getSharedPreferences("dual_sub_preferences", 0)
    private var originalMode: String? = null
    private var originalTriple: Boolean? = null

    @Before
    fun rememberOriginalSelection() {
        originalMode = preferences.getString("quick_translation_mode", null)
        originalTriple = preferences.all["triple_translate_mode"] as? Boolean
    }

    @After
    fun restoreOriginalSelectionAndCleanTestDatabase() {
        preferences.edit().apply {
            originalMode?.let { putString("quick_translation_mode", it) } ?: remove("quick_translation_mode")
            originalTriple?.let { putBoolean("triple_translate_mode", it) } ?: remove("triple_translate_mode")
        }.commit()
        vocabulary.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun liveTranslationIsAThirdSiblingAndCanReturnToEitherPreviousMode() {
        showNavigation()
        openFromDrawer()
        choose("live_translation_mode")
        assertLivePanels()

        choose("translation_dual_mode")
        compose.onNodeWithTag("live_translate_input").assertDoesNotExist()
        assertEquals(2, compose.onAllNodesWithTag("bilingual_translate_input", useUnmergedTree = true).fetchSemanticsNodes().size)

        choose("translation_triple_mode")
        compose.onNodeWithTag("live_translate_input").assertDoesNotExist()
        compose.onNodeWithTag("triple_source_text", useUnmergedTree = true).assertExists()

        choose("live_translation_mode")
        assertLivePanels()
        compose.onNodeWithContentDescription("关闭翻译").performClick()
        openFromDrawer()
        assertLivePanels()
    }

    @Test
    fun legacyTripleSelectionSurvivesUpgrade() {
        preferences.edit().remove("quick_translation_mode").putBoolean("triple_translate_mode", true).commit()
        showNavigation()
        openFromDrawer()
        compose.onNodeWithTag("triple_source_text", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("live_translate_input").assertDoesNotExist()
    }

    private fun showNavigation() {
        compose.setContent {
            DualSubTheme {
                var translating by remember { mutableStateOf(false) }
                AppNavigation(onSettings = {}, onPractice = {}, onTranslate = { translating = true }) { menu -> menu() }
                if (translating) {
                    BilingualTranslateScreen(vocabulary = vocabulary, onClose = { translating = false })
                }
            }
        }
    }

    private fun choose(tag: String) {
        compose.onNodeWithTag("translation_mode_toggle").assertIsDisplayed().performClick()
        compose.onNodeWithTag(tag).assertIsDisplayed().performClick()
    }

    private fun openFromDrawer() {
        compose.onNodeWithTag("navigation_menu_button").performClick()
        compose.onNodeWithTag("open_bilingual_translate").performScrollTo().performClick()
        compose.onNodeWithTag("translation_mode_toggle").assertIsDisplayed()
    }

    private fun assertLivePanels() {
        compose.onNodeWithTag("live_translate_en", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("live_translate_zh", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("live_translate_input", useUnmergedTree = true).assertIsDisplayed().assert(hasSetTextAction())
    }
}
