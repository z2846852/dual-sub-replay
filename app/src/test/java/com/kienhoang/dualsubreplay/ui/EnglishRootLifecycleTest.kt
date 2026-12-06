package com.kienhoang.dualsubreplay.ui

import org.junit.Assert.*
import org.junit.Test

class EnglishRootLifecycleTest {
    @Test fun onlyPhoneVideoSessionReturnsHomeOnStop() {
        assertTrue(returnToEnglishOnStop(true,false,false))
        assertFalse(returnToEnglishOnStop(false,false,false))
        assertFalse(returnToEnglishOnStop(true,true,false))
        assertFalse(returnToEnglishOnStop(true,false,true))
    }
}
