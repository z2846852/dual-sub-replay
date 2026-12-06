package com.kienhoang.dualsubreplay.data

import org.junit.Assert.*
import org.junit.Test

class ReplayAnrStackTest {
    @Test fun copiesMainFramesWithoutThreadDumpOrUserText() {
        val trace = """usage text should not be copied
"main" prio=5 tid=1 Blocked
  | held mutex
  at app.Screen.open(Screen.kt:80)
  - waiting to lock private-token

"worker" prio=5 tid=3
  at app.Other.run(Other.kt:50)
"""
        val stack = safeReplayAnrStack(trace).orEmpty()
        assertTrue(stack.contains("app.Screen.open(Screen.kt:80)"))
        assertFalse(stack.contains("private-token"))
        assertFalse(stack.contains("Other.kt"))
    }
}
