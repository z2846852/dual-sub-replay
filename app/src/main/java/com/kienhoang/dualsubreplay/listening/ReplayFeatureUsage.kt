package com.kienhoang.dualsubreplay.listening

import android.app.DatePickerDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.z2846852.mykit.FeatureUsageHost
import com.z2846852.mykit.FeatureUsageSync
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object ReplayFeatureUsage {
    @Volatile private var instance: FeatureUsageHost<ReplayFeature>? = null

    fun host(context: Context): FeatureUsageHost<ReplayFeature> = instance ?: synchronized(this) {
        instance ?: FeatureUsageHost(context.applicationContext, ReplayFeature::class.java, FeatureUsageSync.App.REPLAY)
            .also { instance = it }
    }
    fun vault(context: Context) = ListeningVault(context.applicationContext, ListeningVault.Namespace.FEATURE_USAGE)
    fun record(context: Context, feature: ReplayFeature) = host(context).record(feature)

    suspend fun onOpen(context: Context) = withContext(Dispatchers.IO) {
        // Existing English credentials stay scoped to English. Read only this separately opted-in token.
        host(context).onOpen(runCatching { vault(context).read() }.getOrNull().orEmpty())
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReplayFeatureUsageDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val host = remember(app) { ReplayFeatureUsage.host(app) }
    val vault = remember(app) { ReplayFeatureUsage.vault(app) }
    val main = remember { Handler(Looper.getMainLooper()) }
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<FeatureUsageHost.State?>(null) }
    var configured by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    // Do not persist or save the token in Compose state restoration.
    var pendingToken by remember { mutableStateOf("") }
    var selectedDay by remember { mutableStateOf(LocalDate.now()) }
    val isToday = selectedDay == LocalDate.now()
    val refreshState: (Result<FeatureUsageHost.State>) -> Unit = { result ->
        main.post {
            result.onSuccess { state = it; error = "" }
                .onFailure { error = "统计读取或保存失败，请重试。" }
            busy = false
        }
    }
    LaunchedEffect(host) {
        val token = withContext(Dispatchers.IO) { runCatching { vault.read() }.getOrNull().orEmpty() }
        configured = token.isNotBlank()
        if (configured) host.applyOwnerDefaults(token, refreshState) else host.snapshot(refreshState)
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("功能使用统计") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("replay_feature_usage"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("只记你主动使用功能的日期和次数，不记单词、字幕、视频或个人内容。匹配私有 My Diary 的授权后才默认开启；可以随时关闭。")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("本机统计", Modifier.weight(1f))
                    Switch(
                        checked = state?.enabled == true, enabled = state != null && !busy,
                        onCheckedChange = { busy = true; host.setCollection(it, refreshState) },
                        modifier = Modifier.testTag("replay_feature_usage_local"),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("同步到私有 My Diary", Modifier.weight(1f))
                    Switch(
                        checked = state?.syncEnabled == true, enabled = state?.enabled == true && configured && !busy,
                        onCheckedChange = { busy = true; host.setCloudSync(it, refreshState) },
                        modifier = Modifier.testTag("replay_feature_usage_private_sync"),
                    )
                }
                if (!configured) {
                    Text("可只保存在本机。要同步，请单独配置有 My Diary 内容读写权限的 PAT。")
                    OutlinedTextField(
                        value = pendingToken, onValueChange = { if (it.length <= 300) pendingToken = it },
                        label = { Text("My Diary PAT") }, visualTransformation = PasswordVisualTransformation(), singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    TextButton(enabled = !busy && pendingToken.trim().length >= 20, onClick = {
                        val token = pendingToken.trim()
                        pendingToken = ""
                        busy = true
                        scope.launch {
                            val saved = withContext(Dispatchers.IO) { runCatching { vault.save(token) }.isSuccess }
                            configured = saved
                            if (saved) {
                                notice = "PAT 已加密保存，正在核对私有授权。"
                                error = ""
                                host.applyOwnerDefaults(token) { result ->
                                    main.post {
                                        notice = if (result.getOrNull()?.syncEnabled == true) "私有同步已开启。" else "设置已保存，仍可手动调整开关。"
                                        refreshState(result)
                                    }
                                }
                            } else {
                                busy = false
                                error = "PAT 保存失败，请重试。"
                            }
                        }
                    }) { Text("保存凭据") }
                }
                if (configured) {
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        host.setCloudSync(false) { result ->
                            main.post {
                                scope.launch {
                                    if (result.isSuccess) {
                                        val cleared = withContext(Dispatchers.IO) { runCatching { vault.clear() }.isSuccess }
                                        if (cleared) configured = false
                                        refreshState(result)
                                        if (!cleared) notice = "同步已关闭，但凭据未能移除。"
                                    } else refreshState(result)
                                }
                            }
                        }
                    }) { Text("移除同步凭据") }
                }
                if (state?.syncEnabled == true && configured) {
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            val token = withContext(Dispatchers.IO) { runCatching { vault.read() }.getOrNull().orEmpty() }
                            if (token.isBlank()) {
                                error = "未能读取 My Diary PAT。"
                                busy = false
                            } else host.syncNow(token) { result ->
                                main.post {
                                    result.onSuccess { (newState, write) ->
                                        state = newState
                                        error = ""
                                        notice = when (write) {
                                            FeatureUsageSync.WriteResult.NO_COMPLETED_DAYS -> "还没有已结束的统计日。"
                                            FeatureUsageSync.WriteResult.UNCHANGED -> "已核对，无需上传。"
                                            FeatureUsageSync.WriteResult.UPLOADED -> "已同步到私有 My Diary。"
                                        }
                                    }.onFailure { error = "私有同步失败。检查网络及 My Diary PAT 读写权限；本机数据保留。" }
                                    busy = false
                                }
                            }
                        }
                    }) { Text("立即同步") }
                    state?.lastChecked?.let { Text("上次检查：$it") }
                }
                HorizontalDivider()
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        val today = LocalDate.now()
                        DatePickerDialog(context, { _, y, m, d -> selectedDay = LocalDate.of(y, m + 1, d) },
                            selectedDay.year, selectedDay.monthValue - 1, selectedDay.dayOfMonth).also { picker ->
                            picker.datePicker.maxDate = today.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                        }.show()
                    }, modifier = Modifier.testTag("replay_feature_usage_calendar")) { Text("选择日期 · $selectedDay") }
                    if (!isToday) TextButton(onClick = { selectedDay = LocalDate.now() }) { Text("今天") }
                }
                val counts = state?.days?.get(selectedDay)
                if (counts == null) Text("这一天没有统计记录。")
                else ReplayFeature.entries.forEach { feature -> Text("${feature.label}：${counts[feature.key()] ?: 0} 次") }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (notice.isNotEmpty()) Text(notice)
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}
