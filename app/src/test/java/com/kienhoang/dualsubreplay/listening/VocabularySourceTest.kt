package com.kienhoang.dualsubreplay.listening

import com.kienhoang.dualsubreplay.data.SavedWord
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VocabularySourceTest {
    private fun card(id:String, word:String, text:String, start:Long=5000) = SavedWord(
        id=id,word=word,reading=null,wordLanguage="en",meaningLanguage="zh",meaning="示例释义",
        sentence=text,translatedSentence="示例句子翻译",videoId="abcdefghijk",startMs=start,endMs=start+1200,
        translated=false,sourceTitle="Synthetic context")

    private fun saved(id:String,word:String,cardId:String,sentence:String):JSONObject =
        JSONObject().put("type","saved").put("id",id).put("source_word_id",cardId)
            .put("word",word).put("sentence",sentence).put("dialogue_id","youtube").put("line_id",cardId)

    @Test fun spacesStayInPhraseIdentity() {
        assertEquals("should have", collectedPhrase(" Should  have "))
        assertEquals("take off", collectedPhrase("Take Off"))
        assertEquals("takeoff", collectedPhrase("takeoff"))
        assertEquals("don't", collectedPhrase("Don’t"))
        assertNull(collectedPhrase("a2"))
    }

    @Test fun oldProjectionRequiresMatchingSourceIdentityAndSentence() {
        val original=saved("E1","takeoff","C1","They take off now")
        val exact=VocabularySource.metadata(card("C1","take off","They take off now"))
        val corrected=VocabularySource.resolved(original, exact)
        assertEquals("take off", corrected.getString("word"))
        assertEquals("takeoff", original.getString("word"))
        assertFalse(original.has("start_ms"))
        assertEquals("E1", corrected.getString("id"))
        assertEquals(5000L, VocabularySource.context(corrected)?.startMs)
        assertSame(original, VocabularySource.resolved(original, VocabularySource.metadata(card("C2","take off","They take off now"))))
        assertSame(original, VocabularySource.resolved(original, VocabularySource.metadata(card("C1","take off","They take off later"))))
    }

    @Test fun distinctContextsAreNotExtraScoresOrCollapsedPhrases() {
        val first=VocabularySource.resolved(saved("A","take off","C1","They take off now"),
            VocabularySource.metadata(card("C1","take off","They take off now")))
        val duplicate=JSONObject(first.toString()).put("id","A2")
        val second=VocabularySource.resolved(saved("B","take off","C2","Take off the cover"),
            VocabularySource.metadata(card("C2","take off","Take off the cover",22000)))
        val unrelated=VocabularySource.resolved(saved("C","takeoff","C3","We are ready for takeoff"),
            VocabularySource.metadata(card("C3","takeoff","We are ready for takeoff")))
        val words=UnifiedVocabulary.build(emptyList(),listOf(first,duplicate,second,unrelated),emptyList(),
            WeaknessLibrary(emptyList(),emptyList(),0))
        assertEquals(setOf("take off","takeoff"),words.map { it.phrase }.toSet())
        val word=words.single { it.phrase=="take off" }
        assertEquals(listOf("They take off now","Take off the cover"),word.contexts.map { it.sentence })
        assertEquals(listOf(5000L,22000L),word.contexts.map { it.startMs })
        assertTrue(word.contexts.all { it.hasOriginalClip })
        assertTrue(word.meaning.isBlank())
        assertEquals(listOf("audio"), UnifiedVocabulary.modes(word))
    }
}
