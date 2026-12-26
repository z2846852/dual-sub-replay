package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun PracticalModuleScreen(
    module: String, snapshot: PracticalSnapshot, busy: Boolean, connected: Boolean, syncStatus: String,
    onClose: () -> Unit, onPlay: (String) -> Unit, onTryLocal: () -> Unit, playback: ListeningPlaybackState,
    onReview: (String,String,Boolean) -> Unit, onSaveRaw: (PracticalTopic?,String) -> Boolean,
    onUploadRaw: (Set<String>) -> Unit, onSync: () -> Unit,
    onExistingWords: () -> Unit, onRecall: () -> Unit, onWeakness: () -> Unit, onRetest: () -> Unit,
    onPlayContext: (VocabularyContext) -> Unit = { onPlay(it.sentence) },
) {
    val title = when(module) {
        "vocabulary" -> "词汇与表达"
        "reading" -> "阅读理解"
        "listening" -> "听力理解"
        else -> "口语表达 · Raw 邮箱"
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(topBar = {
                Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onSync, enabled = connected && !busy) { Text(if (busy) "同步中" else "同步") }
                    TextButton(onClick = onClose) { Text("返回") }
                }
            }) { inner ->
                Column(Modifier.fillMaxSize().padding(inner).padding(horizontal = 12.dp).imePadding()) {
                    if (syncStatus.isNotBlank()) Text(syncStatus, style = MaterialTheme.typography.labelSmall)
                    if (playback.error != null && playback.packId != null) {
                        Text(playback.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = onTryLocal) { Text("使用本机语音重试") }
                    }
                    when (module) {
                        "vocabulary" -> PracticalVocabulary(snapshot,onPlay,onReview,onExistingWords,playback,onPlayContext)
                        "reading" -> PracticalComprehension(snapshot,false,onPlay,onReview,playback)
                        "listening" -> PracticalComprehension(snapshot,true,onPlay,onReview,playback,onRecall,onWeakness,onRetest)
                        else -> SpeakingRaw(snapshot,busy,connected,onSaveRaw,onUploadRaw)
                    }
                }
            }
        }
    }
}

