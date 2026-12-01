package com.kienhoang.dualsubreplay.listening

/** Exact normalized token matches; never mistake 'of' for a substring of 'office'.
 * A Raw occurrence is evidence of transcription, not proof of correct independent usage.
 */
internal fun captionRawContains(text: String, phrase: String): Boolean {
    val target = ListeningRecallCheck.answerKey(phrase)
    if (target.isBlank()) return false
    return (" " + ListeningRecallCheck.answerKey(text) + " ").contains(" " + target + " ")
}

/** Keep separate senses/IDs and each review mode. Legacy caption marks are not reviews. */
internal fun captionVocabularyMatches(snapshot: PracticalSnapshot, word: String): List<PracticalWord> =
    snapshot.content.words.filter {
        ListeningRecallCheck.answerKey(it.phrase) == ListeningRecallCheck.answerKey(word)
    }
