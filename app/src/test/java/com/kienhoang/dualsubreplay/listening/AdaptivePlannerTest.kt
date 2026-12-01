package com.kienhoang.dualsubreplay.listening
import org.junit.Assert.*
import org.junit.Test
class AdaptivePlannerTest {
    private fun item(tags:Set<String>)=WeaknessItem(WeaknessKey("replace","across","of"),
        listOf(WeaknessEvidence("e","2026-12-01T00:00:00Z","Across the road","Of the road","p/l",false,tags)),emptyList())
    @Test fun onlyInputIsNotTrainingEvidence() {
        val i=item(setOf("input_spelling"))
        assertTrue(i.inputOnly)
        assertTrue(AdaptivePlanner.weaknessTasks(i).isEmpty())
        assertFalse(item(setOf("input_spelling","sound_confusion")).inputOnly)
    }
    @Test fun contrastTestsBothSidesAndPronunciationIsSeparate() {
        val a=AdaptivePlanner.weaknessTasks(item(setOf("sound_confusion","pronunciation")))
        assertEquals(setOf("across","of"),a.filter { it.mode=="contrast" }.map { it.expected }.toSet())
        assertTrue(a.single { it.mode=="pronounce" }.selfAssessed)
        assertEquals(a.size,a.map { it.id }.distinct().size)
    }
    @Test fun unknownMeaningOnlyHasAudioMode() {
        assertEquals(listOf("audio"),UnifiedVocabulary.modes(PracticalWord("a","word","","","","收藏","原有")))
    }
}
