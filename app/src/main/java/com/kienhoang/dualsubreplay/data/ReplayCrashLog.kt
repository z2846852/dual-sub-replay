package com.kienhoang.dualsubreplay.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.AtomicFile
import com.kienhoang.dualsubreplay.BuildConfig
import java.io.File
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean

internal data class LastCrashReport(
    val savedStack: String?,
    val exitRecord: String?,
) {
    // The local stack is more useful than Android's exit reason for the same Java crash.
    private val savedTime = crashReportTime(savedStack, "Crash at ")
    private val exitTime = crashReportTime(exitRecord, "")
    private val latest: String? = when {
        savedStack == null -> exitRecord
        exitRecord == null || exitTime == null -> savedStack
        savedTime == null -> exitRecord
        exitTime <= savedTime -> savedStack
        exitRecord.contains("\nJava crash ·") && exitTime.toEpochMilli() - savedTime.toEpochMilli() <= 5_000 -> savedStack
        else -> exitRecord
    }
    val available: Boolean get() = latest != null
    val identity: String? get() = latest?.let { crashReportTime(it, if (it === savedStack) "Crash at " else "")?.toString() ?: it.hashCode().toString() }
    // Compatibility with the previous popup marker, which hashed both sources together.
    val legacyIdentity: String get() = listOfNotNull(savedStack, exitRecord).joinToString("\n\n").hashCode().toString()
    fun forClipboard(): String = latest.orEmpty()
    fun summary(): String {
        val lines = forClipboard().lineSequence().toList()
        if (latest !== savedStack) return forClipboard()
        return (lines.take(2) + listOf("") + lines.drop(2).filter { line ->
            line.isNotBlank() && (!line.first().isWhitespace() || line.trimStart().startsWith("Regex error index:"))
        }.take(5)).joinToString("\n").trim()
    }
}

private fun crashReportTime(report: String?, prefix: String): Instant? =
    report?.lineSequence()?.drop(1)?.firstOrNull()
        ?.removePrefix(prefix)?.let { runCatching { Instant.parse(it) }.getOrNull() }

private fun uniqueCrashFrames(frames: Array<StackTraceElement>, outer: Array<StackTraceElement>?): List<StackTraceElement> {
    if (outer == null) return frames.take(12)
    var common = 0
    while (common < frames.size && common < outer.size &&
        frames[frames.lastIndex - common] == outer[outer.lastIndex - common]) common++
    return frames.take(frames.size - common).take(12)

}

/** No exception message or user content: bounded class names and code locations only. */
internal fun safeReplayCrashStack(error: Throwable): String =
    buildString {
        var next: Throwable? = error
        var outer: Array<StackTraceElement>? = null
        repeat(3) {
            val cause = next ?: return@buildString
            appendLine(crashSymbol(cause.javaClass.name))
            if (cause is java.util.regex.PatternSyntaxException) {
                // Do not log pattern or exception message (they can contain user input).
                appendLine("  Regex error index: ${cause.index}")
            }
            val frames = cause.stackTrace
            uniqueCrashFrames(frames, outer).forEach { frame ->
                append("  at ")
                append(crashSymbol(frame.className))
                append('.')
                append(crashSymbol(frame.methodName))
                append('(')
                append(crashSymbol(frame.fileName.orEmpty()).ifBlank { "Unknown" })
                append(':')
                append(frame.lineNumber)
                appendLine(')')
            }
            outer = frames
            next = cause.cause?.takeUnless { it === cause || it === error }
        }
    }.take(24_000)

private fun crashSymbol(value: String): String =
    value.take(140).filter { it.isLetterOrDigit() || it in "_.$-<>" }

internal object ReplayCrashLog {
    private val installed = AtomicBoolean()

    fun install(context: Context) {
        if (!installed.compareAndSet(false, true)) return
        val target = storage(context)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val writing = AtomicBoolean()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                if (writing.compareAndSet(false, true)) {
                    runCatching {
                        val file = target.startWrite()
                        try {
                            val report = "Replay ${BuildConfig.VERSION_NAME} · Android ${Build.VERSION.SDK_INT}\n" +
                                "Crash at ${Instant.now()}\n\n" + safeReplayCrashStack(error)
                            file.write(report.toByteArray(Charsets.UTF_8))
                            target.finishWrite(file)
                        } catch (failure: Throwable) {
                            target.failWrite(file)
                            throw failure
                        }
                    }
                }
            } finally {
                if (previous == null) {
                    android.os.Process.killProcess(android.os.Process.myPid())
                    kotlin.system.exitProcess(10)
                } else {
                    previous.uncaughtException(thread, error)
                }
            }
        }
    }

    fun read(context: Context): LastCrashReport {
        val saved = runCatching { storage(context).readFully().decodeToString().take(25_000) }.getOrNull()
        val system = if (Build.VERSION.SDK_INT >= 30) systemRecord(context) else null
        return LastCrashReport(saved, system)
    }

    private fun storage(context: Context) = AtomicFile(File(context.noBackupFilesDir, "replay-last-crash-v1.txt"))

    @androidx.annotation.RequiresApi(30)
    private fun systemRecord(context: Context): String? =
        runCatching {
            val manager = context.getSystemService(ActivityManager::class.java) ?: return null
            val failure = manager.getHistoricalProcessExitReasons(context.packageName, 0, 24)
                .firstOrNull {
                    it.reason in setOf(
                        ApplicationExitInfo.REASON_CRASH,
                        ApplicationExitInfo.REASON_CRASH_NATIVE,
                        ApplicationExitInfo.REASON_ANR,
                    )
                } ?: return null
            val label =
                when (failure.reason) {
                    ApplicationExitInfo.REASON_CRASH -> "Java crash"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native crash"
                    else -> "App unresponsive (ANR)"
                }
            "Latest Android exit record\n${Instant.ofEpochMilli(failure.timestamp)}\n$label · status ${failure.status}"
        }.getOrNull()
}
