package com.example.core.process

/**
 * JNI bridge to the Rust native core (`libjermux_core.so`, located in `rust/src/ffi/`).
 *
 * Honestly reports whether the native shared library was compiled and bundled with this APK.
 * When running in environments without the NDK/Rust `.so` artifact, Jermux cleanly runs on
 * the real `/system/bin/sh` ProcessBuilder execution backend instead of simulating JNI calls.
 */
object NativeBridge {

    val isNativeLoaded: Boolean by lazy {
        try {
            System.loadLibrary("jermux_core")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    val backendLabel: String
        get() = if (isNativeLoaded) "Rust PTY (JNI)" else "ProcessBuilder (/system/bin/sh)"

    val nativeVersion: String
        get() = if (isNativeLoaded) {
            runCatching { nativeGetVersion() }.getOrElse { "unavailable" }
        } else {
            "not bundled (build via CI/NDK)"
        }

    // External Rust JNI functions implemented in rust/src/ffi/mod.rs
    external fun nativeGetVersion(): String
    external fun nativeCreatePty(shellPath: String, workingDir: String, rows: Int, cols: Int): Int
    external fun nativeResizePty(masterFd: Int, rows: Int, cols: Int): Boolean
    external fun nativeClosePty(masterFd: Int): Boolean
    external fun nativeSendSignal(pid: Int, signal: Int): Boolean
    external fun nativeVerifySha256(filePath: String, expectedHex: String): Boolean
}
