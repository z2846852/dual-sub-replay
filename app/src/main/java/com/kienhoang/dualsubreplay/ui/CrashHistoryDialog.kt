package com.kienhoang.dualsubreplay.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kienhoang.dualsubreplay.data.LastCrashReport
import com.kienhoang.dualsubreplay.data.ReplayCrashLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun CrashHistoryDialog(onDismiss: () -> Unit, onGoHome: (() -> Unit)? = null) {
    val context = LocalContext.current
    val chinese = LocalConfiguration.current.locales[0].language == "zh"
    val title = if (chinese) "上次闪退日志" else "Last crash log"
    val report by produceState<LastCrashReport?>(null, context) {
        value = withContext(Dispatchers.IO) { ReplayCrashLog.read(context, includeAnrTrace = true) }
    }
    var copied by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    val current = report
    val shown =
        when {
            current == null -> if (chinese) "正在读取手机上的记录…" else "Reading local records…"
            current.available -> if (expanded) current.forClipboard() else current.summary()
            chinese -> "没找到闪退记录。旧版本若未记录堆栈，就无法补回；以后若再次闪退，可回来复制日志。"
            else -> "No crash recorded. An older version's missing stack cannot be recovered here."
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            androidx.compose.foundation.layout.Column {
                SelectionContainer {
                    Text(shown, modifier = Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()))
                }
                if (current?.available == true && current.summary() != current.forClipboard()) {
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) { if (chinese) "收起详情" else "Hide details" }
                        else { if (chinese) "查看详细堆栈" else "Show details" })
                    }
                }
            }
        },
        confirmButton = {
            if (current?.available == true) {
                TextButton(onClick = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText(title, current.forClipboard()))
                        copied = true
                    }
                }) {
                    Text(if (copied) { if (chinese) "已复制" else "Copied" } else { if (chinese) "复制日志" else "Copy log" })
                }
            }
        },
        dismissButton = {
            androidx.compose.foundation.layout.Row {
                if (onGoHome != null) {
                    TextButton(onClick = onGoHome) { Text(if (chinese) "返回首页" else "Open home") }
                }
                TextButton(onClick = onDismiss) {
                    Text(if (onGoHome != null) { if (chinese) "恢复上次页面" else "Resume last page" }
                    else { if (chinese) "关闭" else "Close" })
                }
            }
        },
    )
}
