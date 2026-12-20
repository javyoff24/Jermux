package com.example.core.terminal

/**
 * Lightweight 2D VT100/xterm screen buffer with cursor movement, erase operations,
 * SGR style persistence per cell, and alternate screen buffer (`ESC [ ? 1049 h/l`).
 */
class VtScreenBuffer(
    val rows: Int = 24,
    val cols: Int = 80
) {
    private var mainGrid = createGrid()
    private var altGrid = createGrid()
    private var cursorRow = 0
    private var cursorCol = 0
    private var currentSgr = ""

    var isAltScreen: Boolean = false
        private set

    private val activeGrid: Array<Array<Cell>>
        get() = if (isAltScreen) altGrid else mainGrid

    private data class Cell(val ch: Char = ' ', val sgr: String = "")

    private fun createGrid(): Array<Array<Cell>> =
        Array(rows) { Array(cols) { Cell() } }

    fun feed(input: String) {
        var i = 0
        while (i < input.length) {
            val c = input[i]
            when {
                c == '\u001B' && i + 1 < input.length && input[i + 1] == '[' -> {
                    val end = findCsiEnd(input, i + 2)
                    if (end < 0) break
                    val raw = input.substring(i + 2, end)
                    val cmd = input[end]
                    handleCsi(raw, cmd)
                    i = end
                }
                c == '\r' -> cursorCol = 0
                c == '\n' -> lineFeed()
                c == '\b' -> if (cursorCol > 0) cursorCol--
                c == '\t' -> cursorCol = ((cursorCol / 8 + 1) * 8).coerceAtMost(cols - 1)
                c == '\u0007' -> Unit
                c.code >= 32 -> {
                    if (cursorCol >= cols) {
                        cursorCol = 0
                        lineFeed()
                    }
                    activeGrid[cursorRow][cursorCol] = Cell(c, currentSgr)
                    cursorCol++
                }
            }
            i++
        }
    }

    private fun handleCsi(raw: String, cmd: Char) {
        if (raw.startsWith("?")) {
            val code = raw.removePrefix("?")
            if (code == "1049" || code == "47" || code == "1047") {
                if (cmd == 'h') {
                    isAltScreen = true
                    altGrid = createGrid()
                    cursorRow = 0; cursorCol = 0
                } else if (cmd == 'l') {
                    isAltScreen = false
                    cursorRow = 0; cursorCol = 0
                }
            }
            return
        }

        val params = if (raw.isEmpty()) emptyList() else raw.split(';').map { it.toIntOrNull() ?: 0 }
        val p1 = params.getOrNull(0)?.takeIf { it > 0 } ?: 1
        val p2 = params.getOrNull(1)?.takeIf { it > 0 } ?: 1

        when (cmd) {
            'm' -> {
                currentSgr = if (raw.isEmpty() || raw == "0") "" else "\u001B[${raw}m"
            }
            'H', 'f' -> {
                cursorRow = (p1 - 1).coerceIn(0, rows - 1)
                cursorCol = (p2 - 1).coerceIn(0, cols - 1)
            }
            'A' -> cursorRow = (cursorRow - p1).coerceAtLeast(0)
            'B' -> cursorRow = (cursorRow + p1).coerceAtMost(rows - 1)
            'C' -> cursorCol = (cursorCol + p1).coerceAtMost(cols - 1)
            'D' -> cursorCol = (cursorCol - p1).coerceAtLeast(0)
            'G' -> cursorCol = (p1 - 1).coerceIn(0, cols - 1)
            'd' -> cursorRow = (p1 - 1).coerceIn(0, rows - 1)
            'J' -> when (params.getOrNull(0) ?: 0) {
                0 -> {
                    clearLineRange(cursorRow, cursorCol, cols)
                    for (r in cursorRow + 1 until rows) clearLineRange(r, 0, cols)
                }
                1 -> {
                    for (r in 0 until cursorRow) clearLineRange(r, 0, cols)
                    clearLineRange(cursorRow, 0, (cursorCol + 1).coerceAtMost(cols))
                }
                2, 3 -> {
                    for (r in 0 until rows) clearLineRange(r, 0, cols)
                    if (cmd == 'J' && (params.getOrNull(0) ?: 0) == 2) {
                        cursorRow = 0; cursorCol = 0
                    }
                }
            }
            'K' -> when (params.getOrNull(0) ?: 0) {
                0 -> clearLineRange(cursorRow, cursorCol, cols)
                1 -> clearLineRange(cursorRow, 0, (cursorCol + 1).coerceAtMost(cols))
                2 -> clearLineRange(cursorRow, 0, cols)
            }
        }
    }

    private fun clearLineRange(row: Int, startCol: Int, endColExclusive: Int) {
        val line = activeGrid[row]
        for (c in startCol until endColExclusive) line[c] = Cell()
    }

    private fun lineFeed() {
        if (cursorRow < rows - 1) {
            cursorRow++
        } else {
            val grid = activeGrid
            for (r in 0 until rows - 1) grid[r] = grid[r + 1]
            grid[rows - 1] = Array(cols) { Cell() }
        }
    }

    fun renderLines(): List<String> {
        val grid = activeGrid
        return grid.map { row ->
            val lastNonEmpty = row.indexOfLast { it.ch != ' ' || it.sgr.isNotEmpty() }
            if (lastNonEmpty < 0) {
                ""
            } else {
                val sb = StringBuilder()
                var activeStyle = ""
                for (c in 0..lastNonEmpty) {
                    val cell = row[c]
                    if (cell.sgr != activeStyle) {
                        if (cell.sgr.isEmpty()) sb.append("\u001B[0m") else sb.append(cell.sgr)
                        activeStyle = cell.sgr
                    }
                    sb.append(cell.ch)
                }
                if (activeStyle.isNotEmpty()) sb.append("\u001B[0m")
                sb.toString()
            }
        }
    }

    private fun findCsiEnd(text: String, start: Int): Int {
        var idx = start
        while (idx < text.length) {
            if (text[idx].code in 0x40..0x7E) return idx
            idx++
        }
        return -1
    }
}
