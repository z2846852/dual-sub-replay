package com.kienhoang.dualsubreplay.listening

import androidx.compose.runtime.mutableStateOf

/** Unchecked input is not an attempt. The local edit only flushes when its value changes. */
internal class RecallDraft(initial: String) {
    val text = mutableStateOf(initial)
    private var persisted = initial

    fun flush(write: (String) -> Unit) {
        val current = text.value
        if (current == persisted) return
        write(current)
        persisted = current
    }
}
