package com.kindlewriter

import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.locks.Condition

object WriterState {
    private val lock = ReentrantLock()
    private val changed: Condition = lock.newCondition()

    var text: String = ""
        private set
    var cursor: Int = 0
        private set
    var version: Long = 0
        private set
    var title: String = "untitled"
    var gistId: String? = null
    var gistToken: String? = null
    var googleScriptUrl: String? = null
    @Volatile var isActive: Boolean = false

    var onTextChanged: (() -> Unit)? = null

    /** Block until version changes from [sinceVersion], or timeout (ms). Returns current snapshot. */
    fun waitForChange(sinceVersion: Long, timeoutMs: Long = 30000): Map<String, Any?> {
        lock.lock()
        try {
            if (version == sinceVersion) {
                changed.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            return snapshotLocked()
        } finally {
            lock.unlock()
        }
    }

    private fun notifyChanged() {
        lock.lock()
        try {
            changed.signalAll()
        } finally {
            lock.unlock()
        }
        onTextChanged?.invoke()
    }

    fun processKey(key: String, ctrl: Boolean = false, alt: Boolean = false) {
        lock.lock()
        try {
            when {
                ctrl && key == "a" -> cursor = 0
                ctrl && key == "e" -> {
                    val nl = text.indexOf('\n', cursor)
                    cursor = if (nl != -1) nl else text.length
                }
                ctrl && key == "k" -> {
                    val nl = text.indexOf('\n', cursor)
                    val end = if (nl != -1) nl else text.length
                    text = text.substring(0, cursor) + text.substring(end)
                }
                key == "Backspace" || key == "DEL" -> {
                    if (cursor > 0) {
                        text = text.substring(0, cursor - 1) + text.substring(cursor)
                        cursor--
                    }
                }
                key == "Delete" -> {
                    if (cursor < text.length) {
                        text = text.substring(0, cursor) + text.substring(cursor + 1)
                    }
                }
                key == "ArrowLeft" || key == "DPAD_LEFT" -> {
                    if (ctrl) {
                        var p = cursor - 1
                        while (p > 0 && text[p - 1] == ' ') p--
                        while (p > 0 && text[p - 1] != ' ') p--
                        cursor = p
                    } else cursor = maxOf(0, cursor - 1)
                }
                key == "ArrowRight" || key == "DPAD_RIGHT" -> {
                    if (ctrl) {
                        var p = cursor
                        while (p < text.length && text[p] != ' ') p++
                        while (p < text.length && text[p] == ' ') p++
                        cursor = p
                    } else cursor = minOf(text.length, cursor + 1)
                }
                key == "ArrowUp" || key == "DPAD_UP" -> {
                    val lineStart = text.lastIndexOf('\n', maxOf(0, cursor - 1))
                    if (lineStart == -1) { cursor = 0 } else {
                        val col = cursor - lineStart - 1
                        val prevLineStart = text.lastIndexOf('\n', maxOf(0, lineStart - 1))
                        val pls = if (prevLineStart != -1) prevLineStart + 1 else 0
                        cursor = pls + minOf(col, lineStart - pls)
                    }
                }
                key == "ArrowDown" || key == "DPAD_DOWN" -> {
                    val nextNl = text.indexOf('\n', cursor)
                    if (nextNl == -1) { cursor = text.length } else {
                        val lineStart = text.lastIndexOf('\n', maxOf(0, cursor - 1))
                        val col = cursor - (if (lineStart != -1) lineStart + 1 else 0)
                        val nextLineStart = nextNl + 1
                        val nextNl2 = text.indexOf('\n', nextLineStart)
                        val nextLineLen = (if (nextNl2 != -1) nextNl2 else text.length) - nextLineStart
                        cursor = nextLineStart + minOf(col, nextLineLen)
                    }
                }
                key == "Home" -> {
                    val ls = text.lastIndexOf('\n', maxOf(0, cursor - 1))
                    cursor = if (ls != -1) ls + 1 else 0
                }
                key == "End" -> {
                    val nl = text.indexOf('\n', cursor)
                    cursor = if (nl != -1) nl else text.length
                }
                key == "Enter" -> { text = text.substring(0, cursor) + "\n" + text.substring(cursor); cursor++ }
                key == "Tab" -> { text = text.substring(0, cursor) + "    " + text.substring(cursor); cursor += 4 }
                key.length == 1 && !ctrl && !alt -> { text = text.substring(0, cursor) + key + text.substring(cursor); cursor++ }
            }
            version++
        } finally {
            lock.unlock()
        }
        notifyChanged()
    }

    fun insertBatch(chars: String) {
        lock.lock()
        try {
            text = text.substring(0, cursor) + chars + text.substring(cursor)
            cursor += chars.length
            version++
        } finally { lock.unlock() }
        notifyChanged()
    }

    fun clear() {
        lock.lock()
        try { text = ""; cursor = 0; version++; title = "untitled"; gistId = null }
        finally { lock.unlock() }
        notifyChanged()
    }

    fun setText(newText: String) {
        lock.lock()
        try { text = newText; cursor = newText.length; version++ }
        finally { lock.unlock() }
        notifyChanged()
    }

    fun snapshot(): Map<String, Any?> {
        lock.lock()
        try { return snapshotLocked() }
        finally { lock.unlock() }
    }

    private fun snapshotLocked() = mapOf(
        "text" to text, "cursor" to cursor, "version" to version,
        "title" to title, "gist_id" to gistId
    )
}
