package com.example.core.process

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

data class ManagedProcess(
    val id: String,
    val sessionId: String,
    val command: String,
    val pid: Int?,
    val startedAt: Long,
    val workingDir: String
)

class ProcessManager {
    private val activeHandles = ConcurrentHashMap<String, Process>()
    private val _processes = MutableStateFlow<List<ManagedProcess>>(emptyList())
    val processes: StateFlow<List<ManagedProcess>> = _processes.asStateFlow()

    fun register(id: String, sessionId: String, command: String, workingDir: String, process: Process): ManagedProcess {
        val pid = extractPid(process)
        val info = ManagedProcess(
            id = id,
            sessionId = sessionId,
            command = command,
            pid = pid,
            startedAt = System.currentTimeMillis(),
            workingDir = workingDir
        )
        activeHandles[id] = process
        _processes.value = _processes.value + info
        return info
    }

    fun unregister(id: String) {
        activeHandles.remove(id)
        _processes.value = _processes.value.filterNot { it.id == id }
    }

    fun kill(id: String): Boolean {
        val proc = activeHandles.remove(id) ?: return false
        return runCatching {
            val pid = extractPid(proc)
            if (NativeBridge.isNativeLoaded && pid != null) {
                NativeBridge.nativeSendSignal(pid, 2) // SIGINT
            }
            proc.destroy()
            if (proc.isAlive) proc.destroyForcibly()
            _processes.value = _processes.value.filterNot { it.id == id }
            true
        }.getOrDefault(false)
    }

    fun killForSession(sessionId: String) {
        _processes.value.filter { it.sessionId == sessionId }.forEach { kill(it.id) }
    }

    fun killAll() {
        activeHandles.keys().toList().forEach { kill(it) }
    }

    private fun extractPid(process: Process): Int? {
        return runCatching {
            // Android's UNIXProcess exposes `pid` field via reflection on most API levels
            val field = process.javaClass.getDeclaredField("pid")
            field.isAccessible = true
            field.getInt(process)
        }.getOrNull()
    }
}
