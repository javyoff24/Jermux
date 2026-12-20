package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.example.core.process.ProcessManager
import com.example.core.terminal.EditorRequest
import com.example.core.terminal.TerminalEngine
import com.example.core.terminal.TerminalPrefs
import com.example.core.terminal.TerminalSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class TerminalViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = TerminalPrefs(application)
    private val processManager = ProcessManager()
    private val engine = TerminalEngine(
        appContext = application.applicationContext,
        homeDir = File(application.filesDir, "home"),
        prefixDir = File(application.filesDir, "usr"),
        tmpDir = File(application.filesDir, "usr/tmp"),
        distrosDir = File(application.filesDir, "distros"),
        nativeLibDir = application.applicationInfo?.nativeLibraryDir?.let { File(it) },
        processManager = processManager,
        prefs = prefs
    )

    val sessions: StateFlow<List<TerminalSession>> = engine.sessions
    val activeSessionId: StateFlow<String> = engine.activeSessionId
    val history: StateFlow<List<String>> = engine.history
    val editorRequest: StateFlow<EditorRequest?> = engine.editorRequest
    val storagePickerRequest: StateFlow<Boolean> = engine.storagePickerRequest

    private val _themeId = MutableStateFlow(prefs.themeId)
    val themeId: StateFlow<String> = _themeId.asStateFlow()

    private val _fontSizeSp = MutableStateFlow(prefs.fontSizeSp)
    val fontSizeSp: StateFlow<Float> = _fontSizeSp.asStateFlow()

    init {
        engine.ensureSession()
    }

    fun newSession() = engine.createSession()
    fun renameSession(id: String, title: String) = engine.renameSession(id, title)
    fun selectSession(id: String) = engine.selectSession(id)
    fun closeSession(id: String) = engine.closeSession(id)
    fun clearSession(id: String) = engine.clearSession(id)
    fun clearHistory() = engine.clearHistory()
    fun interrupt(id: String) = engine.sendInterrupt(id)
    fun submit(id: String, input: String) = engine.submit(id, input)
    fun sendRawBytes(id: String, bytes: ByteArray) = engine.sendRawBytes(id, bytes)
    fun resizeTerminal(id: String, rows: Int, cols: Int) = engine.resizeTerminal(id, rows, cols)
    fun complete(id: String, input: String): String? = engine.complete(id, input)
    fun completeDetailed(id: String, input: String) = engine.completeDetailed(id, input)
    fun saveEditor(file: File, content: String) = engine.saveEditorFile(file, content)
    fun closeEditor() = engine.closeEditor()
    fun onStorageFolderSelected(uri: android.net.Uri?) = engine.onStorageFolderSelected(uri)

    fun setTheme(id: String) {
        _themeId.value = id
        prefs.themeId = id
    }

    fun adjustFontSize(delta: Float) {
        setFontSize(_fontSizeSp.value + delta)
    }

    fun setFontSize(sizeSp: Float) {
        val next = sizeSp.coerceIn(10f, 22f)
        _fontSizeSp.value = next
        prefs.fontSizeSp = next
    }

    override fun onCleared() {
        engine.shutdown()
        super.onCleared()
    }
}
