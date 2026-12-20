package com.example.core.terminal

enum class LineKind {
    PROMPT,
    STDOUT,
    STDERR,
    SYSTEM
}

data class TerminalLine(
    val id: Long,
    val text: String,
    val kind: LineKind = LineKind.STDOUT
)

data class TerminalSession(
    val id: String,
    val title: String,
    val shellPath: String,
    val workingDir: String,
    val homeDir: String,
    val lines: List<TerminalLine> = emptyList(),
    val isRunning: Boolean = false,
    val partialOutput: String = "",
    val downloadProgress: Float? = null,
    val downloadLabel: String = "",
    val altScreenActive: Boolean = false,
    val altScreenLines: List<String> = emptyList()
) {
    val promptDir: String
        get() = when {
            workingDir == homeDir -> "~"
            workingDir.startsWith("$homeDir/") -> "~" + workingDir.removePrefix(homeDir)
            else -> workingDir
        }
}
