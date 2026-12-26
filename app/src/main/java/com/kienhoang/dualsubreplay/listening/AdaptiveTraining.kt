package com.kienhoang.dualsubreplay.listening

import org.json.JSONObject

internal fun WeaknessEvidence.inputOnly(): Boolean =
    causes.isNotEmpty() && causes.all { it == "input_spelling" || it == "unsure" } &&
        "input_spelling" in causes
internal val WeaknessItem.trainingEvidence: List<WeaknessEvidence>
    get() = evidence.filterNot { it.inputOnly() }
internal val WeaknessItem.inputOnly: Boolean
    get() = evidence.isNotEmpty() && trainingEvidence.isEmpty()
internal val WeaknessItem.trainingCauses: Set<String>
    get() = trainingEvidence.flatMap { it.causes }.toSet() - "input_spelling" - "unsure"
internal val weaknessTrainingOrder = compareBy<WeaknessItem> { it.inputOnly }
    .thenBy { it.suggested }.thenByDescending { it.due }
    .thenByDescending { it.trainingEvidence.map { e -> e.lineKey }.distinct().size }
    .thenByDescending { it.trainingEvidence.map { e -> e.date.take(10) }.distinct().size }
    .thenByDescending { it.trainingEvidence.size }.thenByDescending { it.lastError }
    .thenBy { it.key.id }

internal data class CauseDistribution(val counts: Map<String,Int>,val unmarked: Int,val attempts: Int)
internal fun causeDistribution(events: List<JSONObject>, days: Int): CauseDistribution {
    val start = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).minusDays(days.toLong()-1).toString()
    val scopes = RecallCauses.latest(events)
    val failures = events.filter { it.optString("type")=="recall_checked" && !it.optBoolean("deleted") &&
        !it.optBoolean("passed") && !it.optBoolean("recognition_correction") &&
        (OverviewStats.dateOf(it.optString("created_at")) ?: "") >= start }.distinctBy { it.optString("id") }
    val tags = failures.map { RecallCauses.combined(scopes[it.optString("id")].orEmpty()) }
    return CauseDistribution(RecallCauses.labels.keys.associateWith { tag -> tags.count { tag in it } },
        tags.count { it.isEmpty() }, failures.size)
}