@Composable
private fun PracticalVocabulary(s: PracticalSnapshot,onPlay: (String)->Unit,
    onReview: (String,String,Boolean)->Unit,onExistingWords: ()->Unit,playback: ListeningPlaybackState,
    onPlayContext: (VocabularyContext)->Unit) {
    var mode by remember { mutableStateOf("meaning") }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<PracticalWord?>(null) }
    var revealed by remember { mutableStateOf(false) }
    var played by remember { mutableStateOf(false) }
    val labels = listOf("meaning" to "看懂","audio" to "听辨","active" to "说出")
    val due = s.content.words.filter { mode in UnifiedVocabulary.modes(it) && s.due(it.id,mode) }
    var queue by remember { mutableStateOf<List<PracticalWord>>(emptyList()) }
    var queueIndex by remember { mutableIntStateOf(0) }
    fun choose(word: PracticalWord) { selected=word; revealed=false; played=false }
    fun next() {
        if(queue.isNotEmpty() && queueIndex+1<queue.size) {
            queueIndex++;choose(queue[queueIndex])
        } else { queue=emptyList(); selected=null }
    }
    val word = selected
    var expandedSources by remember(word?.id) { mutableStateOf(false) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("收藏词、教材词组、听力错词、口语审核统一展示；词义未整理的词只进行声音辨认，不猜含义。")
            TextButton(onClick=onExistingWords) { Text("原有收藏词 · 听辨复习") }
            Row(horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                labels.forEach { (id,label) ->
                    FilterChip(selected=mode==id,onClick={mode=id; selected=null;queue=emptyList()},label={Text(label)})
                }
            }
            Button(enabled=due.isNotEmpty(),onClick={queue=due;queueIndex=0;due.firstOrNull()?.let(::choose)},modifier=Modifier.fillMaxWidth()) {
                Text("开始到期复习 " + due.size + " 项")
            }
        }
        if(word!=null) item {
            Card {
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    if(queue.isNotEmpty()) Text("本轮 "+(queueIndex+1)+"/"+queue.size,style=MaterialTheme.typography.labelSmall)
                    when(mode) {
                        "meaning" -> Text(word.phrase,style=MaterialTheme.typography.headlineSmall)
                        "audio" -> {
                            Text(if(word.meaning.isBlank()) "先听，辨认听到的词形。这个词的词义尚未整理。"
                                 else "先听，判断能不能认出这个词。")
                            Button(onClick={onPlay(word.phrase); played=true}) { Text("播放 / 重听") }
                        }
                        else -> Text(word.meaning + "。试着主动说出英文。")
                    }
                    if(revealed) {
                        Text(word.phrase,style=MaterialTheme.typography.titleLarge)
                        Text(word.meaning.ifBlank { "词义待整理" })
                        if (word.contexts.isEmpty() && word.example.isNotBlank()) {
                            Text(word.example)
                            if (word.translation.isNotBlank()) Text(word.translation,style=MaterialTheme.typography.bodySmall)
                            TextButton(onClick={onPlay(word.example)}) { Text("朗读例句") }
                        }
                        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick={onReview(word.id,mode,false); next()}) { Text(if(mode=="audio") "没听出" else "未通过") }
                            Button(onClick={onReview(word.id,mode,true); next()}) { Text(when(mode) {
                                "audio" -> "听出来（自评）"
                                "active" -> "说出来（自评）"
                                else -> "懂词义（自评）"
                            }) }
                        }
                        if (word.contexts.isNotEmpty()) {
                            Text("我的原句 · " + word.contexts.size,style=MaterialTheme.typography.titleMedium)
                            word.contexts.take(if (expandedSources) word.contexts.size else 2).forEach { source ->
                                Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                    Text(listOf(source.source,source.sourceTitle).filter { it.isNotBlank() }.joinToString(" · "),
                                        style=MaterialTheme.typography.labelMedium)
                                    if (source.hasOriginalClip) Text(
                                        (source.startMs / 1000.0).toString()+"–"+(source.endMs / 1000.0)+" 秒 · 原声请从原收藏词卡播放",
                                        style=MaterialTheme.typography.labelSmall)
                                    Text(source.sentence)
                                    if (source.translation.isNotBlank()) Text(source.translation,style=MaterialTheme.typography.bodySmall)
                                    if (source.meaningHint.isNotBlank()) Text("收藏时词条释义（未核验）："+source.meaningHint,
                                        style=MaterialTheme.typography.bodySmall)
                                    TextButton(onClick={onPlayContext(source)}) {
                                        Text("朗读本句（非原片音轨）")
                                    }
                                }
                                HorizontalDivider()
                            }
                            if (word.contexts.size>2) TextButton(onClick={expandedSources=!expandedSources}) {
                                Text(if(expandedSources) "收起" else "展开全部 "+word.contexts.size+" 句")
                            }
                        }
                    } else Button(enabled=mode!="audio" || (played && playback.packId=="practical-"+practicalDigest(word.phrase).take(16) && playback.finished && playback.error==null),onClick={revealed=true}) { Text("显示答案") }
                    TextButton(onClick={next()}) { Text("跳过，不计成绩") }
                }
            }
        }
        if (word == null) {
        item {
            OutlinedTextField(value=query,onValueChange={query=it.take(100)},label={Text("搜索词组、含义、场景")},
                singleLine=true,modifier=Modifier.fillMaxWidth())
            if(s.content.words.isEmpty()) Text("暂无个性化词组，请同步 English。")
        }
        items(s.content.words.filter { query.isBlank() || (it.phrase+" "+it.meaning+" "+it.category+" "+it.scene).contains(query,true) ||
            it.contexts.any { source -> (source.sentence+" "+source.translation+" "+source.sourceTitle+" "+source.meaningHint).contains(query,true) } },
            key={it.id}) { entry ->
            Column(Modifier.fillMaxWidth().clickable { queue=emptyList();if(mode !in UnifiedVocabulary.modes(entry)) mode="audio";choose(entry) }.padding(vertical=6.dp)) {
                Text(entry.phrase,style=MaterialTheme.typography.titleMedium)
                Text(entry.category+" · "+entry.scene+" · "+labels.joinToString(" / ") { (id,label) ->
                    label + if(id !in UnifiedVocabulary.modes(entry)) "待整理" else if(s.state(entry.id,id)==null) "未练" else if(s.due(entry.id,id)) "到期" else "已安排"
                },style=MaterialTheme.typography.labelSmall)
                Text(entry.meaning.ifBlank { "词义待整理 · "+entry.example },style=MaterialTheme.typography.bodySmall)
                if(entry.contexts.size>1) Text("我的原句 · "+entry.contexts.size,style=MaterialTheme.typography.labelSmall)
            }
            HorizontalDivider()
        }
        }
    }
}

