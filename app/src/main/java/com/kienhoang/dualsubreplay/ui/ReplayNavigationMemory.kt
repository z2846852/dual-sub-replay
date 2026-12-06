package com.kienhoang.dualsubreplay.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlin.reflect.KProperty

internal fun replayNavigationPreferences(context: Context) =
    context.getSharedPreferences("replay_navigation_v1", Context.MODE_PRIVATE)

/** Write when navigation changes, not when Activity.onStop happens (the process may be killed). */
internal class ReplayNavigationValue<T>(initial: T, private val persist: (T) -> Unit) {
    private var current by mutableStateOf(initial)

    operator fun getValue(thisRef: Any?, property: KProperty<*>): T = current

    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
        if (current == value) return
        persist(value)
        current = value
    }
}

@Composable
internal fun rememberReplayPage(key: String, default: String? = null): ReplayNavigationValue<String?> {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { replayNavigationPreferences(context) }
    return remember(prefs, key) {
        ReplayNavigationValue(prefs.getString(key, default)) { value ->
            prefs.edit().putString(key, value).apply()
        }
    }
}

@Composable
internal fun rememberReplayText(key: String): ReplayNavigationValue<String> {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { replayNavigationPreferences(context) }
    return remember(prefs, key) {
        ReplayNavigationValue(prefs.getString(key, "").orEmpty()) { value ->
            prefs.edit().putString(key, value).apply()
        }
    }
}

@Composable
internal fun rememberReplayFlag(key: String, default: Boolean = false): ReplayNavigationValue<Boolean> {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { replayNavigationPreferences(context) }
    return remember(prefs, key) {
        // Persist the initial route as well, including explicit Overview or Recall shortcuts.
        val initial = prefs.getBoolean(key, default)
        if (!prefs.contains(key)) prefs.edit().putBoolean(key, initial).apply()
        ReplayNavigationValue(initial) { value ->
            prefs.edit().putBoolean(key, value).apply()
        }
    }
}

/** An explicit new entry follows its selected shortcut; a cold restart resumes the saved route. */
internal fun clearReplayListeningPage(context: Context) {
    val prefs = replayNavigationPreferences(context)
    val edit = prefs.edit()
    prefs.all.keys.filter { it.startsWith("listening.") }.forEach { edit.remove(it) }
    edit.apply()
}

/** Phone video sessions are child routes, not the next foreground home. */
internal fun returnToEnglishOnStop(videoParent: Boolean, tv: Boolean, changingConfiguration: Boolean): Boolean =
    videoParent && !tv && !changingConfiguration
