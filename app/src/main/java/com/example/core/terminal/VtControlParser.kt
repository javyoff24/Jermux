package com.example.core.terminal

/**
 * Lightweight VT100/ANSI line state processor for streaming terminal output.
 *
 * - Preserves SGR color/style escapes (`ESC [ ... m`) for [AnsiParser].
 * - Handles `\r` carriage-return line overwrites (progress bars from curl/wget/pip).
 * - Handles `\b` backspace and common erase sequences (`ESC [ 2J`, `ESC [ 3J`, `ESC [ K`, `ESC [ 2K`).
 */
class VtControlParser(
    private val onLine: (String) -> Unit,
    private val onClearScreen: () -> Unit = {}
) {
    private val current = StringBuilder()

    val partialLine: String
        get() = current.toString()

    fun feed(chunk: String) {
        var i = 0
        while (i < chunk.length) {
            val c = chunk[i]
            when {
                c == '\r' -> {
                    // Carriage return: if followed immediately by '\n', let '\n' commit the line.
                    if (i + 1 < chunk.length && chunk[i + 1] == '\n') {
                        i++
                        continue
                    }
                    // Otherwise overwrite current line (e.g. download progress bar)
                    current.setLength(0)
                }
                c == '\n' -> {
                    onLine(current.toString())
                    current.setLength(0)
                }
                c == '\b' -> {
                    if (current.isNotEmpty()) current.deleteCharAt(current.length - 1)
                }
                c == '\u001B' && i + 1 < chunk.length && chunk[i + 1] == '[' -> {
                    val endIdx = findCsiEnd(chunk, i + 2)
                    if (endIdx < 0) {
                        current.append(c)
                    } else {
                        val finalChar = chunk[endIdx]
                        val params = chunk.substring(i + 2, endIdx)
                        when (finalChar) {
                            'm' -> current.append(chunk, i, endIdx + 1) // Keep SGR colors/styles
                            'J' -> if (params == "2" || params == "3") {
                                current.setLength(0)
                                onClearScreen()
                            }
                            'K' -> if (params == "2") {
                                current.setLength(0)
                            }
                            // Drop unsupported cursor movement CSI sequences cleanly instead of garbling UI
                        }
                        i = endIdx
                    }
                }
                c == '\u0007' -> Unit // BEL ignored
                else -> current.append(c)
            }
            i++
        }
    }

    fun flush() {
        if (current.isNotEmpty()) {
            onLine(current.toString())
            current.setLength(0)
        }
    }

    private fun findCsiEnd(text: String, start: Int): Int {
        var idx = start
        while (idx < text.length) {
            val ch = text[idx]
            if (ch.code in 0x40..0x7E) return idx
            idx++
        }
        return -1
    }
}
