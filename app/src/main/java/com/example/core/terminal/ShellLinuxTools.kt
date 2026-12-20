package com.example.core.terminal

import android.os.Build
import android.os.StatFs
import com.example.core.process.NativeBridge
import com.example.core.security.SafePath
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Shell-only Linux distribution & package manager utilities (`jermux doctor`, `jermux distro`, `pkg`).
 * Zero extra UI tabs; everything runs natively inside the terminal.
 */
class ShellLinuxTools(
    private val homeDir: File,
    private val prefixDir: File,
    private val tmpDir: File,
    private val distrosDir: File,
    private val nativeLibDir: File?,
    private val httpClient: OkHttpClient
) {
    private val pkgManager = ShellPkgManager(prefixDir, httpClient)
    private val userProotBin = File(prefixDir, "bin/proot")

    /**
     * Prefers `nativeLibraryDir/libproot.so` (W^X-safe executable location on Android 10+ / targetSdk 37),
     * falling back to `usr/bin/proot` when manually installed via `jermux proot install`.
     */
    private fun resolveProotBin(): File? {
        val jniProot = nativeLibDir?.let { File(it, "libproot.so") }
        if (jniProot != null && jniProot.canExecute()) return jniProot
        if (userProotBin.canExecute()) return userProotBin
        return null
    }

    private val arch: String
        get() = when {
            Build.SUPPORTED_ABIS.any { it == "arm64-v8a" } -> "aarch64"
            Build.SUPPORTED_ABIS.any { it == "x86_64" } -> "x86_64"
            else -> Build.SUPPORTED_ABIS.firstOrNull() ?: "aarch64"
        }

    private data class DistroSpec(
        val id: String,
        val name: String,
        val version: String,
        val pkgMgr: String,
        val aarch64Url: String,
        val x8664Url: String
    )

    private val distros = listOf(
        DistroSpec(
            id = "alpine",
            name = "Alpine Linux",
            version = "3.20.3",
            pkgMgr = "apk",
            aarch64Url = "https://dl-cdn.alpinelinux.org/alpine/v3.20/releases/aarch64/alpine-minirootfs-3.20.3-aarch64.tar.gz",
            x8664Url = "https://dl-cdn.alpinelinux.org/alpine/v3.20/releases/x86_64/alpine-minirootfs-3.20.3-x86_64.tar.gz"
        ),
        DistroSpec(
            id = "ubuntu",
            name = "Ubuntu Base",
            version = "24.04.3",
            pkgMgr = "apt",
            // Ubuntu's 24.04.1 release directory now publishes the refreshed 24.04.3 base archives.
            // Keep the release directory and archive version aligned with the official index.
            aarch64Url = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04.1/release/ubuntu-base-24.04.3-base-arm64.tar.gz",
            x8664Url = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04.1/release/ubuntu-base-24.04.3-base-amd64.tar.gz"
        )
    )

    fun runJermux(
        args: List<String>,
        cwd: File,
        onEnterDir: (File) -> Unit,
        onExecExternal: (List<String>, File, Map<String, String>) -> Unit,
        onProgress: (Float?, String) -> Unit,
        onRequestStoragePicker: () -> Unit,
        storageTools: ShellStorageTools,
        emit: (String, LineKind) -> Unit
    ) {
        when (args.firstOrNull()) {
            "--version", "-v", "version" -> {
                emit("Jermux 1.0.0 — Apache-2.0", LineKind.STDOUT)
                emit("Backend: ${NativeBridge.backendLabel}", LineKind.STDOUT)
                emit("Rust PTY: ${NativeBridge.nativeVersion}", LineKind.STDOUT)
            }
            "doctor" -> {
                val stat = StatFs(homeDir.absolutePath)
                val freeMb = stat.availableBytes / (1024 * 1024)
                val shOk = File("/system/bin/sh").canExecute()
                emit("\u001B[1;36mJermux Doctor\u001B[0m", LineKind.STDOUT)
                emit("[${if (shOk) "\u001B[32mOK\u001B[0m" else "\u001B[31mFAIL\u001B[0m"}] shell: /system/bin/sh", LineKind.STDOUT)
                emit("[\u001B[32mOK\u001B[0m] arch: $arch (${Build.SUPPORTED_ABIS.joinToString(", ")})", LineKind.STDOUT)
                emit("[\u001B[32mOK\u001B[0m] free storage: $freeMb MB", LineKind.STDOUT)
                emit("[${if (NativeBridge.isNativeLoaded) "\u001B[32mOK\u001B[0m" else "\u001B[33mINFO\u001B[0m"}] rust PTY: ${NativeBridge.backendLabel}", LineKind.STDOUT)
                val proot = resolveProotBin()
                val prootNote = when {
                    proot != null && proot.name == "libproot.so" -> "${proot.absolutePath} (jniLibs, W^X-safe)"
                    proot != null -> "${proot.absolutePath} (user path — Android 10+ W^X may restrict exec)"
                    else -> "not bundled (add libproot.so to jniLibs or run: jermux proot install <https-url>)"
                }
                emit("[${if (proot != null) "\u001B[32mOK\u001B[0m" else "\u001B[33mINFO\u001B[0m"}] proot: $prootNote", LineKind.STDOUT)
                val keyCount = pkgManager.apkKeysDir.listFiles()?.count { it.isFile && it.name.endsWith(".pub") } ?: 0
                emit("[${if (keyCount > 0) "\u001B[32mOK\u001B[0m" else "\u001B[33mINFO\u001B[0m"}] apk keys: $keyCount pinned (use: jermux apk-keys add <url>)", LineKind.STDOUT)
                val storageOk = storageTools.getLinkedUri() != null
                emit("[${if (storageOk) "\u001B[32mOK\u001B[0m" else "\u001B[33mINFO\u001B[0m"}] storage: ${if (storageOk) "SAF linked" else "not linked (run: jermux setup-storage)"}", LineKind.STDOUT)
                emit("[\u001B[32mOK\u001B[0m] home: ${homeDir.absolutePath}", LineKind.STDOUT)
            }
            "setup-storage" -> {
                emit("Opening Android folder picker (zero-permission SAF)...", LineKind.SYSTEM)
                onRequestStoragePicker()
            }
            "storage" -> when (args.getOrNull(1) ?: "list") {
                "list", "ls" -> storageTools.listShared(emit)
                "import", "cp" -> {
                    val file = args.getOrNull(2) ?: run {
                        emit("Usage: jermux storage import <filename>", LineKind.STDERR); return
                    }
                    storageTools.importFile(file, cwd, emit)
                }
                else -> emit("Usage: jermux storage <list | import <filename>>", LineKind.STDERR)
            }
            "apk-keys" -> manageApkKeys(args.drop(1), emit)
            "proot" -> runProot(args.drop(1), onProgress, emit)
            "distro" -> runDistro(args.drop(1), onEnterDir, onExecExternal, onProgress, emit)
            else -> {
                emit("Usage: jermux <doctor | setup-storage | storage | apk-keys | proot | distro | --version>", LineKind.STDOUT)
            }
        }
    }

    private fun manageApkKeys(args: List<String>, emit: (String, LineKind) -> Unit) {
        when (args.firstOrNull() ?: "list") {
            "list" -> {
                val keys = pkgManager.apkKeysDir.listFiles()?.filter { it.isFile }.orEmpty().sortedBy { it.name }
                if (keys.isEmpty()) {
                    emit("No pinned Alpine RSA public keys yet.", LineKind.SYSTEM)
                    emit("Run 'jermux apk-keys sync' to fetch official Alpine v3.20 keys over HTTPS.", LineKind.STDOUT)
                } else {
                    emit("\u001B[1;36mPinned APK RSA Keys\u001B[0m", LineKind.STDOUT)
                    keys.forEach { emit("  ${it.name} (${it.length()} B)", LineKind.STDOUT) }
                }
            }
            "sync" -> pkgManager.syncOfficialAlpineKeys(emit)
            "add" -> {
                val url = args.getOrNull(1) ?: run {
                    emit("Usage: jermux apk-keys add <https://.../key.rsa.pub>", LineKind.STDERR); return
                }
                if (!url.startsWith("https://")) {
                    emit("Only HTTPS URLs are allowed for public keys.", LineKind.STDERR); return
                }
                val fileName = url.substringAfterLast('/').substringBefore('?').ifBlank { "alpine.rsa.pub" }
                val dest = File(pkgManager.apkKeysDir, fileName)
                val req = Request.Builder().url(url).build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        emit("Failed to fetch key: HTTP ${resp.code}", LineKind.STDERR); return
                    }
                    val pem = resp.body?.string().orEmpty()
                    if (!pem.contains("BEGIN PUBLIC KEY")) {
                        emit("Invalid PEM public key (expected BEGIN PUBLIC KEY).", LineKind.STDERR); return
                    }
                    dest.writeText(pem, Charsets.UTF_8)
                    emit("\u001B[32mPinned RSA key: ${dest.name}\u001B[0m", LineKind.STDOUT)
                }
            }
            "remove", "rm" -> {
                val name = args.getOrNull(1) ?: run {
                    emit("Usage: jermux apk-keys remove <name>", LineKind.STDERR); return
                }
                val f = File(pkgManager.apkKeysDir, name.substringAfterLast('/'))
                if (f.exists() && f.delete()) emit("Removed key ${f.name}.", LineKind.STDOUT)
                else emit("Key '$name' not found.", LineKind.STDERR)
            }
            else -> emit("Usage: jermux apk-keys <list|sync|add|remove>", LineKind.STDERR)
        }
    }

    private fun runProot(args: List<String>, onProgress: (Float?, String) -> Unit, emit: (String, LineKind) -> Unit) {
        when (args.firstOrNull() ?: "status") {
            "status" -> {
                val active = resolveProotBin()
                when {
                    active != null && active.name == "libproot.so" -> {
                        emit("\u001B[32mOK\u001B[0m PRoot bundled (W^X-safe): ${active.absolutePath} ($arch)", LineKind.STDOUT)
                    }
                    active != null -> {
                        emit("\u001B[32mOK\u001B[0m PRoot installed: ${active.absolutePath} (${active.length() / 1024} KB, $arch)", LineKind.STDOUT)
                        if (Build.VERSION.SDK_INT >= 29) {
                            emit("Note: Android 10+ may block exec from app data (W^X). Bundling libproot.so in jniLibs is preferred.", LineKind.SYSTEM)
                        }
                    }
                    userProotBin.exists() -> {
                        userProotBin.setExecutable(true, false)
                        emit("PRoot found and marked executable: ${userProotBin.absolutePath}", LineKind.STDOUT)
                    }
                    else -> {
                        emit("PRoot is not installed ($arch).", LineKind.SYSTEM)
                        emit("Install: jermux proot install <https://.../proot> [sha256]", LineKind.STDOUT)
                    }
                }
            }
            "install" -> {
                val url = args.getOrNull(1) ?: run {
                    emit("Usage: jermux proot install <https-url> [sha256]", LineKind.STDERR); return
                }
                if (!url.startsWith("https://") && !url.startsWith("http://127.0.0.1")) {
                    emit("Only HTTPS URLs (or http://127.0.0.1 for local testing) are allowed.", LineKind.STDERR); return
                }
                val expectedSha = args.getOrNull(2)?.takeIf { it.length == 64 }
                userProotBin.parentFile?.mkdirs()
                val downloadFile = File(tmpDir, "proot_dl_${System.currentTimeMillis()}")
                emit("Downloading PRoot ($arch) from $url...", LineKind.SYSTEM)
                val req = Request.Builder().url(url).header("User-Agent", "Jermux/1.0 ($arch)").build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        emit("Download failed: HTTP ${resp.code}", LineKind.STDERR); return
                    }
                    val body = resp.body ?: error("Empty response body")
                    downloadFile.outputStream().buffered().use { out ->
                        body.byteStream().copyTo(out)
                    }
                }
                val actualSha = SafePath.sha256(downloadFile)
                emit("Downloaded ${downloadFile.length() / 1024} KB  SHA-256: ${actualSha.take(16)}…", LineKind.STDOUT)
                if (expectedSha != null && !actualSha.equals(expectedSha, ignoreCase = true)) {
                    downloadFile.delete()
                    emit("ERROR: SHA-256 mismatch! Aborting PRoot install.", LineKind.STDERR)
                    return
                }
                val cleanUrl = url.substringBefore('?').lowercase()
                val extractDir = File(tmpDir, "proot_ext_${System.currentTimeMillis()}")
                try {
                    when {
                        cleanUrl.endsWith(".zip") -> {
                            ShellArchiveTools.extractZip(downloadFile, extractDir)
                            val found = extractDir.walkTopDown().firstOrNull { it.isFile && it.name == "proot" }
                                ?: error("No 'proot' binary found in archive")
                            found.copyTo(userProotBin, overwrite = true)
                        }
                        cleanUrl.endsWith(".tar.gz") || cleanUrl.endsWith(".tgz") -> {
                            ShellArchiveTools.extractTar(downloadFile, extractDir, gzip = true)
                            val found = extractDir.walkTopDown().firstOrNull { it.isFile && it.name == "proot" }
                                ?: error("No 'proot' binary found in archive")
                            found.copyTo(userProotBin, overwrite = true)
                        }
                        else -> downloadFile.copyTo(userProotBin, overwrite = true)
                    }
                    userProotBin.setExecutable(true, false)
                    emit("\u001B[32mPRoot installed at ${userProotBin.absolutePath}\u001B[0m", LineKind.STDOUT)
                } finally {
                    downloadFile.delete()
                    extractDir.deleteRecursively()
                }
            }
            "remove", "uninstall" -> {
                if (userProotBin.exists() && userProotBin.delete()) {
                    emit("Removed ${userProotBin.absolutePath}.", LineKind.STDOUT)
                } else {
                    emit("PRoot binary not installed in usr/bin/proot.", LineKind.STDERR)
                }
            }
            else -> emit("Usage: jermux proot <status|install|remove>", LineKind.STDERR)
        }
    }

    private fun runDistro(
        args: List<String>,
        onEnterDir: (File) -> Unit,
        onExecExternal: (List<String>, File, Map<String, String>) -> Unit,
        onProgress: (Float?, String) -> Unit,
        emit: (String, LineKind) -> Unit
    ) {
        when (args.firstOrNull() ?: "list") {
            "list" -> {
                emit("\u001B[1;36mLinux Distributions ($arch)\u001B[0m", LineKind.STDOUT)
                distros.forEach { d ->
                    val rootfs = File(distrosDir, "${d.id}/rootfs")
                    val status = if (rootfs.exists()) "\u001B[32minstalled\u001B[0m" else "\u001B[90mavailable\u001B[0m"
                    emit("  ${d.id.padEnd(8)} ${d.name} ${d.version} [${d.pkgMgr}]  $status", LineKind.STDOUT)
                }
                emit("Note: PRoot uses user-space syscall translation (not a full VM).", LineKind.SYSTEM)
            }
            "install" -> {
                val id = args.getOrNull(1)?.lowercase() ?: run {
                    emit("Usage: jermux distro install <alpine|ubuntu>", LineKind.STDERR); return
                }
                val spec = distros.firstOrNull { it.id == id } ?: run {
                    emit("Unknown distro '$id'. Supported: alpine, ubuntu", LineKind.STDERR); return
                }
                val url = if (arch == "x86_64") spec.x8664Url else spec.aarch64Url
                val baseDir = File(distrosDir, spec.id).apply { mkdirs() }
                val tarball = File(baseDir, "${spec.id}.tar.gz")
                val rootfs = File(baseDir, "rootfs")

                emit("Downloading ${spec.name} ${spec.version} ($arch)...", LineKind.SYSTEM)
                val dl = ResumableDownloader.download(
                    httpClient = httpClient,
                    url = url,
                    destFile = tarball,
                    userAgent = "Jermux/1.0 ($arch)",
                    onProgress = onProgress,
                    labelPrefix = spec.name
                )
                val resumeMsg = if (dl.resumedFrom > 0L) " (resumed from ${dl.resumedFrom / 1024} KB)" else ""
                emit("Downloaded ${dl.bytesTotal / (1024 * 1024)} MB (${dl.bytesTotal / 1024} KB)$resumeMsg.", LineKind.STDOUT)

                val sha = SafePath.sha256(tarball)
                emit("SHA-256: $sha", LineKind.STDOUT)
                val sidecarCheck = runCatching {
                    httpClient.newCall(Request.Builder().url("$url.sha256").build()).execute().use { r ->
                        if (!r.isSuccessful) return@use null
                        val expected = r.body?.string().orEmpty().trim().split(Regex("\\s+")).firstOrNull().orEmpty()
                        if (expected.length == 64) expected.equals(sha, ignoreCase = true) else null
                    }
                }.getOrNull()
                when (sidecarCheck) {
                    true -> emit("\u001B[32mChecksum verified against official .sha256 sidecar.\u001B[0m", LineKind.STDOUT)
                    false -> {
                        tarball.delete()
                        emit("ERROR: SHA-256 checksum mismatch! Aborting install.", LineKind.STDERR)
                        return
                    }
                    null -> emit("Note: No official .sha256 sidecar published at $url.sha256", LineKind.SYSTEM)
                }

                emit("Extracting safely into ${rootfs.name}/...", LineKind.SYSTEM)
                rootfs.deleteRecursively()
                val stats = ShellArchiveTools.extractTar(tarball, rootfs, gzip = true)
                tarball.delete()

                val resolv = File(rootfs, "etc/resolv.conf")
                resolv.parentFile?.mkdirs()
                resolv.writeText("nameserver 1.1.1.1\nnameserver 8.8.8.8\n")

                emit("\u001B[32mInstalled ${spec.name}: ${stats.files} files (${stats.bytes / (1024 * 1024)} MB, ${stats.skipped} unsafe/links skipped).\u001B[0m", LineKind.STDOUT)
                if (resolveProotBin() == null) {
                    emit("Install PRoot ('jermux proot install <https-url>') or bundle libproot.so in jniLibs to launch rootfs shell.", LineKind.SYSTEM)
                }
            }
            "launch" -> {
                val id = args.getOrNull(1)?.lowercase() ?: run {
                    emit("Usage: jermux distro launch <alpine|ubuntu> [cmd...]", LineKind.STDERR); return
                }
                val rootfs = File(distrosDir, "$id/rootfs")
                if (!rootfs.exists()) {
                    emit("Distro '$id' is not installed. Run: jermux distro install $id", LineKind.STDERR)
                    return
                }
                val extraCmd = args.drop(2)
                val proot = resolveProotBin()
                if (proot != null) {
                    val cmdList = mutableListOf(
                        proot.absolutePath,
                        "--link2symlink",
                        "-0",
                        "-r", rootfs.absolutePath,
                        "-b", "/dev",
                        "-b", "/proc",
                        "-b", "/sys",
                        "-b", "${homeDir.absolutePath}:/root/jermux-home",
                        "-w", "/root",
                        "/usr/bin/env", "-i",
                        "HOME=/root",
                        "TERM=xterm-256color",
                        "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
                    )
                    if (extraCmd.isEmpty()) {
                        cmdList.add("/bin/sh")
                    } else {
                        cmdList.addAll(extraCmd)
                    }
                    val prootEnv = buildMap {
                        put("PROOT_TMP_DIR", tmpDir.absolutePath)
                        nativeLibDir?.let { libDir ->
                            val loader = File(libDir, "libproot-loader.so")
                            val loader32 = File(libDir, "libproot-loader32.so")
                            if (loader.isFile) put("PROOT_LOADER", loader.absolutePath)
                            if (loader32.isFile) put("PROOT_LOADER_32", loader32.absolutePath)
                        }
                    }
                    emit("Launching $id via PRoot (${proot.name})...", LineKind.SYSTEM)
                    onExecExternal(cmdList, rootfs, prootEnv)
                } else {
                    onEnterDir(rootfs)
                    emit("PRoot binary not installed yet; switched directory to rootfs for inspection.", LineKind.SYSTEM)
                    emit("Run 'jermux proot install <https-url>' or bundle libproot.so in jniLibs.", LineKind.SYSTEM)
                }
            }
            "remove" -> {
                val id = args.getOrNull(1)?.lowercase() ?: run {
                    emit("Usage: jermux distro remove <alpine|ubuntu>", LineKind.STDERR); return
                }
                val dir = File(distrosDir, id)
                if (dir.exists() && SafePath.isInside(distrosDir, dir)) {
                    dir.deleteRecursively()
                    emit("Removed '$id' rootfs.", LineKind.STDOUT)
                } else {
                    emit("Distro '$id' not installed.", LineKind.STDERR)
                }
            }
            else -> emit("Usage: jermux distro <list|install|launch|remove>", LineKind.STDERR)
        }
    }

    fun runPkg(
        args: List<String>,
        onProgress: (Float?, String) -> Unit,
        emit: (String, LineKind) -> Unit
    ) {
        pkgManager.run(args, onProgress, emit)
    }
}
