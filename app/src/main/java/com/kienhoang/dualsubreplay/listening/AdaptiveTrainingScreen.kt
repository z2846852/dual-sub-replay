package com.kienhoang.dualsubreplay.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun AdaptiveTrainingScreen(
    tasks:List<AdaptiveTask>, minutes:Int, playback:ListeningPlaybackState,
    onPlay:(String)->Unit,onTryLocal:()->Unit,onStop:()->Unit,
    onReview:(AdaptiveTask,Boolean)->Unit,onSpeaking:()->Unit,onClose:()->Unit,
) {
    // The session is a fixed queue; saving a result cannot reshuffle the next question.
    val queue=remember { tasks }
    var index by remember { mutableIntStateOf(0) }
    var completed by remember { mutableIntStateOf(0) }
    var skipped by remember { mutableIntStateOf(0) }
    val task=queue.getOrNull(index)
    Dialog(onDismissRequest={onStop();onClose()},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    Text("今日连续训练",style=MaterialTheme.typography.titleLarge)
                    TextButton(onClick={onStop();onClose()}) { Text("退出") }
                }
                Text("约 "+minutes+" 分钟 · "+completed+" 已练 · "+skipped+" 跳过",style=MaterialTheme.typography.labelMedium)
                LinearProgressIndicator(progress={index.toFloat()/queue.size.coerceAtLeast(1)},modifier=Modifier.fillMaxWidth())
                if(task==null) {
                    Text(if(queue.isEmpty()) "当前没有到期的可用专项题。" else "本轮训练完成。")
                    Text("最后可以自由说一段，不要求完成，也不进行拼写考试。")
                    Button(onClick={onStop();onSpeaking()},modifier=Modifier.fillMaxWidth()) { Text("进入口语 Raw") }
                    TextButton(onClick=onClose) { Text("返回 English") }
                } else key(index) {
                    var revealed by remember { mutableStateOf(false) }
                    var choice by remember { mutableStateOf<String?>(null) }
                    var requested by remember { mutableStateOf(false) }
                    var submitted by remember { mutableStateOf(false) }
                    var transcription by remember { mutableStateOf("") }
                    val options=remember { task.options.shuffled() }
                    val audioId="practical-"+practicalDigest(task.audio).take(16)
                    val audioReady=task.audio.isBlank() || (requested && playback.packId==audioId &&
                        playback.finished && !playback.playing && playback.error==null)
                    fun next(pass:Boolean?) {
                        if(submitted) return
                        submitted=true
                        if(pass==null) skipped++ else { onReview(task,pass);completed++ }
                        onStop();index++
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(9.dp)) {
                        Text((index+1).toString()+"/"+queue.size+" · "+task.title,style=MaterialTheme.typography.titleMedium)
                        if (task.mode in setOf("reading", "meaning_listening")) {
                            Text(if (task.seenBefore) "已练过的场景 · 本次仅作复练"
                                else "阅读与听力共用同一题材 · 不当作陌生能力测验",
                                style = MaterialTheme.typography.labelSmall)
                        }
                        Text(task.prompt)
                        if(task.context.isNotBlank()) Text(task.context)
                        if(task.audio.isNotBlank()) {
                            Button(onClick={requested=true;onPlay(task.audio)}) { Text("播放 / 重听") }
                            if(requested && playback.packId==audioId && playback.error!=null) {
                                Text(playback.error.orEmpty(),color=MaterialTheme.colorScheme.error)
                                TextButton(onClick=onTryLocal) { Text("本机语音重试") }
                            }
                        }
                        if(task.mode=="pronounce") {
                            Text(task.expected)
                            OutlinedTextField(value=transcription,onValueChange={transcription=it},label={Text("可选：键盘语音转文字，仅供自查")},modifier=Modifier.fillMaxWidth())
                        }
                        if(options.isNotEmpty()) {
                            options.forEach { option ->
                                OutlinedButton(enabled=audioReady && choice==null,onClick={choice=option;revealed=true},modifier=Modifier.fillMaxWidth()) { Text(option) }
                            }
                        } else if(!revealed) {
                            Button(enabled=audioReady,onClick={revealed=true}) { Text("显示参考答案") }
                        }
                        if(revealed) {
                            Text(task.expected,style=MaterialTheme.typography.titleMedium)
                            if(choice!=null) Text(if(choice==task.expected) "正确" else "这次有差异")
                            if(task.detail.isNotBlank()) Text(task.detail)
                            if(task.selfAssessed) Text("根据实际理解或表达自评，不评价拼写。",style=MaterialTheme.typography.labelSmall)
                        }
                    }
                    if(revealed) {
                        if(task.selfAssessed) Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick={next(false)},modifier=Modifier.weight(1f)) { Text("还不会") }
                            Button(onClick={next(true)},modifier=Modifier.weight(1f)) { Text("会了（自评）") }
                        } else Button(onClick={next(choice==task.expected)},modifier=Modifier.fillMaxWidth().testTag("adaptive_next")) { Text("下一题") }
                    }
                    TextButton(onClick={next(null)},modifier=Modifier.fillMaxWidth()) { Text("跳过，不计成绩") }
                }
            }
        }
    }
}
