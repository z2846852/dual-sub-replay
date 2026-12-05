package com.kienhoang.dualsubreplay.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayCrashLogTest {
    @Test
    fun stackContainsCodeLocationsButDoesNotCopyExceptionMessages() {
        val error = IllegalStateException("private words token-secret", IllegalArgumentException("private subtitle"))
        val stack = safeReplayCrashStack(error)
        assertTrue(stack.contains("java.lang.IllegalStateException"))
        assertTrue(stack.contains("java.lang.IllegalArgumentException"))
        assertTrue(stack.contains("ReplayCrashLogTest"))
        assertFalse(stack.contains("private"))
        assertFalse(stack.contains("secret"))
    }
}
