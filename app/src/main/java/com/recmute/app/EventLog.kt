package com.recmute.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Tiny in-memory log shared between the service and the UI. */
object EventLog {
    private const val MAX_LINES = 300
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** Set by MainActivity while visible; called on the main thread. */
    @Volatile var listener: ((String) -> Unit)? = null

    @Synchronized
    fun add(line: String) {
        val full = fmt.format(Date()) + "  " + line
        lines.addLast(full)
        while (lines.size > MAX_LINES) lines.removeFirst()
        listener?.invoke(full)
    }

    @Synchronized
    fun all(): String = lines.joinToString("\n")
}