/** A local display index; a homograph is not proof of the same sense. */
internal object UnifiedVocabulary {
    fun build(catalog: List<PracticalWord>, events: List<JSONObject>, feedback: List<SpeakingFeedback>,
        library: WeaknessLibrary): List<PracticalWord> {
        val words = LinkedHashMap<String,PracticalWord>()
        catalog.forEach { words[it.id]=it }
        fun norm(s:String)=ListeningRecallCheck.answerKey(s)
        fun add(phrase:String,meaning:String,example:String,translation:String,category:String,scene:String,
            context: VocabularyContext? = null) {
            val key=norm(phrase)
            if(key.isBlank() || key.length>200) return
            val known = words.values.firstOrNull { norm(it.phrase)==key && meaning.isNotBlank() && it.meaning==meaning }
            // A collected word with unknown sense stays separate; never treat a sentence translation as its definition.
            val id=known?.id ?: ("local-"+practicalDigest(key+"\u0000"+meaning).take(32))
            val previous=words[id] ?: PracticalWord(id,phrase,meaning,example,translation,category,scene)
            val contexts=(previous.contexts + listOfNotNull(context)).distinctBy { it.key }
            words[id]=if(previous.example.isBlank() && example.isNotBlank())
                previous.copy(example=example,translation=translation,contexts=contexts)
            else previous.copy(contexts=contexts)
        }
        for(e in events.filter { !it.optBoolean("deleted") && it.optString("type") == "practical_review" &&
            it.optString("source") == "dictionary-practice" }) {
            val id = e.optString("item_id")
            val word = e.optString("word")
            val meaning = e.optString("meaning")
            if (id.startsWith("dict-") && word.isNotBlank() && meaning.isNotBlank()) {
                words.putIfAbsent(id, PracticalWord(id,word,meaning,"","","English dictionary","Vocabulary practice"))
            }
        }
        for(e in events.filter { !it.optBoolean("deleted") && it.optString("type")=="saved" }) {
            val phrase=e.optString("word")
            add(phrase,"",e.optString("sentence"),e.optString("translation"),"收藏 · 词义待整理","原有收藏",VocabularySource.context(e))
        }
        for(item in library.items.filter { !it.inputOnly && "unknown_meaning" in it.trainingCauses }) {
            if(item.key.type !in setOf("replace","missing")) continue
            for (e in item.trainingEvidence) {
                val original=item.examples.firstOrNull { it.key==e.lineKey && it.line.en==e.reference }
                val source=VocabularyContext(e.id, source=if(e.inferredReference) "缓存原句 · 稍后核验" else "主动错因",
                    sentence=e.reference, translation=original?.line?.zh.orEmpty(),
                    sourceTitle=original?.pack?.title.orEmpty(), packId=original?.pack?.id.orEmpty(),
                    lineId=original?.line?.id.orEmpty())
                add(item.key.expected,"",e.reference,source.translation,"听力错词 · 词义待整理","听力",
                    source.takeIf { it.sentence.isNotBlank() })
            }
        }
        val raw=events.filter { !it.optBoolean("deleted") && it.optString("type")=="raw_note" }.associateBy { it.optString("id") }
        for(report in feedback) {
            val note=raw[report.rawId] ?: continue
            if(!report.matches(note)) continue
            report.expressions.forEach { (phrase,meaning) -> add(phrase,meaning,"","","口语审核","口语") }
        }
        return words.values.sortedWith(compareBy<PracticalWord> { norm(it.phrase) }.thenBy { it.meaning }.thenBy { it.id })
    }
    fun modes(word:PracticalWord):List<String> = if(word.meaning.isBlank()) listOf("audio") else listOf("meaning","audio","active")
}
internal data class AdaptiveTask(
    val id:String,val mode:String,val title:String,val prompt:String,
    val expected:String="",val audio:String="",val options:List<String> = emptyList(),
    val detail:String="",val context:String="",val sourceId:String="",val exampleKey:String="",
    val selfAssessed:Boolean=false,
    val seenBefore:Boolean=false,
)
internal object AdaptivePlanner {
    private fun id(vararg parts:String)="adaptive-"+practicalDigest(parts.joinToString("\u0000")).take(32)
    fun weaknessTasks(item:WeaknessItem):List<AdaptiveTask> {
        if(item.inputOnly) return emptyList()
        val key=item.key
        val tags=item.trainingCauses
        val tasks=ArrayList<AdaptiveTask>()
        val known=item.trainingEvidence.map { it.lineKey }.toSet()
        val originals=item.examples.filter { it.key in known }.take(1)
        val otherContexts=item.examples.filter { it.key !in known }
            .distinctBy { ListeningRecallCheck.answerKey(it.line.en) }
            .filter { e -> item.trainingEvidence.none { ListeningRecallCheck.answerKey(it.reference)==ListeningRecallCheck.answerKey(e.line.en) } }
            .take(2)
        val contexts=(originals+otherContexts).ifEmpty { item.examples.take(1) }
        fun add(mode:String,title:String,prompt:String,expected:String,audio:String="",options:List<String> = emptyList(),
            detail:String="",context:String="",exampleKey:String="",self:Boolean=false) {
            tasks.add(AdaptiveTask(id(key.id,mode,exampleKey),mode,title,prompt,expected,audio,options,detail,context,key.id,exampleKey,self))
        }
        if("sound_confusion" in tags && key.type=="replace" && key.expected.isNotBlank() && key.observed.isNotBlank() &&
            key.expected!=key.observed) {
            // Independent trials for each side, answer order shuffled by the screen.
            for(target in listOf(key.expected,key.observed)) add("contrast","声音辨认","听音，选择听到的词。",target,target,
                listOf(key.expected,key.observed),detail="只测试孤立词，不代表连续语流已掌握。",exampleKey="word:"+target)
        }
        if("pronunciation" in tags && key.expected.isNotBlank()) add("pronounce","跟读自测",
            "先听，再用手机语音输入或自己跟读；由你判断是否能说清。",key.expected,key.expected,
            detail="不进行声学评分，也不要求拼写。",self=true)
        if("unknown_meaning" in tags && key.expected.isNotBlank()) {
            val original=item.examples.firstOrNull { it.key in known && it.line.zh.isNotBlank() }
            if(original!=null) add("meaning_context","词义与搭配",
                "看原句，尝试解释目标词在此处的意思。",key.expected,detail=original.line.zh,
                context=original.line.en,exampleKey=original.key,self=true)
        }
        if("retrieval" in tags || key.type=="expression") {
            if(item.prompt.isNotBlank() && key.expected.isNotBlank()) add("retrieve","主动表达",item.prompt,key.expected,
                detail="允许同义表达，自评是否能说出意思。",self=true)
        }
        if(key.type!="expression" && (tags.isEmpty() ||
            tags.any { it in setOf("sound_confusion","not_heard","memory") })) for(example in contexts) {
            val label=if(example.key in known) "原句" else "其他语境（不保证未见）"
            val memory="memory" in tags
            // One task for the target token if present; otherwise use a meaning self-check, not dictation.
            val token=key.expected.takeIf { it.isNotBlank() && !it.contains(" ") &&
                it in ListeningRecallCheck.answerKey(example.line.en).split(" ") }
            if(token!=null && key.type=="replace" && key.observed.isNotBlank() && token!=key.observed &&
                "sound_confusion" in tags) add("context_contrast","语境听辨 · "+label,"听句子，选择实际听到的目标词。",
                token,example.line.en,listOf(token,key.observed),example.line.zh,exampleKey=example.key)
            else add(if(memory) "recall_chunk" else "context_listen",if(memory) "分块复述 · "+label else "盲听 · "+label,
                if(memory) "先听，按意群复述；不要求逐字输入。" else "先听，尝试复述或说出意思，再核对。",
                example.line.en,example.line.en,detail=example.line.zh,exampleKey=example.key,self=true)
        }
        return tasks.distinctBy { it.id }
    }
    fun queue(snapshot:PracticalSnapshot,library:WeaknessLibrary,minutes:Int):List<AdaptiveTask> {
        val budget=minutes.coerceIn(5,60)
        val allWeak=library.items.sortedWith(weaknessTrainingOrder).flatMap { item ->
            weaknessTasks(item).filter { item.taskDue(it) }
        }
        val words=snapshot.content.words.flatMap { w -> UnifiedVocabulary.modes(w).map { mode -> w to mode } }
            .filter { (w,m) -> snapshot.due(w.id,m) }
            .sortedWith(compareBy<Pair<PracticalWord,String>> { snapshot.state(it.first.id,it.second)?.memory?.dueAt ?: Long.MAX_VALUE }
                .thenBy { it.first.meaning.isBlank() }.thenBy { it.first.id }.thenBy { listOf("meaning","audio","active").indexOf(it.second) })
            .map { (w,m) -> AdaptiveTask(w.id,m,"词汇 · "+when(m) {"meaning"->"看懂";"audio"->"听辨";else->"说出"},
                when(m) {"meaning"->w.phrase;"audio"->"先听，判断能否认出";else->w.meaning},
                if(m=="meaning") w.meaning else w.phrase,if(m=="audio") w.phrase else "",
                detail=w.example+"\n"+w.translation,selfAssessed=true,sourceId=w.id) }
        // Reading and listening reuse the exact question/answer. Never reveal an answer in
        // one mode and immediately score it in the other as a second task in this session.
        // Prefer the unpracticed mode, then whichever review is older; new passages start with listening.
        val comprehension = snapshot.content.readings.mapNotNull { p ->
            val listen = snapshot.state(p.id,"meaning_listening")
            val read = snapshot.state(p.id,"reading")
            val dueListen = snapshot.due(p.id,"meaning_listening")
            val dueRead = snapshot.due(p.id,"reading")
            val mode = when {
                !dueListen && !dueRead -> return@mapNotNull null
                !dueRead -> "meaning_listening"
                !dueListen -> "reading"
                listen == null -> "meaning_listening"
                read == null -> "reading"
                listen.memory.dueAt <= read.memory.dueAt -> "meaning_listening"
                else -> "reading"
            }
            val seen = listen != null || read != null
            val task = if (mode == "reading")
                AdaptiveTask(p.id,mode,"阅读 · "+p.title,p.question,p.options[p.correct],options=p.options,
                    detail=p.explanation,context=p.text,sourceId=p.id,seenBefore=seen)
            else AdaptiveTask(p.id,mode,"听力理解",p.question,p.options[p.correct],p.text,p.options,
                p.explanation,sourceId=p.id,seenBefore=seen)
            // Also protect duplicate imports with a different ID but identical question and source.
            practicalDigest(p.text.trim() + "\u0000" + p.question.trim() + "\u0000" + p.options[p.correct]) to task
        }.distinctBy { it.first }.map { it.second }
        val reads = comprehension.filter { it.mode == "reading" }
        val listens = comprehension.filter { it.mode == "meaning_listening" }
        // Rough item budget, not a timer or a forced daily requirement. Rebalance when a category runs dry.
        val groups=listOf(words,allWeak,listens,reads)
        val cursors=IntArray(groups.size)
        val result=ArrayList<AdaptiveTask>()
        val pattern=listOf(0,1,0,2,1,0,3,1)
        val limit=(budget*2).coerceAtMost(100)
        while(result.size<limit) {
            var added=false
            for(g in pattern) {
                if(result.size>=limit) break
                val task=groups[g].getOrNull(cursors[g]) ?: continue
                cursors[g]++;result.add(task);added=true
            }
            if(!added) break
        }
        return result.distinctBy { it.id to it.mode }
    }
}
