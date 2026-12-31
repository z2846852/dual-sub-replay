package com.kienhoang.dualsubreplay.listening

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A foreground service does not imply a visible Activity. */
internal object VoiceVisibility : Application.ActivityLifecycleCallbacks {
    private var started = 0
    private val hidden = MutableStateFlow(true)
    val background = hidden.asStateFlow()
    override fun onActivityStarted(activity: Activity) { started++; hidden.value = false }
    override fun onActivityStopped(activity: Activity) {
        started--
        if (started == 0 && !activity.isChangingConfigurations) hidden.value = true
    }
    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

private val clockFormat = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
internal fun voiceTime(ms: Long): String =
    if (ms == 0L) "—" else Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(clockFormat)

internal data class VoiceRun(
    val started: Long = 0,
    val startedTick: Long = 0,
    val backgroundAt: Long = 0,
    val backgroundCount: Int = 0,
    val lastRequest: Long = 0,
    val lastSuccess: Long = 0,
    val lastSuccessTick: Long = 0,
    val lastStepTick: Long = startedTick,
    val longestSilence: Long = 0,
) {
    fun idleSeconds(tick: Long) = (tick - (lastSuccessTick.takeIf { it > 0 } ?: startedTick)).coerceAtLeast(0L) / 1000
    fun stalled(tick: Long, phase: VoicePhase, interval: Long): Boolean =
        tick - lastStepTick >= 30_000L + (if (phase == VoicePhase.WAIT) interval else 0L)
}

internal fun VoiceInventory.speedSummary(interval: Long) = listOfNotNull(
    "间隔 " + voiceGapLabel(interval),
    lastFetchMs?.let { "上次处理 ${it}ms" },
    perMinute?.let { "约 $it 条/分" },
).joinToString(" · ")

internal data class CacheNotice(val title: String, val line: String, val detail: String)

internal fun VoiceInventory.noticeText(
    running: Boolean, background: Boolean, interval: Long, now: Long, tick: Long,
): CacheNotice {
    val count = "$done/${all.size}"
    val where = if (background) "后台" else "前台"
    val stage = when {
        !running -> message
        scanning -> "检查本机"
        phase == VoicePhase.IDLE -> "准备中"
        else -> phase.label
    }
    val stalled = running && run.stalled(tick, phase, interval)
    val status = if (stalled) "进度停滞 · $stage" else stage
    val timestamp = voiceTime(now)
    val title = if (running) "Google 语音 · $where $count · $timestamp" else "语音缓存 · $count · $timestamp"
    val age = if (run.lastSuccess == 0L) "尚未新增" else "上次成功"
    val line = if (running) "$status · 后台 +${run.backgroundCount} · $age ${run.idleSeconds(tick)}秒" else "$count · $stage"
    val detail = buildList {
        add(if (running) "$status · $age ${run.idleSeconds(tick)}秒" else stage)
        add("单词 ${words.count(ready::contains)}/${words.size} · 短句 ${phrases.count(ready::contains)}/${phrases.size} · 失败 $failed")
        add(speedSummary(interval))
        add("启动 ${voiceTime(run.started)} · ${if (running) "更新" else "结束"} $timestamp")
        add("转后台 ${voiceTime(run.backgroundAt)} · 后台累计 +${run.backgroundCount}")
        add("最近请求 ${voiceTime(run.lastRequest)} · 成功 ${voiceTime(run.lastSuccess)}")
        if (run.longestSilence > 0) add("检测到更新中断 ${run.longestSilence} 秒")
        if (running && message.isNotBlank()) add(message)
    }.joinToString("\n")
    return CacheNotice(title, line, detail)
}
