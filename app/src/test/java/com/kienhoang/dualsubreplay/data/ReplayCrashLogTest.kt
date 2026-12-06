package com.kienhoang.dualsubreplay.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplayCrashLogTest {
    private val javaStack = "Replay 3.0.192 · Android 36\nCrash at 2026-12-06T12:50:47.829Z\n\njava.lang.IllegalStateException\n  at example.Main.run(Main.kt:10)"

    @Test
    fun sameCrashShowsOnlyLocalStack() {
        val system = "Latest Android exit record\n2026-12-06T12:50:47.831Z\nJava crash · status 0"
        val report = LastCrashReport(javaStack, system)
        assertEquals(javaStack, report.forClipboard())
        assertFalse(report.summary().contains("example.Main"))
        assertTrue(report.summary().contains("IllegalStateException"))
    }

    @Test
    fun newerNativeCrashReplacesOldJavaStack() {
        val system = "Latest Android exit record\n2026-12-06T12:51:01Z\nNative crash · status 0"
        val report = LastCrashReport(javaStack, system)
        assertEquals(system, report.forClipboard())
        assertEquals(system, report.summary())
    }

    @Test
    fun duplicateCauseFramesAreNotRepeated() {
        val cause = IllegalArgumentException()
        val outer = IllegalStateException(cause)
        val frame = StackTraceElement("Example", "run", "Example.kt", 7)
        cause.stackTrace = arrayOf(frame)
        outer.stackTrace = arrayOf(frame)
        assertEquals(1, safeReplayCrashStack(outer).lineSequence().count { it.contains("Example.run") })
    }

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
