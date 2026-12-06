package com.kienhoang.dualsubreplay.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ReplayNavigationValueTest {
    @Test
    fun pageChangesPersistAndUnchangedValuesDoNotWrite() {
        val writes = mutableListOf<String>()
        var page by ReplayNavigationValue("youtube") { writes += it }
        page = "listening"
        page = "listening"
        page = "dictionary"
        assertEquals("dictionary", page)
        assertEquals(listOf("listening", "dictionary"), writes)
    }
}
