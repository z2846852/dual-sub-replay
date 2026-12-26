package com.kienhoang.dualsubreplay.listening

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.kienhoang.dualsubreplay.ui.saveUiEvidence
import com.kienhoang.dualsubreplay.ui.closeSystemDialogs
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Synthetic activity, no real account, recording or network. */
class DailyPracticeCardQaUiTest {
    @get:Rule val compose = createComposeRule()

    @Before fun dismissKnownEmulatorSystemDialog() = closeSystemDialogs()

    @Test fun onlyActualPracticeCreditsTodayAndChangingGoalDoesNotAlterPastActivity() {
        val today = LocalDate.now(ZoneId.of("Asia/Shanghai"))
        fun day(date: LocalDate, vocabulary: Set<String> = emptySet()) =
            OverviewDay(date.toString(), emptySet(), 0, 0, emptySet(), emptySet(), 0,
                vocabularyIds = vocabulary, videoMs = 60000L)
        var days by mutableStateOf(listOf(day(today.minusDays(2), setOf("a")),
            day(today.minusDays(1), setOf("b")), day(today)))
        var pronunciation by mutableStateOf<Map<LocalDate, Set<String>>>(emptyMap())
        var goal by mutableIntStateOf(5)
        compose.setContent {
            MaterialTheme {
                DailyPracticeCard(DailyPracticeProgress.from(days, today, goal, pronunciation), goal, false,
                    onTarget = { goal = it }, onRetry = {})
            }
        }
        compose.onNodeWithTag("daily_practice_today").assertTextEquals("0 / 5")
        compose.onNodeWithTag("daily_practice_streak").assertTextEquals("连续练习 2 天")
        compose.onNodeWithText("今天还没有有效练习").assertIsDisplayed()
        closeSystemDialogs()
        compose.waitForIdle()
        saveUiEvidence("replay-daily-not-yet-practiced")
        compose.runOnIdle {
            days = days.dropLast(1) + day(today, setOf("c", "d", "e", "f"))
            pronunciation = mapOf(today to setOf("expression:E000009"))
        }
        compose.onNodeWithTag("daily_practice_today").assertTextEquals("5 / 5")
        compose.onNodeWithTag("daily_practice_streak").assertTextEquals("连续练习 3 天")
        compose.onNodeWithText("今日达标 · 已打卡").assertIsDisplayed()
        closeSystemDialogs()
        compose.waitForIdle()
        saveUiEvidence("replay-daily-goal-complete")
        compose.onNodeWithTag("daily_goal_choice").performClick()
        compose.onNodeWithText("每天 10 项").performClick()
        compose.onNodeWithTag("daily_practice_today").assertTextEquals("5 / 10")
        compose.onNodeWithTag("daily_practice_streak").assertTextEquals("连续练习 3 天")
        compose.onNodeWithText("今日已打卡 · 继续保持").assertIsDisplayed()
    }
}
