package com.example.core.terminal

import com.example.core.security.SafePath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/**
 * Real networking CLI utilities for Jermux (`curl`, `wget`, `dns`, `ping`, `http-server`).
 */
class ShellNetTools {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private var serverPort: Int = 0
    private var serverRoot: String = ""

    fun runCurl(args: List<String>, cwd: File, emit: (String, LineKind) -> Unit) {
        var includeHeaders = false
        var headOnly = false
        var silent = false
        var outputPath: String? = null
        var method = "GET"
        var url: String? = null

        var i = 0
        while (i < args.size) {
            when (val a = args[i]) {
                "-i" -> includeHeaders = true
                "-I", "--head" -> { headOnly = true; method = "HEAD" }
                "-s", "--silent" -> silent = true
                "-o", "--output" -> outputPath = args.getOrNull(++i)
                "-X", "--request" -> method = args.getOrNull(++i)?.uppercase() ?: "GET"
                else -> if (!a.startsWith("-") && url == null) url = a
            }
            i++
        }
        val rawUrl = url ?: run {
            emit("Usage: curl [-i] [-I] [-s] [-X GET|HEAD] [-o file] <url>", LineKind.STDERR)
            return
        }
        val fullUrl = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) rawUrl else "https://$rawUrl"
        val builder = Request.Builder().url(fullUrl).header("User-Agent", "Jermux-curl/1.0")
        if (headOnly || method == "HEAD") builder.head() else builder.get()

