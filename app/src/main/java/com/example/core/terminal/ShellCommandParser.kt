package com.example.core.terminal

data class ChainedCommand(
    val command: String,
    val requirePrevSuccess: Boolean
)

data class RedirectSpec(
    val command: String,
    val outputFile: String?,
    val append: Boolean
)

/**
 * Quote-aware shell parser for chaining (`&&`, `;`), piping (`|`),
 * and output redirection (`>`, `>>`) so built-in commands like `pkg`,
 * `curl`, `tar`, and `dns` compose cleanly with standard Unix tools.
 */
object ShellCommandParser {

    fun splitChain(input: String): List<ChainedCommand> {
        val result = mutableListOf<ChainedCommand>()
        val buf = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escaped = false
        var requirePrev = false
        var i = 0

        fun flush(nextRequirePrev: Boolean) {
            val part = buf.toString().trim()
            if (part.isNotEmpty()) result.add(ChainedCommand(part, requirePrev))
            buf.setLength(0)
            requirePrev = nextRequirePrev
        }

        while (i < input.length) {
            val c = input[i]
            if (escaped) {
                buf.append(c)
                escaped = false
                i++
                continue
            }
            if (c == '\\' && !inSingle) {
                buf.append(c)
                escaped = true
                i++
                continue
            }
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle
                buf.append(c)
                i++
                continue
            }
            if (c == '"' && !inSingle) {
                inDouble = !inDouble
                buf.append(c)
                i++
                continue
            }
            if (!inSingle && !inDouble) {
                if (c == ';') {
                    flush(nextRequirePrev = false)
                    i++
                    continue
                }
                if (c == '&' && i + 1 < input.length && input[i + 1] == '&') {
                    flush(nextRequirePrev = true)
                    i += 2
                    continue
                }
            }
            buf.append(c)
            i++
        }
        flush(nextRequirePrev = false)
        return result
    }

    fun splitPipe(input: String): List<String> {
        val stages = mutableListOf<String>()
        val buf = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escaped = false
        var i = 0

        while (i < input.length) {
            val c = input[i]
            if (escaped) {
                buf.append(c); escaped = false; i++; continue
            }
            if (c == '\\' && !inSingle) {
                buf.append(c); escaped = true; i++; continue
            }
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle; buf.append(c); i++; continue
            }
            if (c == '"' && !inSingle) {
                inDouble = !inDouble; buf.append(c); i++; continue
            }
            if (!inSingle && !inDouble && c == '|') {
                // Do not split logical OR `||`
                if (i + 1 < input.length && input[i + 1] == '|') {
                    buf.append("||")
                    i += 2
                    continue
                }
                val part = buf.toString().trim()
                if (part.isNotEmpty()) stages.add(part)
                buf.setLength(0)
                i++
                continue
            }
            buf.append(c)
            i++
        }
        val tail = buf.toString().trim()
        if (tail.isNotEmpty()) stages.add(tail)
        return stages
    }

    fun parseRedirect(input: String): RedirectSpec {
        var inSingle = false
        var inDouble = false
        var escaped = false
        var redirectIdx = -1
        var append = false
        var i = 0

        while (i < input.length) {
            val c = input[i]
            if (escaped) {
                escaped = false; i++; continue
            }
            if (c == '\\' && !inSingle) {
                escaped = true; i++; continue
            }
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle; i++; continue
            }
            if (c == '"' && !inSingle) {
                inDouble = !inDouble; i++; continue
            }
            if (!inSingle && !inDouble && c == '>') {
                redirectIdx = i
                append = i + 1 < input.length && input[i + 1] == '>'
                break
            }
            i++
        }

        if (redirectIdx < 0) return RedirectSpec(input.trim(), null, false)
        val cmdPart = input.substring(0, redirectIdx).trim()
        val targetPart = input.substring(redirectIdx + if (append) 2 else 1)
            .trim()
            .trim('"', '\'')
            .ifEmpty { null }
        return RedirectSpec(cmdPart, targetPart, append)
    }
}
