package com.kienhoang.dualsubreplay.listening

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PracticalEnglishTest {
    @Test fun feedbackMatchesOnlyOriginalText() {
        val id="12345678-1234-1234-1234-123456789012"
        val note=JSONObject().put("id",id).put("text","Hello.\n")
        val review=SpeakingFeedback(id,practicalDigest("Hello.\n"),"Hello.","Hello.","ok",emptyList())
        assertTrue(review.matches(note))
        note.put("text","Hello.")
        assertFalse(review.matches(note))
    }
    @Test fun reviewModesAreIndependent() {
        fun row(id: String,mode: String,pass: Boolean)=JSONObject()
            .put("id",id).put("type","practical_review").put("item_id","figure-out")
            .put("mode",mode).put("created_at","2026-12-01T12:00:00+08:00")
            .put("passed",pass).put("grade",if(pass) 3 else 1)
        val progress=PracticalStats.progress(listOf(row("a","meaning",true),row("b","audio",false)))
        assertEquals(2,progress.size)
        assertTrue(progress.single { it.mode=="meaning" }.passed)
        assertFalse(progress.single { it.mode=="audio" }.passed)
    }
}
