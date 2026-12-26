package com.kienhoang.dualsubreplay.listening

import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@Composable
internal fun DailyPracticeReminderSetting() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(DailyPracticeReminder.enabled(context)) }
    var time by remember { mutableStateOf(DailyPracticeReminder.time(context)) }
    var open by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val format = remember { DateTimeFormatter.ofPattern("HH:mm") }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                enabled = DailyPracticeReminder.enabled(context)
                time = DailyPracticeReminder.time(context)
                if (enabled) DailyPracticeReminder.schedule(context)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    fun change(value: Boolean) {
        enabled = if (DailyPracticeReminder.set(context, value, time)) {
            message = ""
            value
        } else {
            message = "通知权限或频道未开启，请检查系统通知设置后再启用。"
            DailyPracticeReminder.enabled(context)
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) change(true) else message = "未开启通知权限，提醒没有启用。"
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp).testTag("daily_reminder_setting"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("每日练习提醒", style = MaterialTheme.typography.titleSmall)
            Text(if (enabled) "每天 ${time.format(format)} · 仅未打卡时" else "可选 · 默认关闭",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = { message = ""; open = true }) { Text("设置") }
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("每日练习提醒") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("开启提醒", Modifier.weight(1f))
                    Switch(
                        checked = enabled, modifier = Modifier.testTag("daily_reminder_toggle"),
                        onCheckedChange = { turnOn ->
                            if (!turnOn) change(false)
                            else if (Build.VERSION.SDK_INT >= 33 && !DailyPracticeReminder.notificationsAllowed(context)) {
                                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else change(true)
                        },
                    )
                }
                OutlinedButton(onClick = {
                    TimePickerDialog(context, { _, hour, minute ->
                        val picked = LocalTime.of(hour, minute)
                        if (DailyPracticeReminder.allowedTime(picked)) {
                            if (DailyPracticeReminder.set(context, enabled, picked)) {
                                time = picked
                                message = ""
                            } else message = "通知权限或频道未开启，未保存时间。"
                        } else message = "请选择 08:00 至 22:00，避免夜间打扰。"
                    }, time.hour, time.minute, true).show()
                }, modifier = Modifier.testTag("daily_reminder_time")) { Text("提醒时间 ${time.format(format)}") }
                Text("按手机当地时间提醒；今天已有一项真实练习就不发通知。不联网，安卓可能延迟送达。",
                    style = MaterialTheme.typography.bodySmall)
                if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                if (!DailyPracticeReminder.notificationsAllowed(context) || !DailyPracticeReminder.availableChannel(context)) {
                    TextButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                    }) { Text("打开系统通知设置") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("完成") } },
    )
}