@Composable
private fun PracticalComprehension(s: PracticalSnapshot,audio: Boolean,onPlay: (String)->Unit,
    onReview: (String,String,Boolean)->Unit,playback: ListeningPlaybackState,onRecall: (() -> Unit)? = null,
    onWeakness: (() -> Unit)? = null,onRetest: (() -> Unit)? = null) {
    val mode=if(audio) "meaning_listening" else "reading"
    var selected by remember { mutableStateOf<PracticalReading?>(null) }
    var result by remember { mutableStateOf<Int?>(null) }
    var played by remember { mutableStateOf(false) }
    val passage=selected
    LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        if(audio) item {
            Text("听懂意思和全文复述独立记录，不要求逐字拼写。")
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                TextButton(onClick={onRecall?.invoke()}) { Text("完整复述") }
                TextButton(onClick={onWeakness?.invoke()}) { Text("错题库") }
                TextButton(onClick={onRetest?.invoke()}) { Text("隔天复查") }
            }
        }
        item { Text(if(audio) "先听整段，再选择含义。和阅读共用场景语料，不当作陌生听力能力测验。" else "读懂实际语境，重点学习词组和熟词生义。") }
        if(passage!=null) item {
            Card {
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(7.dp)) {
                    Text(passage.title,style=MaterialTheme.typography.titleMedium)
                    if(audio) Button(onClick={onPlay(passage.text); played=true}) { Text("播放 / 重听") }
                    if(!audio || result!=null) Text(passage.text)
                    if(!audio || (played && playback.packId=="practical-"+practicalDigest(passage.text).take(16) && playback.finished && playback.error == null) || result != null) {
                        Text(passage.question,style=MaterialTheme.typography.titleSmall)
                        passage.options.forEachIndexed { index,option ->
                            OutlinedButton(enabled=result==null,onClick={
                                result=index
                                onReview(passage.id,mode,index==passage.correct)
                            },modifier=Modifier.fillMaxWidth()) { Text(option) }
                        }
                    }
                    if(result!=null) {
                        Text(if(result==passage.correct) "理解正确" else "正确答案："+passage.options[passage.correct],
                            color=if(result==passage.correct) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                        Text(passage.explanation)
                        s.content.words.filter { it.id in passage.vocabularyIds }.forEach { Text(it.phrase+" · "+it.meaning) }
                    }
                    TextButton(onClick={selected=null}) { Text(if(result==null) "跳过" else "完成") }
                }
            }
        }
        if(s.content.readings.isEmpty()) item { Text("暂无场景教材，点击同步。") }
        items(s.content.readings,key={it.id}) { entry ->
            Column(Modifier.fillMaxWidth().clickable { selected=entry; result=null; played=false }.padding(8.dp)) {
                Text(entry.title,style=MaterialTheme.typography.titleMedium)
                val progress=s.state(entry.id,mode)
                Text(entry.scene+" · "+if(progress==null) "未练习" else if(progress.passed) "最近答对" else "待巩固",
                    style=MaterialTheme.typography.labelSmall)
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun SpeakingRaw(s: PracticalSnapshot,busy: Boolean,connected: Boolean,
    onSave: (PracticalTopic?,String)->Boolean,onUpload: (Set<String>)->Unit) {
    val context=LocalContext.current
    val prefs=remember(context) { context.getSharedPreferences("speaking_raw_draft",android.content.Context.MODE_PRIVATE) }
    val topics=s.content.topics
    val dailyId=topics.getOrNull((LocalDate.now(ZoneId.of("Asia/Shanghai")).toEpochDay()%topics.size.coerceAtLeast(1)).toInt())?.id.orEmpty()
    val day = LocalDate.now(ZoneId.of("Asia/Shanghai")).toString()
    var draft by remember { mutableStateOf(prefs.getString("draft","").orEmpty()) }
    var topicId by remember(dailyId) { mutableStateOf(
        if (draft.isNotBlank() || prefs.getString("topic_day","") == day) prefs.getString("topic",dailyId).orEmpty()
        else dailyId
    ) }
    var topicPicker by remember { mutableStateOf(false) }
    var detailId by remember { mutableStateOf<String?>(null) }
    var uploadConfirm by remember { mutableStateOf<Set<String>?>(null) }
    val topic=topics.firstOrNull { it.id==topicId }
    val pending=s.raw.filter { !it.optBoolean("synced") }
    val waiting=s.raw.count { it.optBoolean("synced") && s.feedbackFor(it)==null }
    val reviewed=s.raw.count { s.feedbackFor(it)!=null }
    fun pick(t: PracticalTopic?) {
        topicId=t?.id.orEmpty()
        prefs.edit().putString("topic",topicId).putString("topic_day",day).apply()
        topicPicker=false
    }
    LazyColumn(verticalArrangement=Arrangement.spacedBy(10.dp),modifier=Modifier.testTag("speaking_raw_inbox")) {
        item {
            Card {
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Text("推荐话题 · 可自由发挥",style=MaterialTheme.typography.titleMedium)
                    Text(topic?.en ?: "自由表达")
                    topic?.let { Text(it.zh,style=MaterialTheme.typography.bodySmall) }
                    val suggestions=s.content.words.filter { it.id in topic?.vocabularyIds.orEmpty() }
                    if(suggestions.isNotEmpty()) Text("可选词组："+suggestions.joinToString(" / ") { it.phrase })
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        TextButton(onClick={topicPicker=true}) { Text("换话题") }
                        TextButton(onClick={pick(null)}) { Text("无话题自由说") }
                    }
                }
            }
        }
        item {
            Text("使用手机键盘的语音输入，说出你想表达的内容。原样保存，不实时纠错。")
            OutlinedTextField(value=draft,onValueChange={draft=it; prefs.edit().putString("draft",it).putString("topic",topicId).putString("topic_day",day).apply()},
                label={Text("口语转写原文")},modifier=Modifier.fillMaxWidth().heightIn(min=130.dp).testTag("speaking_raw_input"),
                minLines=5,maxLines=12,isError=draft.length>5000)
            Text(draft.length.toString()+"/5000 字符 · 草稿本地保存；超长请分段。",style=MaterialTheme.typography.labelSmall)
            Button(enabled=draft.isNotBlank() && draft.length<=5000,onClick={
                if(onSave(topic,draft)) { draft=""; prefs.edit().remove("draft").apply() }
            },modifier=Modifier.fillMaxWidth().testTag("speaking_raw_save")) { Text("保存 Raw") }
        }
        item {
            Text("待上传 "+pending.size+" · 待 AI 审核 "+waiting+" · 已审核 "+reviewed,style=MaterialTheme.typography.titleSmall)
            Button(enabled=connected&&!busy&&pending.isNotEmpty(),onClick={
                uploadConfirm=pending.map { it.optString("id") }.toSet()
            },modifier=Modifier.fillMaxWidth()) { Text("上传全部待上传 Raw") }
            Text("上传不等于 AI 已审核；AI 更新 English 后点击同步读取报告。",style=MaterialTheme.typography.labelSmall)
        }
        items(s.raw,key={it.optString("id")}) { note ->
            val report=s.feedbackFor(note)
            Column(Modifier.fillMaxWidth().clickable { detailId=note.optString("id") }.padding(vertical=6.dp)) {
                Text(note.optString("pack_title").ifBlank { "自由表达" },style=MaterialTheme.typography.titleMedium)
                Text(note.optString("created_at").take(16).replace("T"," ")+" · "+
                    if(report!=null) "已审核" else if(note.optBoolean("synced")) "待AI审核" else "待上传",
                    style=MaterialTheme.typography.labelSmall)
                Text(note.optString("text"),maxLines=2)
            }
            HorizontalDivider()
        }
    }
    if(topicPicker) AlertDialog(onDismissRequest={topicPicker=false},title={Text("选择口语话题")},
        text={LazyColumn(Modifier.heightIn(max=420.dp)) {
            item { TextButton(onClick={pick(null)}) { Text("自由表达") } }
            items(topics,key={it.id}) { t -> TextButton(onClick={pick(t)}) { Text(t.scene+" · "+t.zh) } }
        }},confirmButton={TextButton(onClick={topicPicker=false}) { Text("关闭") }})
    val detail=s.raw.firstOrNull { it.optString("id")==detailId }
    if(detail!=null) {
        val report=s.feedbackFor(detail)
        AlertDialog(onDismissRequest={detailId=null},title={Text("口语原文与审核")},
            text={LazyColumn(Modifier.heightIn(max=500.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                item {
                    Text("原文",style=MaterialTheme.typography.titleSmall)
                    Text(detail.optString("text"))
                    if(report==null) Text(if(detail.optBoolean("synced")) "尚无匹配的 AI 审核。" else "尚未上传。")
                    else {
                        HorizontalDivider()
                        Text("最小修改",style=MaterialTheme.typography.titleSmall); Text(report.minimal)
                        Text("自然表达",style=MaterialTheme.typography.titleSmall); Text(report.natural)
                        Text("改进建议",style=MaterialTheme.typography.titleSmall); Text(report.feedback)
                        Text("推荐词组",style=MaterialTheme.typography.titleSmall)
                        report.expressions.forEach { Text(it.first+" · "+it.second) }
                    }
                }
            }},confirmButton={TextButton(onClick={detailId=null}) { Text("关闭") }},
            dismissButton={
                if(!detail.optBoolean("synced")) TextButton(enabled=connected&&!busy,onClick={
                    uploadConfirm=setOf(detail.optString("id")); detailId=null
                }) { Text("上传这一篇") }
            })
    }
    uploadConfirm?.let { ids ->
        AlertDialog(onDismissRequest={uploadConfirm=null},title={Text("确认上传 Raw")},
            text={Text("将 "+ids.size+" 篇口语原文上传到你的 English GitHub 私有仓库，不上传其他未审核练习。")},
            confirmButton={Button(onClick={uploadConfirm=null; onUpload(ids)}) { Text("确认上传") }},
            dismissButton={TextButton(onClick={uploadConfirm=null}) { Text("取消") }})
    }
}