        val start = System.currentTimeMillis()
        client.newCall(builder.build()).execute().use { resp ->
            val elapsed = System.currentTimeMillis() - start
            if (includeHeaders || headOnly) {
                emit("HTTP/${resp.protocol} ${resp.code} ${resp.message}", LineKind.SYSTEM)
                resp.headers.names().forEach { name ->
                    emit("$name: ${resp.header(name)}", LineKind.STDOUT)
                }
                if (includeHeaders && !headOnly) emit("", LineKind.STDOUT)
            }
            if (headOnly) return
            val bodyBytes = resp.body?.bytes() ?: ByteArray(0)
            if (outputPath != null) {
                val outFile = if (outputPath.startsWith("/")) File(outputPath) else File(cwd, outputPath)
                outFile.parentFile?.mkdirs()
                outFile.writeBytes(bodyBytes)
                if (!silent) emit("Saved ${bodyBytes.size} bytes to ${outFile.name} (${elapsed} ms)", LineKind.SYSTEM)
            } else {
                val text = String(bodyBytes, Charsets.UTF_8)
                val limit = 16_000
                text.take(limit).split('\n').forEach { emit(it.trimEnd('\r'), LineKind.STDOUT) }
                if (text.length > limit) emit("… (truncated; use -o <file> to save full response)", LineKind.SYSTEM)
            }
        }
    }

    fun runWget(args: List<String>, cwd: File, emit: (String, LineKind) -> Unit) {
        var outputName: String? = null
        var url: String? = null
        var i = 0
        while (i < args.size) {
            when (val a = args[i]) {
                "-O" -> outputName = args.getOrNull(++i)
                else -> if (!a.startsWith("-") && url == null) url = a
            }
            i++
        }
        val rawUrl = url ?: run {
            emit("Usage: wget [-O file] <url>", LineKind.STDERR)
            return
        }
        val fullUrl = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) rawUrl else "https://$rawUrl"
        val fileName = outputName ?: fullUrl.substringBefore('?').substringAfterLast('/').ifEmpty { "index.html" }
        val target = if (fileName.startsWith("/")) File(fileName) else File(cwd, fileName)
        target.parentFile?.mkdirs()

        emit("Connecting to $fullUrl...", LineKind.SYSTEM)
        val req = Request.Builder().url(fullUrl).header("User-Agent", "Jermux-wget/1.0").build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                emit("HTTP ${resp.code} ${resp.message}", LineKind.STDERR)
                return
            }
            val body = resp.body ?: error("Empty response body")
            var written = 0L
            target.outputStream().buffered().use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(16 * 1024)
                    var n = input.read(buf)
                    while (n >= 0) {
                        if (n > 0) {
                            out.write(buf, 0, n)
                            written += n
                        }
                        n = input.read(buf)
                    }
                }
            }
            emit("Saved '${target.name}' (${written / 1024} KB, HTTP ${resp.code})", LineKind.STDOUT)
        }
    }

    fun runDns(args: List<String>, emit: (String, LineKind) -> Unit) {
        val raw = args.firstOrNull() ?: run {
            emit("Usage: dns <hostname>", LineKind.STDERR)
            return
        }
        val host = raw.removePrefix("https://").removePrefix("http://").substringBefore('/').substringBefore(':')
        val start = System.currentTimeMillis()
        val addrs = InetAddress.getAllByName(host).mapNotNull { it.hostAddress }.distinct()
        val elapsed = System.currentTimeMillis() - start
        emit("$host (${elapsed} ms):", LineKind.SYSTEM)
        addrs.forEach { emit("  $it", LineKind.STDOUT) }
    }

    fun runPing(args: List<String>, emit: (String, LineKind) -> Unit) {
        var count = 3
        var host: String? = null
        var i = 0
        while (i < args.size) {
            when (val a = args[i]) {
                "-c" -> count = args.getOrNull(++i)?.toIntOrNull()?.coerceIn(1, 5) ?: 3
                else -> if (!a.startsWith("-") && host == null) host = a
            }
            i++
        }
        val target = host ?: run {
            emit("Usage: ping [-c count] <host>", LineKind.STDERR)
            return
        }
        val proc = ProcessBuilder("/system/bin/ping", "-c", count.toString(), target)
            .redirectErrorStream(true)
            .start()
        BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                emit(line, LineKind.STDOUT)
            }
        }
        val code = proc.waitFor()
        if (code != 0) {
            emit("[ping exited $code — ICMP may be restricted on this network]", LineKind.SYSTEM)
        }
    }

    fun runHttpServer(args: List<String>, cwd: File, emit: (String, LineKind) -> Unit) {
        when (args.firstOrNull()) {
            "stop" -> {
                if (serverSocket == null) {
                    emit("http-server is not running.", LineKind.STDOUT)
                } else {
                    stopServer()
                    emit("http-server stopped.", LineKind.SYSTEM)
                }
            }
            "status" -> {
                if (serverSocket != null && serverSocket?.isClosed == false) {
                    emit("http-server running on http://127.0.0.1:$serverPort ($serverRoot)", LineKind.STDOUT)
                } else {
                    emit("http-server stopped.", LineKind.STDOUT)
                }
            }
            else -> {
                val port = args.firstOrNull()?.toIntOrNull() ?: 8080
                if (port !in 1024..65535) {
                    emit("Port must be between 1024 and 65535.", LineKind.STDERR)
                    return
                }
                val root = args.getOrNull(1)?.let {
                    if (it.startsWith("/")) File(it) else File(cwd, it)
                } ?: cwd
                if (!root.exists() || !root.isDirectory) {
                    emit("Directory not found: ${root.absolutePath}", LineKind.STDERR)
                    return
                }
                stopServer()
                val socket = ServerSocket(port, 32, InetAddress.getByName("127.0.0.1"))
                serverSocket = socket
                serverPort = port
                serverRoot = root.absolutePath
                serverJob = scope.launch {
                    while (isActive && !socket.isClosed) {
                        val client = runCatching { socket.accept() }.getOrNull() ?: break
                        launch { handleHttpClient(client, root) }
                    }
                }
                emit("Serving ${root.absolutePath} at http://127.0.0.1:$port", LineKind.SYSTEM)
                emit("Run 'http-server stop' to stop.", LineKind.STDOUT)
            }
        }
    }

    private fun handleHttpClient(socket: Socket, root: File) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 5000
                val line = BufferedReader(InputStreamReader(s.getInputStream())).readLine() ?: return
                val parts = line.split(" ")
                val path = URLDecoder.decode(parts.getOrNull(1)?.substringBefore('?') ?: "/", "UTF-8")
                val rel = path.trimStart('/')
                val target = runCatching {
                    if (rel.isEmpty()) root else SafePath.resolveInside(root, rel)
                }.getOrNull()
                val out = s.getOutputStream()
                if (target == null || !target.exists()) {
                    val body = "404 Not Found\n".toByteArray()
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(body)
                    return
                }
                val file = if (target.isDirectory) File(target, "index.html") else target
                if (!file.exists() || file.isDirectory) {
                    val list = target.listFiles().orEmpty().sortedBy { it.name }.joinToString("\n") { f ->
                        val slash = if (f.isDirectory) "/" else ""
                        "<li><a href=\"${path.trimEnd('/')}/${f.name}$slash\">${f.name}$slash</a></li>"
                    }
                    val html = "<!doctype html><html><body style='font-family:monospace;background:#000;color:#eee'><h3>$path</h3><ul>$list</ul></body></html>".toByteArray()
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(html)
                } else {
                    val bytes = file.readBytes()
                    val mime = mimeFor(file.extension.lowercase())
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(bytes)
                }
                out.flush()
            }
        }
    }

    private fun mimeFor(ext: String): String = when (ext) {
        "html", "htm" -> "text/html; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "js" -> "application/javascript; charset=utf-8"
        "json" -> "application/json; charset=utf-8"
        "txt", "md", "sh", "py", "rs", "kt" -> "text/plain; charset=utf-8"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "svg" -> "image/svg+xml"
        else -> "application/octet-stream"
    }

    fun stopServer() {
        serverJob?.cancel()
        serverJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        serverPort = 0
        serverRoot = ""
    }
}
