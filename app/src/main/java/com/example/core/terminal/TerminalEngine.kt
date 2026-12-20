package com.example.core.terminal

import com.example.core.process.ProcessManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class EditorRequest(
    val file: File,
    val initialContent: String
)

data class CompletionResult(
    val updatedInput: String?,
    val candidates: List<String>
)

/**
 * Termux-style multi-session shell engine running real `/system/bin/sh` commands,
 * plus integrated CLI tools (`edit`/`nano`, `curl`, `wget`, `dns`, `ping`, `http-server`,
 * `zip`, `unzip`, `tar`, `alias`, `unalias`, `source`, `jermux`, `pkg`) and `.jermuxrc` loading.
 */
class TerminalEngine(
    private val appContext: android.content.Context? = null,
    val homeDir: File,
    private val prefixDir: File,
    private val tmpDir: File,
    private val distrosDir: File,
    private val nativeLibDir: File? = null,
    private val processManager: ProcessManager,
    private val prefs: TerminalPrefs
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lineId = AtomicLong(1L)
    private val sessionEnv = ConcurrentHashMap<String, MutableMap<String, String>>()
    private val aliases = ConcurrentHashMap<String, String>()
    private val activeProcesses = ConcurrentHashMap<String, Process>()
    private val activePtys = ConcurrentHashMap<String, NativePtySession>()
    private val sessionSizes = ConcurrentHashMap<String, Pair<Int, Int>>()

    private val netTools = ShellNetTools()
    private val sshTools = ShellSshTools(homeDir, prefixDir)
    private val storageTools = ShellStorageTools(appContext, homeDir)
    private val linuxTools = ShellLinuxTools(homeDir, prefixDir, tmpDir, distrosDir, nativeLibDir, netTools.client)
    private val rcFile = File(homeDir, ".jermuxrc")

    private val _sessions = MutableStateFlow<List<TerminalSession>>(emptyList())
    val sessions: StateFlow<List<TerminalSession>> = _sessions.asStateFlow()

    private val _activeSessionId = MutableStateFlow("")
    val activeSessionId: StateFlow<String> = _activeSessionId.asStateFlow()

    private val _history = MutableStateFlow(prefs.loadHistory())
    val history: StateFlow<List<String>> = _history.asStateFlow()

    private val _editorRequest = MutableStateFlow<EditorRequest?>(null)
    val editorRequest: StateFlow<EditorRequest?> = _editorRequest.asStateFlow()

    private val _storagePickerRequest = MutableStateFlow(false)
    val storagePickerRequest: StateFlow<Boolean> = _storagePickerRequest.asStateFlow()

    private val maxScrollback = 3000

    init {
        homeDir.mkdirs()
        File(prefixDir, "bin").mkdirs()
        tmpDir.mkdirs()
        distrosDir.mkdirs()
        ensureRcFile()
        loadRcInto(null)
    }

    private fun ensureRcFile() {
        if (!rcFile.exists()) {
            rcFile.writeText(
                """
                # ~/.jermuxrc — loaded automatically when a session opens
                alias ll='ls -la'
                alias la='ls -A'
                alias ..='cd ..'
                """.trimIndent() + "\n"
            )
        }
    }

    private fun loadRcInto(sessionId: String?) {
        if (!rcFile.exists()) return
        runCatching {
            rcFile.readLines().forEach { raw ->
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                when {
                    line.startsWith("alias ") && line.contains("=") -> {
                        val rest = line.removePrefix("alias ").trim()
                        val name = rest.substringBefore('=').trim()
                        val value = rest.substringAfter('=').trim().trim('\'', '"')
                        if (name.matches(Regex("[A-Za-z0-9._-]+"))) {
                            aliases[name] = value
                        }
                    }
                    line.startsWith("export ") && line.contains("=") && sessionId != null -> {
                        val rest = line.removePrefix("export ").trim()
                        val k = rest.substringBefore('=').trim()
                        val v = rest.substringAfter('=').trim().trim('\'', '"')
                        if (k.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) {
                            sessionEnv.getOrPut(sessionId) { mutableMapOf() }[k] = v
                        }
                    }
                }
            }
        }
    }

    private fun persistAliasesToRc() {
        runCatching {
            val existingLines = if (rcFile.exists()) rcFile.readLines() else emptyList()
            val nonAlias = existingLines.filterNot { it.trimStart().startsWith("alias ") }
            val aliasLines = aliases.entries.sortedBy { it.key }.map { (k, v) -> "alias $k='$v'" }
            val merged = (nonAlias + aliasLines).joinToString("\n").trim() + "\n"
            rcFile.writeText(merged)
        }
    }

    fun ensureSession() {
        if (_sessions.value.isEmpty()) createSession()
    }

    fun createSession(): TerminalSession {
        val id = UUID.randomUUID().toString()
        val num = _sessions.value.size + 1
        val shell = "/system/bin/sh"
        val session = TerminalSession(
            id = id,
            title = "Session $num",
            shellPath = shell,
            workingDir = homeDir.absolutePath,
            homeDir = homeDir.absolutePath,
            lines = listOf(
                TerminalLine(lineId.getAndIncrement(), "Welcome to \u001B[1;32mJermux\u001B[0m!", LineKind.SYSTEM),
                TerminalLine(lineId.getAndIncrement(), "", LineKind.STDOUT),
                TerminalLine(lineId.getAndIncrement(), "Shell: $shell  •  rc: ~/.jermuxrc", LineKind.STDOUT),
                TerminalLine(lineId.getAndIncrement(), "Type \u001B[36mhelp\u001B[0m, \u001B[36mjermux doctor\u001B[0m, or any command.", LineKind.STDOUT),
                TerminalLine(lineId.getAndIncrement(), "", LineKind.STDOUT)
            )
        )
        sessionEnv[id] = mutableMapOf()
        loadRcInto(id)
        _sessions.value = _sessions.value + session
        _activeSessionId.value = id
        return session
    }

    fun renameSession(id: String, newTitle: String) {
        val clean = newTitle.trim().take(24)
        if (clean.isEmpty()) return
        updateSession(id) { it.copy(title = clean) }
    }

    fun selectSession(id: String) {
        if (_sessions.value.any { it.id == id }) _activeSessionId.value = id
    }

    fun closeSession(id: String) {
        activePtys.remove(id)?.close()
        activeProcesses.remove(id)?.destroyForcibly()
        processManager.killForSession(id)
        sessionEnv.remove(id)
        val remaining = _sessions.value.filterNot { it.id == id }
        _sessions.value = remaining
        if (remaining.isEmpty()) {
            createSession()
        } else if (_activeSessionId.value == id) {
            _activeSessionId.value = remaining.last().id
        }
    }

    fun clearSession(id: String) {
        updateSession(id) { it.copy(lines = emptyList(), partialOutput = "") }
    }

    fun clearHistory() {
        _history.value = emptyList()
        prefs.saveHistory(emptyList())
    }

    fun closeEditor() {
        _editorRequest.value = null
    }

    fun onStorageFolderSelected(uri: android.net.Uri?) {
        _storagePickerRequest.value = false
        val sid = _activeSessionId.value
        if (uri != null) {
            storageTools.saveTreeUri(uri)
            appendLine(sid, "\u001B[32mShared storage linked via SAF. Use 'jermux storage list' or 'jermux storage import <file>'.\u001B[0m", LineKind.SYSTEM)
        } else {
            appendLine(sid, "Storage picker cancelled.", LineKind.SYSTEM)
        }
    }

    fun saveEditorFile(file: File, content: String) {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(content, Charsets.UTF_8)
            appendLine(_activeSessionId.value, "Saved ${file.name} (${content.toByteArray().size} B)", LineKind.SYSTEM)
        }.onFailure { err ->
            appendLine(_activeSessionId.value, "edit: ${err.message}", LineKind.STDERR)
        }
        _editorRequest.value = null
    }

    fun sendInterrupt(id: String) {
        val pty = activePtys.remove(id)
        if (pty != null) {
            runCatching { pty.outputStream.write(byteArrayOf(3)); pty.outputStream.flush() }
            pty.close()
            flushPartial(id, LineKind.STDOUT)
            appendLine(id, "^C", LineKind.STDERR)
            updateSession(id) { it.copy(isRunning = false, partialOutput = "") }
            return
        }
        val proc = activeProcesses.remove(id)
        if (proc != null) {
            runCatching {
                proc.destroy()
                if (proc.isAlive) proc.destroyForcibly()
            }
            processManager.killForSession(id)
            flushPartial(id, LineKind.STDOUT)
            appendLine(id, "^C", LineKind.STDERR)
        } else {
            val s = _sessions.value.firstOrNull { it.id == id }
            if (s != null) {
                appendLine(id, "\u001B[32m${s.promptDir} $\u001B[0m ^C", LineKind.PROMPT)
            }
        }
        updateSession(id) { it.copy(isRunning = false, partialOutput = "") }
    }

    fun sendRawBytes(sessionId: String, bytes: ByteArray) {
        scope.launch {
            val pty = activePtys[sessionId]
            if (pty != null) {
                runCatching { pty.outputStream.write(bytes); pty.outputStream.flush() }
                return@launch
            }
            val proc = activeProcesses[sessionId]
            if (proc != null && proc.isAlive) {
                runCatching { proc.outputStream.write(bytes); proc.outputStream.flush() }
            }
        }
    }

    fun resizeTerminal(sessionId: String, rows: Int, cols: Int) {
        val r = rows.coerceIn(10, 120)
        val c = cols.coerceIn(20, 240)
        val prev = sessionSizes[sessionId]
        if (prev != null && prev.first == r && prev.second == c) return
        sessionSizes[sessionId] = r to c
        activePtys[sessionId]?.resize(r, c)
    }

    fun submit(sessionId: String, rawInput: String) {
        val runningPty = activePtys[sessionId]
        if (runningPty != null) {
            appendLine(sessionId, rawInput, LineKind.PROMPT)
            scope.launch {
                runCatching {
                    runningPty.outputStream.write((rawInput + "\n").toByteArray(Charsets.UTF_8))
                    runningPty.outputStream.flush()
                }.onFailure {
                    appendLine(sessionId, "pty stdin: ${it.message}", LineKind.STDERR)
                }
            }
            return
        }
        val running = activeProcesses[sessionId]
        if (running != null && running.isAlive) {
            appendLine(sessionId, rawInput, LineKind.PROMPT)
            scope.launch {
                runCatching {
                    running.outputStream.write((rawInput + "\n").toByteArray(Charsets.UTF_8))
                    running.outputStream.flush()
                }.onFailure {
                    appendLine(sessionId, "stdin: ${it.message}", LineKind.STDERR)
                }
            }
            return
        }

        val session = _sessions.value.firstOrNull { it.id == sessionId } ?: return
        val cmd = rawInput.trim()
        appendLine(
            sessionId,
            "\u001B[32m${session.promptDir}\u001B[0m \u001B[1;32m$\u001B[0m $rawInput",
            LineKind.PROMPT
        )
        if (cmd.isEmpty()) return

        recordHistory(cmd)

        val expanded = expandAlias(cmd)
        scope.launch {
            updateSession(sessionId) { it.copy(isRunning = true, partialOutput = "") }
            try {
                execute(sessionId, expanded)
            } catch (ex: Exception) {
                appendLine(sessionId, ex.message ?: "Command failed", LineKind.STDERR)
            } finally {
                flushPartial(sessionId, LineKind.STDOUT)
                updateSession(sessionId) { it.copy(isRunning = false, partialOutput = "") }
            }
        }
    }

    private fun expandAlias(cmd: String): String {
        val first = cmd.substringBefore(' ')
        val rest = if (cmd.contains(' ')) " " + cmd.substringAfter(' ') else ""
        val mapped = aliases[first] ?: return cmd
        return mapped + rest
    }

    private val builtinNames = setOf(
        "clear", "exit", "help", "history", "cd", "export", "unset",
        "alias", "unalias", "source", ".", "edit", "nano",
        "curl", "wget", "dns", "ping", "http-server",
        "zip", "unzip", "tar", "jermux", "pkg", "ssh", "ssh-keygen"
    )

    private suspend fun execute(sessionId: String, command: String) = withContext(Dispatchers.IO) {
        val chain = ShellCommandParser.splitChain(command)
        var lastCode = 0
        for (item in chain) {
            if (item.requirePrevSuccess && lastCode != 0) break
            val expanded = expandAlias(item.command)
            lastCode = executePipeline(sessionId, expanded)
        }
    }

    private fun executePipeline(sessionId: String, command: String): Int {
        val stages = ShellCommandParser.splitPipe(command)
        if (stages.isEmpty()) return 0
        val firstCmd = tokenize(stages[0]).firstOrNull() ?: return 0

        // When piping or redirecting a built-in command, capture its stdout cleanly
        val redirect = ShellCommandParser.parseRedirect(stages.last())
        val isBuiltinFirst = firstCmd in builtinNames

        if (stages.size > 1 && isBuiltinFirst) {
            val captured = StringBuilder()
            val code = executeSingle(sessionId, stages[0]) { line, kind ->
                if (kind == LineKind.STDOUT) {
                    captured.append(AnsiParser.stripAnsi(line)).append('\n')
                } else {
                    appendLine(sessionId, line, kind)
                }
            }
            val rightPipeline = stages.drop(1).joinToString(" | ")
            val session = _sessions.value.firstOrNull { it.id == sessionId } ?: return code
            val cwd = File(session.workingDir).let { if (it.exists() && it.isDirectory) it else homeDir }
            return runExternalProcess(
                sessionId = sessionId,
                cmdList = listOf(session.shellPath, "-c", rightPipeline),
                cwd = cwd,
                extraEnv = emptyMap(),
                stdinBytes = captured.toString().toByteArray(Charsets.UTF_8),
                emit = { line, kind -> appendLine(sessionId, line, kind) }
            )
        }

        if (stages.size == 1 && isBuiltinFirst && redirect.outputFile != null) {
            val session = _sessions.value.firstOrNull { it.id == sessionId } ?: return 1
            val cwd = File(session.workingDir).let { if (it.exists() && it.isDirectory) it else homeDir }
            val outFile = resolvePath(redirect.outputFile, cwd)
            val captured = StringBuilder()
            val code = executeSingle(sessionId, redirect.command) { line, kind ->
                if (kind == LineKind.STDOUT) {
                    captured.append(AnsiParser.stripAnsi(line)).append('\n')
                } else {
                    appendLine(sessionId, line, kind)
                }
            }
            runCatching {
                outFile.parentFile?.mkdirs()
                if (redirect.append) outFile.appendText(captured.toString(), Charsets.UTF_8)
                else outFile.writeText(captured.toString(), Charsets.UTF_8)
            }.onFailure { err ->
                appendLine(sessionId, "redirect: ${err.message}", LineKind.STDERR)
                return 1
            }
            return code
        }

        if (stages.size == 1 && isBuiltinFirst) {
            return executeSingle(sessionId, command) { line, kind -> appendLine(sessionId, line, kind) }
        }

        // Pure external shell command/pipeline/redirection -> hand directly to /system/bin/sh
        val session = _sessions.value.firstOrNull { it.id == sessionId } ?: return 1
        val cwd = File(session.workingDir).let { if (it.exists() && it.isDirectory) it else homeDir }
        return runExternalProcess(
            sessionId = sessionId,
            cmdList = listOf(session.shellPath, "-c", command),
            cwd = cwd,
            extraEnv = emptyMap(),
            stdinBytes = null,
            emit = { line, kind -> appendLine(sessionId, line, kind) }
        )
    }

    private fun executeSingle(
        sessionId: String,
        command: String,
        emit: (String, LineKind) -> Unit
    ): Int {
        val session = _sessions.value.firstOrNull { it.id == sessionId } ?: return 1
        val cwd = File(session.workingDir).let { if (it.exists() && it.isDirectory) it else homeDir }
        val tokens = tokenize(command)
        val cmd = tokens.firstOrNull() ?: return 0
        val args = tokens.drop(1)

        when (cmd) {
            "clear" -> { clearSession(sessionId); return 0 }
            "exit" -> { closeSession(sessionId); return 0 }
            "help" -> {
                emit("\u001B[1;32mJermux Built-ins & Tools\u001B[0m", LineKind.STDOUT)
                emit("  Shell:   cd, export, unset, alias, unalias, source, history, clear, exit  (| > >> && ;)", LineKind.STDOUT)
                emit("  Editor:  edit <file>  (or nano <file>)", LineKind.STDOUT)
                emit("  Archive: zip, unzip, tar (-tzf | -xzf | -xf)", LineKind.STDOUT)
                emit("  Network: curl, wget, dns, ping, http-server [port|stop|status]", LineKind.STDOUT)
                emit("  SSH:     ssh, ssh-keygen [-t rsa|ecdsa | -l | -d name]", LineKind.STDOUT)
                emit("  Linux:   jermux doctor | setup-storage | storage | apk-keys | proot | distro", LineKind.STDOUT)
                emit("  Pkg:     pkg <update|upgrade|search|info|install|uninstall|autoremove|list|clean|repo>", LineKind.STDOUT)
                emit("  Keys:    ^C stop  ^L clear  ^D exit  ^F search  ^N new  ^U/^W edit", LineKind.STDOUT)
                return 0
            }
            "history" -> {
                _history.value.reversed().forEachIndexed { i, h ->
                    emit("${(i + 1).toString().padStart(4)}  $h", LineKind.STDOUT)
                }
                return 0
            }
            "cd" -> {
                val arg = args.firstOrNull().orEmpty()
                val target = resolvePath(arg.ifEmpty { "~" }, cwd)
                return if (target.exists() && target.isDirectory) {
                    updateSession(sessionId) { it.copy(workingDir = target.absolutePath) }
                    0
                } else {
                    emit("sh: cd: $arg: No such directory", LineKind.STDERR)
                    1
                }
            }
            "export" -> {
                val raw = command.removePrefix("export").trim()
                if (raw.contains("=")) {
                    val k = raw.substringBefore('=').trim()
                    val v = raw.substringAfter('=').trim().trim('\'', '"')
                    if (k.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) {
                        sessionEnv.getOrPut(sessionId) { mutableMapOf() }[k] = v
                    } else {
                        emit("sh: export: '$k': invalid identifier", LineKind.STDERR)
                        return 1
                    }
                } else {
                    sessionEnv[sessionId]?.forEach { (k, v) -> emit("export $k='$v'", LineKind.STDOUT) }
                }
                return 0
            }
            "unset" -> {
                args.forEach { sessionEnv[sessionId]?.remove(it) }
                return 0
            }
            "alias" -> {
                val raw = command.removePrefix("alias").trim()
                if (raw.isEmpty()) {
                    if (aliases.isEmpty()) emit("(no aliases)", LineKind.STDOUT)
                    aliases.entries.sortedBy { it.key }.forEach { (k, v) ->
                        emit("alias $k='$v'", LineKind.STDOUT)
                    }
                } else if (raw.contains("=")) {
                    val k = raw.substringBefore('=').trim()
                    val v = raw.substringAfter('=').trim().trim('\'', '"')
                    if (k.matches(Regex("[A-Za-z0-9._-]+"))) {
                        aliases[k] = v
                        persistAliasesToRc()
                    } else {
                        emit("alias: invalid name '$k'", LineKind.STDERR)
                        return 1
                    }
                } else {
                    val existing = aliases[raw]
                    if (existing != null) emit("alias $raw='$existing'", LineKind.STDOUT)
                    else { emit("alias: $raw: not found", LineKind.STDERR); return 1 }
                }
                return 0
            }
            "unalias" -> {
                val name = args.firstOrNull() ?: run { emit("Usage: unalias <name>", LineKind.STDERR); return 1 }
                if (aliases.remove(name) != null) persistAliasesToRc()
                else { emit("unalias: $name: not found", LineKind.STDERR); return 1 }
                return 0
            }
            "source", "." -> {
                val target = resolvePath(args.firstOrNull() ?: "~/.jermuxrc", cwd)
                if (!target.exists()) {
                    emit("source: ${target.name}: No such file", LineKind.STDERR)
                    return 1
                } else {
                    loadRcInto(sessionId)
                    emit("Loaded ${target.name}", LineKind.SYSTEM)
                }
                return 0
            }
            "edit", "nano" -> {
                val name = args.firstOrNull() ?: run {
                    emit("Usage: $cmd <file>", LineKind.STDERR); return 1
                }
                val file = resolvePath(name, cwd)
                if (file.isDirectory) {
                    emit("$cmd: ${file.name} is a directory", LineKind.STDERR)
                    return 1
                }
                if (file.exists() && file.length() > 512 * 1024) {
                    emit("$cmd: file exceeds 512 KB editor limit", LineKind.STDERR)
                    return 1
                }
                val initial = if (file.exists()) file.readText(Charsets.UTF_8) else ""
                _editorRequest.value = EditorRequest(file, initial)
                return 0
            }
            "curl" -> { netTools.runCurl(args, cwd, emit); return 0 }
            "wget" -> { netTools.runWget(args, cwd, emit); return 0 }
            "dns" -> { netTools.runDns(args, emit); return 0 }
            "ping" -> { netTools.runPing(args, emit); return 0 }
            "http-server" -> { netTools.runHttpServer(args, cwd, emit); return 0 }
            "ssh-keygen" -> { sshTools.runKeygen(args, emit); return 0 }
            "ssh" -> {
                val sshBin = sshTools.resolveSshBinary()
                return if (sshBin != null) {
                    runExternalProcess(sessionId, listOf(sshBin.absolutePath) + args, cwd, emptyMap(), null, emit)
                } else {
                    emit("ssh: OpenSSH client is not installed on this device.", LineKind.STDERR)
                    emit("Generate keys now with 'ssh-keygen', or install openssh inside Alpine/PRoot ('jermux distro launch alpine apk add openssh').", LineKind.SYSTEM)
                    127
                }
            }
            "zip" -> {
                if (args.size < 2) {
                    emit("Usage: zip <output.zip> <file|dir>...", LineKind.STDERR)
                    return 1
                }
                val outZip = resolvePath(args[0], cwd)
                val srcs = args.drop(1).map { resolvePath(it, cwd) }
                val stats = ShellArchiveTools.createZip(outZip, srcs)
                emit("Created ${outZip.name} (${stats.files} files, ${stats.bytes / 1024} KB)", LineKind.STDOUT)
                return 0
            }
            "unzip" -> {
                val zipArg = args.firstOrNull { !it.startsWith("-") } ?: run {
                    emit("Usage: unzip <file.zip> [-d dest]", LineKind.STDERR); return 1
                }
                val destIdx = args.indexOf("-d")
                val dest = if (destIdx >= 0 && destIdx + 1 < args.size) resolvePath(args[destIdx + 1], cwd) else cwd
                val stats = ShellArchiveTools.extractZip(resolvePath(zipArg, cwd), dest)
                emit("Extracted ${stats.files} file(s) to ${dest.name}/ (${stats.skipped} unsafe skipped)", LineKind.STDOUT)
                return 0
            }
            "tar" -> {
                runTarCommand(args, cwd, emit)
                return 0
            }
            "jermux" -> {
                var exitCode = 0
                val progressCb: (Float?, String) -> Unit = { pct, label ->
                    updateSession(sessionId) { it.copy(downloadProgress = pct, downloadLabel = label) }
                }
                linuxTools.runJermux(
                    args = args,
                    cwd = cwd,
                    onEnterDir = { dir -> updateSession(sessionId) { it.copy(workingDir = dir.absolutePath) } },
                    onExecExternal = { cmdList, workDir, extraEnv ->
                        exitCode = runExternalProcess(sessionId, cmdList, workDir, extraEnv, null, emit)
                    },
                    onProgress = progressCb,
                    onRequestStoragePicker = { _storagePickerRequest.value = true },
                    storageTools = storageTools,
                    emit = emit
                )
                return exitCode
            }
            "pkg" -> {
                val progressCb: (Float?, String) -> Unit = { pct, label ->
                    updateSession(sessionId) { it.copy(downloadProgress = pct, downloadLabel = label) }
                }
                linuxTools.runPkg(args, progressCb, emit)
                return 0
            }
        }

        return runExternalProcess(sessionId, listOf(session.shellPath, "-c", command), cwd, emptyMap(), null, emit)
    }

    private fun runExternalProcess(
        sessionId: String,
        cmdList: List<String>,
        cwd: File,
        extraEnv: Map<String, String>,
        stdinBytes: ByteArray?,
        emit: (String, LineKind) -> Unit
    ): Int {
        // Use real native Rust PTY session for direct interactive shells when libjermux_core.so is bundled
        if (stdinBytes == null && cmdList.size == 1 && com.example.core.process.NativeBridge.isNativeLoaded) {
            val (rows, cols) = sessionSizes[sessionId] ?: (28 to 80)
            val pty = NativePtySession.open(cmdList[0], cwd.absolutePath, rows, cols)
            if (pty != null) {
                activePtys[sessionId] = pty
                streamOutput(sessionId, pty.inputStream, LineKind.STDOUT, emit)
                pty.close()
                activePtys.remove(sessionId)
                return 0
            }
        }

        val pb = ProcessBuilder(cmdList)
        pb.directory(cwd)
        val env = pb.environment()
        env["HOME"] = homeDir.absolutePath
        env["PREFIX"] = prefixDir.absolutePath
        env["TMPDIR"] = tmpDir.absolutePath
        env["TERM"] = "xterm-256color"
        val basePath = env["PATH"] ?: "/system/bin:/system/xbin"
        env["PATH"] = "${File(prefixDir, "bin").absolutePath}:$basePath"
        sessionEnv[sessionId]?.forEach { (k, v) -> env[k] = v }
        extraEnv.forEach { (k, v) -> env[k] = v }

        val label = cmdList.joinToString(" ").take(80)
        val procId = UUID.randomUUID().toString()
        val proc = pb.start()
        activeProcesses[sessionId] = proc
        processManager.register(procId, sessionId, label, cwd.absolutePath, proc)

        if (stdinBytes != null) {
            runCatching {
                proc.outputStream.use { it.write(stdinBytes); it.flush() }
            }
        }

        val outJob = scope.launch { streamOutput(sessionId, proc.inputStream, LineKind.STDOUT, emit) }
        val errJob = scope.launch { streamOutput(sessionId, proc.errorStream, LineKind.STDERR, emit) }

        val code = proc.waitFor()
        kotlinx.coroutines.runBlocking {
            outJob.join()
            errJob.join()
        }
        activeProcesses.remove(sessionId)
        processManager.unregister(procId)

        if (code != 0) {
            emit("\u001B[90m[exit $code]\u001B[0m", LineKind.SYSTEM)
        }
        return code
    }

    private fun runTarCommand(args: List<String>, cwd: File, emit: (String, LineKind) -> Unit) {
        val flags = args.firstOrNull { it.startsWith("-") && it != "-C" }.orEmpty()
        val fileIdx = args.indexOfFirst { !it.startsWith("-") }
        if (fileIdx < 0) {
            emit("Usage: tar <-xzf|-tzf|-xf|-tf> <archive> [-C dest]", LineKind.STDERR)
            return
        }
        val archive = resolvePath(args[fileIdx], cwd)
        if (!archive.exists()) {
            emit("tar: ${archive.name}: No such file", LineKind.STDERR)
            return
        }
        val gzip = flags.contains('z') || archive.name.endsWith(".gz") || archive.name.endsWith(".tgz")
        if (flags.contains('t')) {
            val entries = ShellArchiveTools.listTar(archive, gzip)
            entries.take(200).forEach { emit(it, LineKind.STDOUT) }
            if (entries.size > 200) emit("… (${entries.size - 200} more entries)", LineKind.SYSTEM)
        } else {
            val cIdx = args.indexOf("-C")
            val dest = if (cIdx >= 0 && cIdx + 1 < args.size) resolvePath(args[cIdx + 1], cwd) else cwd
            val stats = ShellArchiveTools.extractTar(archive, dest, gzip)
            emit("Extracted ${stats.files} file(s) to ${dest.name}/ (${stats.skipped} skipped)", LineKind.STDOUT)
        }
    }

    private fun resolvePath(raw: String, cwd: File): File = when {
        raw == "~" -> homeDir
        raw.startsWith("~/") -> File(homeDir, raw.removePrefix("~/"))
        raw.startsWith("/") -> File(raw)
        else -> File(cwd, raw)
    }.canonicalFile

    private fun tokenize(command: String): List<String> {
        val result = mutableListOf<String>()
        val regex = Regex("[^\\s\"']+|\"([^\"]*)\"|'([^']*)'")
        for (m in regex.findAll(command.trim())) {
            result.add(
                when {
                    m.groupValues[1].isNotEmpty() -> m.groupValues[1]
                    m.groupValues[2].isNotEmpty() -> m.groupValues[2]
                    else -> m.value
                }
            )
        }
        return result
    }

    private fun streamOutput(
        sessionId: String,
        stream: InputStream,
        kind: LineKind,
        emit: (String, LineKind) -> Unit = { line, k -> appendLine(sessionId, line, k) }
    ) {
        val reader = InputStreamReader(stream, Charsets.UTF_8)
        val buf = CharArray(1024)
        val (rows, cols) = sessionSizes[sessionId] ?: (28 to 90)
        val screenBuffer = if (kind == LineKind.STDOUT) VtScreenBuffer(rows = rows, cols = cols) else null
        val vt = VtControlParser(
            onLine = { line -> emit(line, kind) },
            onClearScreen = { clearSession(sessionId) }
        )
        while (true) {
            val n = runCatching { reader.read(buf) }.getOrDefault(-1)
            if (n <= 0) break
            val chunk = String(buf, 0, n)
            if (screenBuffer != null && (screenBuffer.isAltScreen || chunk.contains("\u001B[?1049h") || chunk.contains("\u001B[?47h"))) {
                screenBuffer.feed(chunk)
                val active = screenBuffer.isAltScreen
                updateSession(sessionId) {
                    it.copy(
                        altScreenActive = active,
                        altScreenLines = if (active) screenBuffer.renderLines() else emptyList(),
                        partialOutput = ""
                    )
                }
            } else {
                vt.feed(chunk)
                if (kind == LineKind.STDOUT) {
                    updateSession(sessionId) { it.copy(partialOutput = vt.partialLine) }
                }
            }
        }
        vt.flush()
        if (screenBuffer != null && screenBuffer.isAltScreen) {
            updateSession(sessionId) { it.copy(altScreenActive = false, altScreenLines = emptyList()) }
        }
    }

    fun complete(sessionId: String, input: String): String? =
        completeDetailed(sessionId, input).updatedInput

    fun completeDetailed(sessionId: String, input: String): CompletionResult {
        val session = _sessions.value.firstOrNull { it.id == sessionId } ?: return CompletionResult(null, emptyList())
        val prefix = if (input.contains(' ')) input.substringBeforeLast(' ') + " " else ""
        val token = input.substringAfterLast(' ')
        if (token.isEmpty()) return CompletionResult(null, emptyList())

        val dir = if (token.contains('/')) {
            val sub = token.substringBeforeLast('/')
            when {
                sub.isEmpty() -> File("/")
                sub == "~" -> homeDir
                sub.startsWith("~/") -> File(homeDir, sub.removePrefix("~/"))
                sub.startsWith("/") -> File(sub)
                else -> File(session.workingDir, sub)
            }
        } else {
            File(session.workingDir)
        }
        val namePrefix = if (token.contains('/')) token.substringAfterLast('/') else token
        val pathPrefix = if (token.contains('/')) token.substringBeforeLast('/') + "/" else ""

        val fileHits = dir.listFiles()
            ?.filter { it.name.startsWith(namePrefix) }
            ?.sortedBy { it.name }
            .orEmpty()
        if (fileHits.size == 1) {
            val hit = fileHits[0]
            val suffix = if (hit.isDirectory) "/" else ""
            return CompletionResult(prefix + pathPrefix + hit.name + suffix, listOf(hit.name + suffix))
        }
        if (fileHits.size > 1) {
            val names = fileHits.map { it.name + if (it.isDirectory) "/" else "" }
            val lcp = longestCommonPrefix(names)
            val updated = if (lcp.length > namePrefix.length) prefix + pathPrefix + lcp else null
            appendLine(sessionId, names.take(24).joinToString("  "), LineKind.SYSTEM)
            return CompletionResult(updated, names)
        }

        if (!input.contains(' ')) {
            val builtins = (listOf(
                "alias", "cat", "cd", "clear", "cp", "curl", "date", "df", "dns", "echo",
                "edit", "env", "exit", "export", "find", "grep", "help", "history", "http-server",
                "id", "jermux", "ls", "mkdir", "mv", "nano", "ping", "pkg", "ps", "pwd",
                "rm", "sh", "source", "ssh", "ssh-keygen", "tar", "touch", "unalias", "uname", "unset", "unzip", "wget", "whoami", "zip"
            ) + aliases.keys).distinct().sorted()
            val matches = builtins.filter { it.startsWith(token) }
            if (matches.size == 1) return CompletionResult("${matches[0]} ", matches)
            if (matches.size > 1) {
                val lcp = longestCommonPrefix(matches)
                val updated = if (lcp.length > token.length) lcp else null
                appendLine(sessionId, matches.take(24).joinToString("  "), LineKind.SYSTEM)
                return CompletionResult(updated, matches)
            }
        }
        return CompletionResult(null, emptyList())
    }

    private fun longestCommonPrefix(items: List<String>): String {
        if (items.isEmpty()) return ""
        var prefix = items[0]
        for (i in 1 until items.size) {
            val cur = items[i]
            var j = 0
            while (j < prefix.length && j < cur.length && prefix[j] == cur[j]) j++
            prefix = prefix.substring(0, j)
            if (prefix.isEmpty()) break
        }
        return prefix
    }

    private fun recordHistory(cmd: String) {
        val updated = (listOf(cmd) + _history.value.filterNot { it == cmd }).take(200)
        _history.value = updated
        prefs.saveHistory(updated)
    }

    private fun flushPartial(sessionId: String, kind: LineKind) {
        val s = _sessions.value.firstOrNull { it.id == sessionId } ?: return
        if (s.partialOutput.isNotEmpty()) appendLine(sessionId, s.partialOutput, kind)
    }

    private fun appendLine(sessionId: String, text: String, kind: LineKind) {
        val line = TerminalLine(lineId.getAndIncrement(), text, kind)
        updateSession(sessionId) { s ->
            val next = s.lines + line
            s.copy(
                lines = if (next.size > maxScrollback) next.takeLast(maxScrollback) else next,
                partialOutput = if (kind == LineKind.STDOUT) "" else s.partialOutput
            )
        }
    }

    private fun updateSession(sessionId: String, transform: (TerminalSession) -> TerminalSession) {
        _sessions.value = _sessions.value.map { if (it.id == sessionId) transform(it) else it }
    }

    fun shutdown() {
        netTools.stopServer()
        activePtys.values.forEach { runCatching { it.close() } }
        activePtys.clear()
        activeProcesses.values.forEach { runCatching { it.destroyForcibly() } }
        activeProcesses.clear()
        processManager.killAll()
    }
}
