package com.kienhoang.dualsubreplay.listening

import org.junit.Assert.*
import org.junit.Test

class DictionaryPracticeTest {
    private val q = DictionaryPractice("id","v","word","entry","1",listOf("a","b","c","d"),2,confidence="know")
    @Test fun independentRequiresCorrectCertainUnaided() {
        assertEquals("independent", q.finish(2,true).result)
        assertEquals(3,q.finish(2,true).grade)
        assertEquals("partial",q.finish(2,false).result)
        assertEquals(1,q.finish(2,false).grade)
        assertEquals("assisted",q.copy(assisted=true).finish(2,true).result)
        assertEquals("partial",q.copy(confidence="unsure").finish(2,true).result)
        assertEquals("unknown",q.finish(1,true).result)
        assertNull(q.finish(-1,false,true).grade)
        assertEquals(q.finish(2,true),q.finish(2,true).finish(0,false))
    }
}
