package com.kienhoang.dualsubreplay.listening

internal data class PronunciationPhone(val text: String, val sample: String?, val contrast: Boolean = false)

internal data class PronunciationSymbols(val notation: String, val phones: List<PronunciationPhone>) {
    val formatted get() = phones.joinToString("") { it.text }.let {
        if (notation == "KK") "[$it]" else "/$it/"
    }
}

// These are the bundled human recordings, not requests to a TTS engine. The hex file name
// is based on the original sound, so switching display notation never changes which audio plays.
private val samples = (
    "a æ ɑ b d dʒ e eɪ ɛ ə ɚ f ɡ h i ɪ j k l m n ŋ o oʊ ɔ p r ɹ s ʃ t tʃ " +
        "θ ð u ʊ v w z ʒ ʌ ɾ ʔ aɪ aʊ ɔɪ"
).split(' ').toSet()

private val common = ("p b t d k ɡ f v θ ð s z ʃ ʒ h m n ŋ l r ɹ j w tʃ dʒ " +
    "i ɪ ɛ æ ə ʌ ɑ ɔ ʊ u ɚ ɝ eɪ oʊ aɪ aʊ ɔɪ ˈ ˌ .").split(' ').toSet()
private val kkSpellings = mapOf("eɪ" to "e", "oʊ" to "o", "ɡ" to "g", "ɹ" to "r")
private val paired = listOf("t͡ʃ", "d͡ʒ", "eɪ", "oʊ", "aɪ", "aʊ", "ɔɪ", "tʃ", "dʒ", "g")
private val aliases = mapOf("t͡ʃ" to "tʃ", "d͡ʒ" to "dʒ", "g" to "ɡ")

internal fun pronunciationSymbols(
    ipa: String,
    useKk: Boolean,
    standard: Boolean,
    differences: List<String> = emptyList(),
): PronunciationSymbols {
    val unique = differences.filter { it.isNotBlank() }.distinct().mapNotNull { part ->
        val start = ipa.indexOf(part)
        if (start >= 0 && start == ipa.lastIndexOf(part)) start until (start + part.length) else null
    }
    var at = 0
    val pieces = buildList {
        while (at < ipa.length) {
            val start = at
            val base = paired.firstOrNull { ipa.startsWith(it, at) } ?: ipa[at].toString()
            at += base.length
            // Keep a diacritic attached to its sound. Never substitute the unmodified clip.
            while (at < ipa.length && (ipa[at] in '\u0300'..'\u036f' || ipa[at] in "ːˑʰʷʲ˞")) at++
            val text = ipa.substring(start, at)
            add(Triple(text, aliases[text] ?: text, unique.any { start in it && at - 1 in it }))
        }
    }
    val kk = useKk && pieces.isNotEmpty() && pieces.all { (_, symbol) ->
        symbol in common && (standard || symbol != "r")
    }
    return PronunciationSymbols(if (kk) "KK" else "IPA", pieces.map { (raw, symbol, contrast) ->
        val sample = when {
            // ipa-dict writes /r/ for the ordinary US approximant; AI IPA may really mean a trill.
            standard && symbol == "r" -> "ɹ"
            // An isolated rhotic schwa is the same model sound without the word's stress.
            symbol == "ɝ" -> "ɚ"
            else -> symbol
        }.takeIf { it in samples }?.map { it.code.toString(16) }?.joinToString("_")
        PronunciationPhone(if (kk) kkSpellings[symbol] ?: symbol else raw, sample, contrast)
    })
}
