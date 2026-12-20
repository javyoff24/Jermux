package com.example.core.terminal

import android.os.ParcelFileDescriptor
import com.example.core.process.NativeBridge
import java.io.Closeable
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Wraps a real Linux pseudo-terminal (PTY) created by the Rust JNI core (`libjermux_core.so`).
 * Used automatically when `NativeBridge.isNativeLoaded` is true (e.g., CI/NDK builds).
 */
class NativePtySession private constructor(
    private val masterFd: Int,
    private val pfd: ParcelFileDescriptor
) : Closeable {

    val inputStream: InputStream = FileInputStream(pfd.fileDescriptor)
    val outputStream: OutputStream = FileOutputStream(pfd.fileDescriptor)

    fun resize(rows: Int, cols: Int): Boolean {
        if (!NativeBridge.isNativeLoaded || masterFd < 0) return false
        return runCatching {
            NativeBridge.nativeResizePty(masterFd, rows.coerceAtLeast(1), cols.coerceAtLeast(1))
        }.getOrDefault(false)
    }

    override fun close() {
        runCatching { pfd.close() }
    }

    companion object {
        fun open(shellPath: String, workingDir: String, rows: Int = 24, cols: Int = 80): NativePtySession? {
            if (!NativeBridge.isNativeLoaded) return null
            val fd = runCatching {
                NativeBridge.nativeCreatePty(shellPath, workingDir, rows, cols)
            }.getOrDefault(-1)
            if (fd < 0) return null
            val pfd = runCatching { ParcelFileDescriptor.adoptFd(fd) }.getOrNull() ?: run {
                runCatching { NativeBridge.nativeClosePty(fd) }
                return null
            }
            return NativePtySession(fd, pfd)
        }
    }
}
