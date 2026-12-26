package com.example.diagnostics

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DiagnosticEntry(
    val timestampMs: Long,
    val stage: String,
    val message: String,
    val detail: String = "",
) {
    fun formatLine(): String {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timestampMs))
        return buildString {
            append('[').append(ts).append("] ").append(stage).append(": ").append(message)
            if (detail.isNotBlank()) {
                append('\n').append("  ").append(detail.trim().take(360))
            }
        }
    }
}

/**
 * Lightweight, zero-dependency in-app crash & pipeline error recorder (inspired by
 * open-source Android diagnostic tools like Chucker/ACRA). Keeps the latest 30 entries
 * in memory and persists crashes/errors locally so users can inspect or copy exact
 * runtime failures even on streaming emulators without ADB access.
 */
object BideoDiagnostics {
    private const val TAG = "BideoDiagnostics"
    private const val LOG_FILE_NAME = "bideo_diagnostics.log"
    private const val MAX_ENTRIES = 30

    private val lock = Any()
    private val entries = ArrayDeque<DiagnosticEntry>(MAX_ENTRIES)

    @Volatile
    private var logFile: File? = null

    @Volatile
    private var handlerInstalled = false

    fun install(context: Context) {
        val appContext = context.applicationContext
        val target = File(appContext.filesDir, LOG_FILE_NAME)
        logFile = target
        synchronized(lock) {
            if (entries.isEmpty()) {
                runCatching {
                    if (target.exists() && target.length() > 0L) {
                        val persisted = target.readText().trim()
                        if (persisted.isNotEmpty()) {
                            entries.addLast(
                                DiagnosticEntry(
                                    timestampMs = target.lastModified(),
                                    stage = "PreviousSession",
                                    message = "Recovered last diagnostic log",
                                    detail = persisted.takeLast(1_500),
                                )
                            )
                        }
                    }
                }
            }
        }
        if (!handlerInstalled) {
            handlerInstalled = true
            val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    recordError(
                        stage = "UncaughtCrash(${thread.name})",
                        throwable = throwable,
                    )
                }
                previousHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    fun record(stage: String, message: String, detail: String = "") {
        val entry = DiagnosticEntry(
            timestampMs = System.currentTimeMillis(),
            stage = stage.trim().ifBlank { "App" },
            message = message.trim().take(240),
            detail = detail.trim().take(480),
        )
        synchronized(lock) {
            while (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
            }
            entries.addLast(entry)
            runCatching {
                val file = logFile
                if (file != null) {
                    val snapshot = entries.takeLast(15).joinToString("\n\n") { it.formatLine() }
                    file.writeText(snapshot)
                }
            }
        }
        Log.w(TAG, "${entry.stage}: ${entry.message} ${entry.detail}".trim())
    }

    fun recordError(stage: String, throwable: Throwable, extraMessage: String = "") {
        val typeName = throwable::class.simpleName ?: "Throwable"
        val rawMsg = throwable.message.orEmpty().trim()
        val causeMsg = throwable.cause?.let { c ->
            "cause=${c::class.simpleName}: ${c.message.orEmpty().take(120)}"
        }.orEmpty()
        val topFrame = throwable.stackTrace.firstOrNull()?.let { f ->
            "at ${f.className.substringAfterLast('.')}.${f.methodName}(${f.fileName}:${f.lineNumber})"
        }.orEmpty()
        val summary = buildString {
            if (extraMessage.isNotBlank()) {
                append(extraMessage).append(" · ")
            }
            append(typeName)
            if (rawMsg.isNotBlank()) append(": ").append(rawMsg.take(180))
        }
        val detail = listOf(causeMsg, topFrame).filter { it.isNotBlank() }.joinToString(" | ")
        record(stage = stage, message = summary, detail = detail)
    }

    fun getRecentEntries(): List<DiagnosticEntry> = synchronized(lock) { entries.toList().reversed() }

    fun buildReportText(): String = synchronized(lock) {
        if (entries.isEmpty()) {
            "No recent errors recorded."
        } else {
            entries.toList().reversed().joinToString("\n\n") { it.formatLine() }
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            runCatching { logFile?.delete() }
        }
    }
}
