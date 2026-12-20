package com.example.core.terminal

import android.os.Build
import com.example.core.security.SafePath
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PkgRepo(
    val name: String,
    val url: String,
    val type: String // "alpine" | "json"
)

data class PkgMeta(
    val name: String,
    val version: String,
    val description: String,
    val sizeBytes: Long,
    val deps: List<String>,
    val provides: List<String> = emptyList(),
    val repoName: String,
    val downloadUrl: String,
    val sha256: String?,
    val isAlpine: Boolean
)

data class InstalledPkg(
    val name: String,
    val version: String,
    val repoName: String,
    val installDir: String,
    val linkedBins: List<String>,
    val sha256: String,
    val sizeBytes: Long,
    val isAlpine: Boolean,
    val autoInstalled: Boolean = false,
    val deps: List<String> = emptyList()
)

/**
 * Real shell-based package manager (`pkg`) for Jermux.
 *
 * - Syncs real official Alpine Linux `main` & `community` APKINDEX.tar.gz repositories
 *   for the device architecture (`aarch64` / `x86_64`), plus custom HTTPS JSON repos.
 * - Supports `pkg update`, `pkg upgrade`, `pkg search`, `pkg info`, `pkg install [--no-deps]`,
 *   `pkg uninstall`, `pkg autoremove`, `pkg list`, `pkg clean`, and `pkg repo <list|add|remove>`.
 * - Resolves dependencies via BFS using package names and Alpine `p:` provides.
 * - Never fakes downloads or installations; verifies SHA-256 when provided and protects
 *   extraction against path traversal.
 */
class ShellPkgManager(
    private val prefixDir: File,
    private val httpClient: OkHttpClient
) {
    private val etcDir = File(prefixDir, "etc").apply { mkdirs() }
    val apkKeysDir = File(etcDir, "apk/keys").apply { mkdirs() }
    private val cacheDir = File(prefixDir, "var/cache/pkg").apply { mkdirs() }
    private val dbDir = File(prefixDir, "var/lib/pkg").apply { mkdirs() }
    private val packagesDir = File(prefixDir, "packages").apply { mkdirs() }
    private val binDir = File(prefixDir, "bin").apply { mkdirs() }

    private val reposFile = File(etcDir, "repos.json")
    private val installedFile = File(dbDir, "installed.json")
    private val indexCache = mutableMapOf<String, PkgMeta>()
    private val providesMap = mutableMapOf<String, String>()

    val arch: String
        get() = when {
            Build.SUPPORTED_ABIS.any { it == "arm64-v8a" } -> "aarch64"
            Build.SUPPORTED_ABIS.any { it == "x86_64" } -> "x86_64"
            else -> Build.SUPPORTED_ABIS.firstOrNull() ?: "aarch64"
        }

    init {
        ensureDefaultRepos()
        loadCachedIndices()
    }

    fun run(
        args: List<String>,
        onProgress: (Float?, String) -> Unit = { _, _ -> },
        emit: (String, LineKind) -> Unit
    ) {
        when (args.firstOrNull() ?: "help") {
            "help", "--help", "-h" -> {
                emit("\u001B[1;32mJermux Package Manager (pkg)\u001B[0m", LineKind.STDOUT)
                emit("  pkg update                     Sync Alpine & custom HTTPS repos", LineKind.STDOUT)
                emit("  pkg upgrade                    Upgrade outdated installed packages", LineKind.STDOUT)
                emit("  pkg search <query>             Search packages (python3, nodejs, npm, git…)", LineKind.STDOUT)
                emit("  pkg info <name>                Show version, size, deps & source URL", LineKind.STDOUT)
                emit("  pkg install [--no-deps] <name> Download, resolve deps & extract package", LineKind.STDOUT)
                emit("  pkg uninstall <name>           Remove installed package files", LineKind.STDOUT)
                emit("  pkg autoremove                 Remove unused auto-installed dependencies", LineKind.STDOUT)
                emit("  pkg list                       List installed packages & system binaries", LineKind.STDOUT)
                emit("  pkg clean                      Clear downloaded package cache", LineKind.STDOUT)
                emit("  pkg repo list|add|remove       Manage HTTPS repositories", LineKind.STDOUT)
            }
            "update" -> update(emit)
            "upgrade" -> upgrade(onProgress, emit)
            "search" -> search(args.drop(1).joinToString(" "), emit)
            "info" -> info(args.getOrNull(1), emit)
            "install" -> {
                val noDeps = args.contains("--no-deps")
                val target = args.drop(1).firstOrNull { !it.startsWith("-") }
                install(target, resolveDeps = !noDeps, autoInstalled = false, onProgress = onProgress, emit = emit)
            }
            "uninstall", "remove" -> uninstall(args.getOrNull(1), emit)
            "autoremove" -> autoremove(emit)
            "list", "installed" -> list(emit)
            "clean" -> clean(emit)
            "repo" -> manageRepos(args.drop(1), emit)
            else -> emit("Unknown pkg command '${args[0]}'. Run: pkg help", LineKind.STDERR)
        }
    }

    private fun ensureDefaultRepos() {
        if (reposFile.exists()) return
        val defaults = listOf(
            PkgRepo("alpine-main", "https://dl-cdn.alpinelinux.org/alpine/v3.20/main", "alpine"),
            PkgRepo("alpine-community", "https://dl-cdn.alpinelinux.org/alpine/v3.20/community", "alpine")
        )
        saveRepos(defaults)
    }

    private fun loadRepos(): List<PkgRepo> {
        if (!reposFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(reposFile.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(PkgRepo(o.getString("name"), o.getString("url"), o.optString("type", "json")))
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveRepos(repos: List<PkgRepo>) {
        val arr = JSONArray()
        repos.forEach { r ->
            arr.put(JSONObject().put("name", r.name).put("url", r.url).put("type", r.type))
        }
        reposFile.writeText(arr.toString(2))
    }

    private fun loadInstalled(): List<InstalledPkg> {
        if (!installedFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(installedFile.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val bins = mutableListOf<String>()
                    val bArr = o.optJSONArray("linkedBins")
                    if (bArr != null) {
                        for (j in 0 until bArr.length()) bins.add(bArr.getString(j))
                    }
                    val depsList = mutableListOf<String>()
                    val dArr = o.optJSONArray("deps")
                    if (dArr != null) {
                        for (j in 0 until dArr.length()) depsList.add(dArr.getString(j))
                    }
                    add(
                        InstalledPkg(
                            name = o.getString("name"),
                            version = o.getString("version"),
                            repoName = o.getString("repoName"),
                            installDir = o.getString("installDir"),
                            linkedBins = bins,
                            sha256 = o.optString("sha256", ""),
                            sizeBytes = o.optLong("sizeBytes", 0L),
                            isAlpine = o.optBoolean("isAlpine", false),
                            autoInstalled = o.optBoolean("autoInstalled", false),
                            deps = depsList
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveInstalled(items: List<InstalledPkg>) {
        val arr = JSONArray()
        items.forEach { p ->
            arr.put(
                JSONObject()
                    .put("name", p.name)
                    .put("version", p.version)
                    .put("repoName", p.repoName)
                    .put("installDir", p.installDir)
                    .put("linkedBins", JSONArray(p.linkedBins))
                    .put("sha256", p.sha256)
                    .put("sizeBytes", p.sizeBytes)
                    .put("isAlpine", p.isAlpine)
                    .put("autoInstalled", p.autoInstalled)
                    .put("deps", JSONArray(p.deps))
            )
        }
        installedFile.writeText(arr.toString(2))
    }

    private fun rebuildProvidesMap() {
        providesMap.clear()
        indexCache.values.forEach { meta ->
            meta.provides.forEach { token ->
                val clean = stripDepVersion(token).lowercase()
                if (clean.isNotEmpty() && clean !in providesMap) {
                    providesMap[clean] = meta.name.lowercase()
                }
            }
        }
    }

    private fun loadCachedIndices() {
        val repos = loadRepos()
        indexCache.clear()
        for (repo in repos) {
            val safe = sanitize(repo.name)
            if (repo.type == "alpine") {
                val f = File(cacheDir, "$safe.APKINDEX.tar.gz")
                if (f.exists()) {
                    runCatching { parseApkIndexFile(f, repo).forEach { indexCache[it.name.lowercase()] = it } }
                }
            } else {
                val f = File(cacheDir, "$safe.index.json")
                if (f.exists()) {
                    runCatching { parseJsonIndex(f.readText(), repo).forEach { indexCache[it.name.lowercase()] = it } }
                }
            }
        }
        rebuildProvidesMap()
    }

    private fun update(emit: (String, LineKind) -> Unit) {
        val repos = loadRepos()
        if (repos.isEmpty()) {
            emit("No repositories configured. Run: pkg repo add <name> <https-url>", LineKind.STDERR)
            return
        }
        cacheDir.mkdirs()
        indexCache.clear()
        var totalPkgs = 0
        for (repo in repos) {
            val safe = sanitize(repo.name)
            val url = if (repo.type == "alpine") {
                "${repo.url.trimEnd('/')}/$arch/APKINDEX.tar.gz"
            } else {
                repo.url
            }
            emit("Syncing ${repo.name} ($arch)...", LineKind.SYSTEM)
            runCatching {
                val req = Request.Builder().url(url).header("User-Agent", "Jermux-pkg/1.0 ($arch)").build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val bytes = resp.body?.bytes() ?: error("Empty body")
                    val count = if (repo.type == "alpine") {
                        val dest = File(cacheDir, "$safe.APKINDEX.tar.gz")
                        dest.writeBytes(bytes)
                        val parsed = parseApkIndexFile(dest, repo)
                        parsed.forEach { indexCache[it.name.lowercase()] = it }
                        parsed.size
                    } else {
                        val text = String(bytes, Charsets.UTF_8)
                        File(cacheDir, "$safe.index.json").writeText(text)
                        val parsed = parseJsonIndex(text, repo)
                        parsed.forEach { indexCache[it.name.lowercase()] = it }
                        parsed.size
                    }
                    totalPkgs += count
                    emit("  \u001B[32mOK\u001B[0m ${repo.name}: $count packages (${bytes.size / 1024} KB)", LineKind.STDOUT)
                }
            }.onFailure { err ->
                emit("  \u001B[31mFAIL\u001B[0m ${repo.name}: ${err.message}", LineKind.STDERR)
            }
        }
        rebuildProvidesMap()
        emit("Total indexed: $totalPkgs packages ($arch).", LineKind.SYSTEM)
        val hasKeys = apkKeysDir.listFiles()?.any { it.isFile && it.name.endsWith(".pub") } == true
        if (!hasKeys && repos.any { it.type == "alpine" }) {
            syncOfficialAlpineKeys(emit)
        }
    }

    fun syncOfficialAlpineKeys(emit: (String, LineKind) -> Unit) {
        val officialKeys = listOf(
            "alpine-devel@lists.alpinelinux.org-6165ee59.rsa.pub",
            "alpine-devel@lists.alpinelinux.org-61666e3f.rsa.pub"
        )
        var synced = 0
        officialKeys.forEach { keyName ->
            val url = "https://alpinelinux.org/keys/$keyName"
            val dest = File(apkKeysDir, keyName)
            runCatching {
                val req = Request.Builder().url(url).header("User-Agent", "Jermux-pkg/1.0 ($arch)").build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val pem = resp.body?.string().orEmpty()
                    if (!pem.contains("BEGIN PUBLIC KEY")) error("invalid PEM")
                    dest.writeText(pem, Charsets.UTF_8)
                    synced++
                }
            }.onFailure { err ->
                emit("  \u001B[33mSKIP\u001B[0m key $keyName: ${err.message}", LineKind.SYSTEM)
            }
        }
        if (synced > 0) {
            emit("\u001B[32mSynced $synced official Alpine RSA key(s) into usr/etc/apk/keys/.\u001B[0m", LineKind.STDOUT)
        }
    }

    private fun upgrade(onProgress: (Float?, String) -> Unit, emit: (String, LineKind) -> Unit) {
        val installed = loadInstalled()
        if (installed.isEmpty()) {
            emit("No packages installed via pkg yet.", LineKind.SYSTEM); return
        }
        if (indexCache.isEmpty()) update(emit)
        val outdated = installed.mapNotNull { cur ->
            val latest = indexCache[cur.name.lowercase()] ?: return@mapNotNull null
            if (latest.version != cur.version) cur to latest else null
        }
        if (outdated.isEmpty()) {
            emit("\u001B[32mAll ${installed.size} installed package(s) are up to date.\u001B[0m", LineKind.STDOUT)
            return
        }
        emit("Upgrading ${outdated.size} package(s)...", LineKind.SYSTEM)
        outdated.forEach { (cur, latest) ->
            emit("  ${cur.name}: ${cur.version} -> ${latest.version}", LineKind.STDOUT)
            installSingle(latest, autoInstalled = cur.autoInstalled, onProgress = onProgress, emit = emit)
        }
    }

    private fun search(query: String, emit: (String, LineKind) -> Unit) {
        if (indexCache.isEmpty()) {
            emit("Package index is empty. Run 'pkg update' first.", LineKind.SYSTEM)
            return
        }
        val q = query.trim().lowercase()
        val hits = indexCache.values
            .filter {
                q.isEmpty() ||
                    it.name.lowercase().contains(q) ||
                    it.description.lowercase().contains(q)
            }
            .sortedWith(compareByDescending<PkgMeta> { it.name.equals(q, ignoreCase = true) }.thenBy { it.name })
            .take(30)

        if (hits.isEmpty()) {
            emit("No packages match '$query'.", LineKind.STDOUT)
            return
        }
        val installedNames = loadInstalled().map { it.name.lowercase() }.toSet()
        hits.forEach { p ->
            val tag = if (p.name.lowercase() in installedNames) " \u001B[32m[installed]\u001B[0m" else ""
            emit("\u001B[1;32m${p.name}\u001B[0m/${p.version} (${p.sizeBytes / 1024} KB) [${p.repoName}]$tag", LineKind.STDOUT)
            if (p.description.isNotBlank()) emit("  ${p.description}", LineKind.STDOUT)
        }
    }

    private fun info(name: String?, emit: (String, LineKind) -> Unit) {
        if (name.isNullOrBlank()) {
            emit("Usage: pkg info <name>", LineKind.STDERR); return
        }
        if (indexCache.isEmpty()) {
            emit("Index empty. Run 'pkg update' first.", LineKind.SYSTEM); return
        }
        val p = indexCache[name.lowercase()] ?: run {
            emit("Package '$name' not found. Try: pkg search $name", LineKind.STDERR); return
        }
        val installed = loadInstalled().firstOrNull { it.name.equals(p.name, ignoreCase = true) }
        emit("Name:         ${p.name}", LineKind.STDOUT)
        emit("Version:      ${p.version}" + when {
            installed == null -> ""
            installed.version != p.version -> " \u001B[33m(installed: ${installed.version}, upgrade available)\u001B[0m"
            else -> " \u001B[32m(installed)\u001B[0m"
        }, LineKind.STDOUT)
        emit("Repo:         ${p.repoName} (${if (p.isAlpine) "alpine/musl" else "jermux-json"})", LineKind.STDOUT)
        emit("Size:         ${p.sizeBytes / 1024} KB", LineKind.STDOUT)
        emit("Deps:         ${if (p.deps.isEmpty()) "none" else p.deps.joinToString(", ")}", LineKind.STDOUT)
        if (p.provides.isNotEmpty()) emit("Provides:     ${p.provides.take(8).joinToString(", ")}", LineKind.STDOUT)
        emit("URL:          ${p.downloadUrl}", LineKind.STDOUT)
        if (p.description.isNotBlank()) emit("Description:  ${p.description}", LineKind.STDOUT)
    }

    private fun install(
        name: String?,
        resolveDeps: Boolean,
        autoInstalled: Boolean,
        onProgress: (Float?, String) -> Unit,
        emit: (String, LineKind) -> Unit
    ) {
        if (name.isNullOrBlank()) {
            emit("Usage: pkg install [--no-deps] <name>", LineKind.STDERR); return
        }
        if (indexCache.isEmpty()) {
            emit("Index empty — syncing repositories first...", LineKind.SYSTEM)
            update(emit)
        }
        val meta = indexCache[name.lowercase()] ?: run {
            emit("Package '$name' not found in synced repos. Try: pkg search $name", LineKind.STDERR)
            return
        }

        if (resolveDeps) {
            val installedMap = loadInstalled().associateBy { it.name.lowercase() }
            val resolved = resolveDependencies(meta.name, indexCache, providesMap, maxDeps = 15)
            val missingDeps = resolved.dropLast(1).filter { it.name.lowercase() !in installedMap }
            if (missingDeps.isNotEmpty()) {
                emit("Resolved ${missingDeps.size} dependency(ies): ${missingDeps.joinToString { it.name }}", LineKind.SYSTEM)
                missingDeps.forEach { dep ->
                    installSingle(dep, autoInstalled = true, onProgress = onProgress, emit = emit)
                }
            }
        }
        installSingle(meta, autoInstalled = autoInstalled, onProgress = onProgress, emit = emit)
    }

    private fun installSingle(
        meta: PkgMeta,
        autoInstalled: Boolean,
        onProgress: (Float?, String) -> Unit,
        emit: (String, LineKind) -> Unit
    ) {
        val ext = when {
            meta.downloadUrl.endsWith(".zip") -> ".zip"
            meta.downloadUrl.endsWith(".apk") -> ".apk"
            meta.downloadUrl.endsWith(".tar") -> ".tar"
            else -> ".tar.gz"
        }
        val archiveFile = File(cacheDir, "${sanitize(meta.name)}-${sanitize(meta.version)}$ext")
        val targetDir = File(packagesDir, sanitize(meta.name))

        emit("Downloading ${meta.name} ${meta.version} (${meta.sizeBytes / 1024} KB)...", LineKind.SYSTEM)
        val dlResult = runCatching {
            ResumableDownloader.download(
                httpClient = httpClient,
                url = meta.downloadUrl,
                destFile = archiveFile,
                userAgent = "Jermux-pkg/1.0 ($arch)",
                expectedSizeHint = meta.sizeBytes,
                onProgress = onProgress,
                labelPrefix = meta.name
            )
        }.getOrElse { err ->
            emit("Download failed: ${err.message} (${meta.downloadUrl})", LineKind.STDERR)
            return
        }

        val actualSha = SafePath.sha256(archiveFile)
        val resumeNote = if (dlResult.resumedFrom > 0L) " (resumed from ${dlResult.resumedFrom / 1024} KB)" else ""
        emit("Downloaded ${dlResult.bytesTotal / 1024} KB$resumeNote  SHA-256: ${actualSha.take(16)}…", LineKind.STDOUT)

        if (!meta.sha256.isNullOrBlank() && !actualSha.equals(meta.sha256, ignoreCase = true)) {
            archiveFile.delete()
            emit("ERROR: SHA-256 checksum mismatch! Aborting install.", LineKind.STDERR)
            return
        }

        if (meta.isAlpine && ext == ".apk") {
            when (val sig = ShellApkVerifier.verify(archiveFile, apkKeysDir)) {
                is ApkVerifyResult.Verified -> emit("\u001B[32mRSA signature verified (${sig.keyName})\u001B[0m", LineKind.STDOUT)
                is ApkVerifyResult.Invalid -> {
                    archiveFile.delete()
                    emit("ERROR: ${sig.reason}. Aborting install.", LineKind.STDERR)
                    return
                }
                is ApkVerifyResult.Unverified -> if (!autoInstalled) {
                    emit("Signature unverified: ${sig.reason}", LineKind.SYSTEM)
                }
            }
        }

        emit("Extracting safely into usr/packages/${targetDir.name}/...", LineKind.SYSTEM)
        targetDir.deleteRecursively()
        targetDir.mkdirs()
        val stats = when (ext) {
            ".zip" -> ShellArchiveTools.extractZip(archiveFile, targetDir)
            ".tar" -> ShellArchiveTools.extractTar(archiveFile, targetDir, gzip = false)
            ".apk" -> extractApkArchive(archiveFile, targetDir)
            else -> ShellArchiveTools.extractTar(archiveFile, targetDir, gzip = true)
        }

        // Copy executable binaries from custom Jermux repos directly into usr/bin (on PATH!)
        val linkedBins = mutableListOf<String>()
        if (!meta.isAlpine) {
            val pkgBinDir = File(targetDir, "bin")
            val altBinDir = File(targetDir, "usr/bin")
            listOf(pkgBinDir, altBinDir).filter { it.isDirectory }.forEach { dir ->
                dir.listFiles()?.filter { it.isFile }?.forEach { bin ->
                    val dest = File(binDir, bin.name)
                    bin.copyTo(dest, overwrite = true)
                    dest.setExecutable(true, false)
                    linkedBins.add(dest.absolutePath)
                }
            }
        }

        val current = loadInstalled().filterNot { it.name.equals(meta.name, ignoreCase = true) }
        val resolvedDepNames = meta.deps.mapNotNull { token ->
            val clean = stripDepVersion(token).lowercase()
            indexCache[clean]?.name ?: providesMap[clean]?.let { indexCache[it]?.name }
        }.distinct()
        saveInstalled(
            current + InstalledPkg(
                name = meta.name,
                version = meta.version,
                repoName = meta.repoName,
                installDir = targetDir.absolutePath,
                linkedBins = linkedBins,
                sha256 = actualSha,
                sizeBytes = stats.bytes,
                isAlpine = meta.isAlpine,
                autoInstalled = autoInstalled,
                deps = resolvedDepNames
            )
        )

        val autoTag = if (autoInstalled) " [auto-dep]" else ""
        emit("\u001B[32mExtracted ${meta.name} ${meta.version}$autoTag: ${stats.files} files (${stats.bytes / 1024} KB).\u001B[0m", LineKind.STDOUT)
        if (meta.isAlpine && stats.skipped > 0 && !autoInstalled) {
            emit("Note: ${stats.skipped} entry(ies) skipped (.SIGN.* unverified without pinned RSA key / unsupported links).", LineKind.SYSTEM)
        }
        if (meta.isAlpine && !autoInstalled) {
            emit("Note: Alpine packages use musl libc; run them via 'jermux distro launch alpine apk add ${meta.name}', or add an Android-bionic repo.", LineKind.SYSTEM)
        } else if (linkedBins.isNotEmpty()) {
            emit("Ready in PATH: ${linkedBins.joinToString { File(it).name }}", LineKind.SYSTEM)
        }
    }

    /**
     * Alpine `.apk` files are concatenated gzip streams (signature + control + data).
     * Extracts all members safely while skipping `.SIGN.*` signatures and traversal entries.
     */
    private fun extractApkArchive(apkFile: File, destDir: File): ArchiveStats =
        ShellArchiveTools.extractApk(apkFile, destDir)

    private fun autoremove(emit: (String, LineKind) -> Unit) {
        val all = loadInstalled()
        val required = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        all.filter { !it.autoInstalled }.forEach { queue.add(it.name.lowercase()) }
        val byName = all.associateBy { it.name.lowercase() }
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!required.add(cur)) continue
            byName[cur]?.deps?.forEach { d ->
                val dl = d.lowercase()
                if (dl !in required && dl in byName) queue.add(dl)
            }
        }
        val orphans = all.filter { it.autoInstalled && it.name.lowercase() !in required }
        if (orphans.isEmpty()) {
            emit("No unused auto-installed dependencies to remove.", LineKind.STDOUT)
            return
        }
        orphans.forEach { removePackageFiles(it) }
        val orphanNames = orphans.map { it.name.lowercase() }.toSet()
        saveInstalled(all.filterNot { it.name.lowercase() in orphanNames })
        emit("Autoremoved ${orphans.size} package(s): ${orphans.joinToString { it.name }}.", LineKind.STDOUT)
    }

    private fun removePackageFiles(target: InstalledPkg) {
        val dir = File(target.installDir)
        if (dir.exists() && SafePath.isInside(packagesDir, dir)) {
            dir.deleteRecursively()
        }
        target.linkedBins.forEach { path ->
            val f = File(path)
            if (f.exists() && SafePath.isInside(binDir, f)) f.delete()
        }
    }

    private fun uninstall(name: String?, emit: (String, LineKind) -> Unit) {
        if (name.isNullOrBlank()) {
            emit("Usage: pkg uninstall <name>", LineKind.STDERR); return
        }
        val list = loadInstalled()
        val target = list.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: run {
            emit("Package '$name' is not installed.", LineKind.STDERR); return
        }
        removePackageFiles(target)
        saveInstalled(list.filterNot { it.name.equals(target.name, ignoreCase = true) })
        emit("Uninstalled ${target.name} ${target.version}.", LineKind.STDOUT)
    }

    private fun list(emit: (String, LineKind) -> Unit) {
        val installed = loadInstalled()
        emit("\u001B[1;36mInstalled via pkg (${installed.size})\u001B[0m", LineKind.STDOUT)
        if (installed.isEmpty()) {
            emit("  (none yet — run 'pkg update' then 'pkg search python3')", LineKind.STDOUT)
        } else {
            installed.forEach { p ->
                val kind = if (p.isAlpine) "alpine-musl" else "jermux-bin"
                emit("  ${p.name.padEnd(14)} ${p.version.padEnd(12)} ${p.sizeBytes / 1024} KB [$kind]", LineKind.STDOUT)
            }
        }
        emit("", LineKind.STDOUT)
        emit("\u001B[1;36mSystem Binaries ($arch)\u001B[0m", LineKind.STDOUT)
        listOf("sh", "ls", "cat", "grep", "find", "ping", "ps", "df", "python3", "node", "npm", "git").forEach { name ->
            val hit = listOf(File(binDir, name), File("/system/bin/$name"), File("/system/xbin/$name"))
                .firstOrNull { it.canExecute() }
            val state = if (hit != null) "\u001B[32m${hit.absolutePath}\u001B[0m" else "\u001B[90mnot in PATH\u001B[0m"
            emit("  ${name.padEnd(10)} $state", LineKind.STDOUT)
        }
    }

    private fun clean(emit: (String, LineKind) -> Unit) {
        var freed = 0L
        cacheDir.listFiles()?.forEach { f ->
            if (f.isFile && (f.name.endsWith(".apk") || f.name.endsWith(".zip") || f.name.endsWith(".tar.gz") || f.name.endsWith(".tar"))) {
                if (!f.name.contains("APKINDEX")) {
                    freed += f.length()
                    f.delete()
                }
            }
        }
        emit("Cleaned downloaded archives (${freed / 1024} KB freed).", LineKind.STDOUT)
    }

    private fun manageRepos(args: List<String>, emit: (String, LineKind) -> Unit) {
        val repos = loadRepos()
        when (args.firstOrNull() ?: "list") {
            "list" -> {
                emit("\u001B[1;36mConfigured Repositories ($arch)\u001B[0m", LineKind.STDOUT)
                repos.forEach { r ->
                    emit("  ${r.name.padEnd(18)} [${r.type}]  ${r.url}", LineKind.STDOUT)
                }
            }
            "add" -> {
                val name = args.getOrNull(1)
                val url = args.getOrNull(2)
                if (name.isNullOrBlank() || url.isNullOrBlank()) {
                    emit("Usage: pkg repo add <name> <https://.../index.json>", LineKind.STDERR); return
                }
                if (!url.startsWith("https://") && !url.startsWith("http://127.0.0.1")) {
                    emit("Only HTTPS URLs (or http://127.0.0.1 for local testing) are allowed.", LineKind.STDERR); return
                }
                val type = if (url.endsWith(".json")) "json" else "alpine"
                val updated = repos.filterNot { it.name.equals(name, ignoreCase = true) } + PkgRepo(sanitize(name), url, type)
                saveRepos(updated)
                emit("Added repo '$name' [$type]. Run 'pkg update' to sync.", LineKind.STDOUT)
            }
            "remove", "rm" -> {
                val name = args.getOrNull(1) ?: run {
                    emit("Usage: pkg repo remove <name>", LineKind.STDERR); return
                }
                val updated = repos.filterNot { it.name.equals(name, ignoreCase = true) }
                if (updated.size == repos.size) {
                    emit("Repository '$name' not found.", LineKind.STDERR)
                } else {
                    saveRepos(updated)
                    emit("Removed repo '$name'.", LineKind.STDOUT)
                }
            }
            else -> emit("Usage: pkg repo <list|add|remove>", LineKind.STDERR)
        }
    }

    private fun parseApkIndexFile(tarGzFile: File, repo: PkgRepo): List<PkgMeta> {
        val tempDir = File(cacheDir, "idx_${sanitize(repo.name)}").apply { deleteRecursively(); mkdirs() }
        return try {
            ShellArchiveTools.extractTar(tarGzFile, tempDir, gzip = true)
            val indexText = File(tempDir, "APKINDEX")
            if (indexText.exists()) parseApkIndexText(indexText.readText(Charsets.UTF_8), repo, arch) else emptyList()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun parseJsonIndex(raw: String, repo: PkgRepo): List<PkgMeta> {
        val root = JSONObject(raw)
        val arr = root.optJSONArray("packages") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url")
                if (url.isBlank()) continue
                val deps = mutableListOf<String>()
                val dArr = o.optJSONArray("dependencies")
                if (dArr != null) {
                    for (j in 0 until dArr.length()) deps.add(dArr.getString(j))
                }
                add(
                    PkgMeta(
                        name = o.getString("name"),
                        version = o.optString("version", "0.0.0"),
                        description = o.optString("description", ""),
                        sizeBytes = o.optLong("size", 0L),
                        deps = deps,
                        repoName = repo.name,
                        downloadUrl = url,
                        sha256 = o.optString("sha256").takeIf { it.isNotBlank() },
                        isAlpine = false
                    )
                )
            }
        }
    }

    private fun sanitize(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9._-]"), "_").ifEmpty { "pkg" }

    companion object {
        fun stripDepVersion(depToken: String): String =
            depToken.trimStart('!').split(Regex("[<>=~]"), limit = 2).first().trim()

        /**
         * Resolves transitive dependencies in installation order (dependencies before target).
         */
        fun resolveDependencies(
            targetName: String,
            index: Map<String, PkgMeta>,
            provides: Map<String, String>,
            maxDeps: Int = 15
        ): List<PkgMeta> {
            val root = index[targetName.lowercase()] ?: return emptyList()
            val visited = mutableSetOf(root.name.lowercase())
            val deps = mutableListOf<PkgMeta>()
            val queue = ArrayDeque<PkgMeta>()
            queue.add(root)
            while (queue.isNotEmpty() && deps.size < maxDeps) {
                val cur = queue.removeFirst()
                for (raw in cur.deps) {
                    if (raw.startsWith("!")) continue // conflict marker
                    val clean = stripDepVersion(raw).lowercase()
                    if (clean.isEmpty()) continue
                    val resolvedKey = when {
                        clean in index -> clean
                        clean in provides -> provides[clean]
                        else -> null
                    } ?: continue
                    if (resolvedKey !in visited) {
                        visited.add(resolvedKey)
                        val depMeta = index[resolvedKey] ?: continue
                        deps.add(depMeta)
                        queue.add(depMeta)
                        if (deps.size >= maxDeps) break
                    }
                }
            }
            return deps.reversed() + root
        }

        /**
         * Parses Alpine's real `APKINDEX` text format (`P:`, `V:`, `T:`, `S:`, `D:`, `p:` stanzas).
         */
        fun parseApkIndexText(text: String, repo: PkgRepo, arch: String): List<PkgMeta> {
            val result = mutableListOf<PkgMeta>()
            var name: String? = null
            var version = ""
            var desc = ""
            var size = 0L
            var deps = emptyList<String>()
            var provides = emptyList<String>()

            fun flush() {
                val n = name ?: return
                if (version.isNotEmpty()) {
                    val base = repo.url.trimEnd('/')
                    result.add(
                        PkgMeta(
                            name = n,
                            version = version,
                            description = desc,
                            sizeBytes = size,
                            deps = deps,
                            provides = provides,
                            repoName = repo.name,
                            downloadUrl = "$base/$arch/$n-$version.apk",
                            sha256 = null,
                            isAlpine = true
                        )
                    )
                }
                name = null; version = ""; desc = ""; size = 0L; deps = emptyList(); provides = emptyList()
            }

            text.lineSequence().forEach { line ->
                if (line.isBlank()) {
                    flush()
                } else if (line.length > 2 && line[1] == ':') {
                    val v = line.substring(2).trim()
                    when (line[0]) {
                        'P' -> name = v
                        'V' -> version = v
                        'T' -> desc = v
                        'S' -> size = v.toLongOrNull() ?: 0L
                        'D' -> deps = v.split(' ').filter { it.isNotBlank() }
                        'p' -> provides = v.split(' ').filter { it.isNotBlank() }
                    }
                }
            }
            flush()
            return result
        }
    }
}
