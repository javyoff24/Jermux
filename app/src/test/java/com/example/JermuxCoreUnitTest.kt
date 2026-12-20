package com.example

import com.example.core.security.SafePath
import com.example.core.terminal.AnsiParser
import com.example.core.terminal.ShellArchiveTools
import com.example.ui.theme.TerminalThemes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class JermuxCoreUnitTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    @Test
    fun ansiParser_stripsAndStylesEscapes() {
        val raw = "\u001B[1;32mWelcome\u001B[0m to Jermux"
        assertEquals("Welcome to Jermux", AnsiParser.stripAnsi(raw))
        val styled = AnsiParser.parse(raw, TerminalThemes.TermuxBlack)
        assertEquals("Welcome to Jermux", styled.text)
        assertTrue(styled.spanStyles.isNotEmpty())
    }

    @Test
    fun safePath_blocksTraversal() {
        val root = tempDir.newFolder("root")
        var blocked = false
        try {
            SafePath.resolveInside(root, "../../etc/passwd")
        } catch (_: SecurityException) {
            blocked = true
        }
        assertTrue(blocked)
    }

    @Test
    fun archiveTools_extractZipAndBlockZipSlip() {
        val zipFile = tempDir.newFile("sample.zip")
        val out = tempDir.newFolder("out")
        ZipOutputStream(zipFile.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("hello.txt"))
            zos.write("ok".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("../evil.txt"))
            zos.write("bad".toByteArray())
            zos.closeEntry()
        }
        val stats = ShellArchiveTools.extractZip(zipFile, out)
        assertEquals(1, stats.files)
        assertEquals(1, stats.skipped)
        assertTrue(File(out, "hello.txt").exists())
        assertFalse(File(out.parentFile, "evil.txt").exists())
    }

    @Test
    fun apkIndex_parsesRealStanzas() {
        val sample = """
            C:Q1abc=
            P:python3
            V:3.12.7-r0
            T:A high-level scripting language
            S:1234567
            D:so:libc.musl-aarch64.so.1 openssl

            P:nodejs
            V:20.18.0-r0
            T:JavaScript runtime built on V8
            S:9876543
        """.trimIndent()
        val repo = com.example.core.terminal.PkgRepo("alpine-main", "https://dl-cdn.alpinelinux.org/alpine/v3.20/main", "alpine")
        val parsed = com.example.core.terminal.ShellPkgManager.parseApkIndexText(sample, repo, "aarch64")
        assertEquals(2, parsed.size)
        assertEquals("python3", parsed[0].name)
        assertEquals("3.12.7-r0", parsed[0].version)
        assertTrue(parsed[0].downloadUrl.endsWith("/aarch64/python3-3.12.7-r0.apk"))
        assertEquals(2, parsed[0].deps.size)
        assertEquals("nodejs", parsed[1].name)
    }

    @Test
    fun apk_extractsAllConcatenatedGzipMembersAndSkipsSignaturesAndTraversal() {
        fun gzipTarMember(entries: List<Pair<String, String>>): ByteArray {
            val tar = java.io.ByteArrayOutputStream()
            for ((name, content) in entries) {
                val payload = content.toByteArray(Charsets.UTF_8)
                val header = ByteArray(512)
                name.toByteArray(Charsets.UTF_8).copyInto(header, 0)
                "0000755\u0000".toByteArray(Charsets.US_ASCII).copyInto(header, 100)
                String.format("%011o\u0000", payload.size).toByteArray(Charsets.US_ASCII).copyInto(header, 124)
                header[156] = '0'.code.toByte()
                tar.write(header)
                tar.write(payload)
                val pad = (512 - (payload.size % 512)) % 512
                if (pad > 0) tar.write(ByteArray(pad))
            }
            tar.write(ByteArray(1024)) // EOF blocks
            val gz = java.io.ByteArrayOutputStream()
            java.util.zip.GZIPOutputStream(gz).use { it.write(tar.toByteArray()) }
            return gz.toByteArray()
        }

        val apkFile = tempDir.newFile("demo-1.0.apk")
        val member1 = gzipTarMember(listOf(".SIGN.RSA.alpine.pub" to "sig-bytes"))
        val member2 = gzipTarMember(listOf(".PKGINFO" to "pkgname = demo\npkgver = 1.0\n"))
        val member3 = gzipTarMember(listOf("usr/bin/demo" to "#!/bin/sh\necho ok\n", "../evil" to "blocked"))
        apkFile.writeBytes(member1 + member2 + member3)

        val out = tempDir.newFolder("apk_out")
        val stats = ShellArchiveTools.extractApk(apkFile, out)
        assertEquals(2, stats.files)
        assertEquals(2, stats.skipped) // .SIGN.* and ../evil
        assertFalse(File(out, ".SIGN.RSA.alpine.pub").exists())
        assertTrue(File(out, ".PKGINFO").exists())
        assertTrue(File(out, "usr/bin/demo").exists())
        assertFalse(File(out.parentFile, "evil").exists())
    }

    @Test
    fun vtControlParser_handlesProgressOverwriteBackspaceAndClear() {
        val lines = mutableListOf<String>()
        var cleared = 0
        val vt = com.example.core.terminal.VtControlParser(
            onLine = { lines.add(it) },
            onClearScreen = { cleared++ }
        )
        vt.feed("10%\r50%\r100%\n")
        vt.feed("ab\bc\n")
        vt.feed("\u001B[2J\u001B[32mDone\u001B[0m")
        vt.flush()

        assertEquals(listOf("100%", "ac", "\u001B[32mDone\u001B[0m"), lines)
        assertEquals(1, cleared)
    }

    @Test
    fun commandParser_splitsChainPipeAndRedirectRespectingQuotes() {
        val chain = com.example.core.terminal.ShellCommandParser.splitChain("echo 'a;b' && pkg list > out.txt; pwd")
        assertEquals(3, chain.size)
        assertEquals("echo 'a;b'", chain[0].command)
        assertFalse(chain[0].requirePrevSuccess)
        assertEquals("pkg list > out.txt", chain[1].command)
        assertTrue(chain[1].requirePrevSuccess)
        assertEquals("pwd", chain[2].command)
        assertFalse(chain[2].requirePrevSuccess)

        val stages = com.example.core.terminal.ShellCommandParser.splitPipe("pkg search python | grep \"a|b\" | head -n 5")
        assertEquals(listOf("pkg search python", "grep \"a|b\"", "head -n 5"), stages)

        val redir = com.example.core.terminal.ShellCommandParser.parseRedirect("curl -s https://example.com >> page.html")
        assertEquals("curl -s https://example.com", redir.command)
        assertEquals("page.html", redir.outputFile)
        assertTrue(redir.append)
    }

    @Test
    fun pkg_resolvesTransitiveAndVirtualProvidesDependencies() {
        val sample = """
            P:musl
            V:1.2.5-r0
            p:so:libc.musl-aarch64.so.1=1

            P:libssl3
            V:3.3.2-r0
            D:so:libc.musl-aarch64.so.1
            p:so:libssl.so.3=3

            P:python3
            V:3.12.7-r0
            D:so:libssl.so.3>=3 !python2
        """.trimIndent()
        val repo = com.example.core.terminal.PkgRepo("alpine-main", "https://dl-cdn.alpinelinux.org/alpine/v3.20/main", "alpine")
        val parsed = com.example.core.terminal.ShellPkgManager.parseApkIndexText(sample, repo, "aarch64")
        val index = parsed.associateBy { it.name.lowercase() }
        val provides = mutableMapOf<String, String>()
        parsed.forEach { m ->
            m.provides.forEach { token ->
                provides[com.example.core.terminal.ShellPkgManager.stripDepVersion(token).lowercase()] = m.name.lowercase()
            }
        }
        val order = com.example.core.terminal.ShellPkgManager.resolveDependencies("python3", index, provides)
        assertEquals(listOf("musl", "libssl3", "python3"), order.map { it.name })
    }

    @Test
    fun ansiParser_supportsRichTextAndUrls() {
        val raw = "\u001B[38:2::255:128:0;1;2mAlert\u001B[0m \u001B]8;;https://example.com\u0007Docs\u001B]8;;\u0007 https://jermux.dev"
        val parsed = AnsiParser.parse(raw, TerminalThemes.TermuxBlack, defaultColor = TerminalThemes.TermuxBlack.ansi16[1])
        assertEquals("Alert Docs https://jermux.dev", parsed.text)
        assertEquals("Alert Docs https://jermux.dev", AnsiParser.stripAnsi(raw))
        assertTrue(parsed.spanStyles.isNotEmpty())
        assertTrue(parsed.getLinkAnnotations(0, parsed.length).size == 2)
    }

    @Test
    fun vtScreenBuffer_handlesCursorAndAltScreen() {
        val buf = com.example.core.terminal.VtScreenBuffer(rows = 5, cols = 20)
        buf.feed("main")
        assertFalse(buf.isAltScreen)
        buf.feed("\u001B[?1049h\u001B[2;3H\u001B[32mHi\u001B[0m")
        assertTrue(buf.isAltScreen)
        val altLines = buf.renderLines()
        assertTrue(altLines[1].contains("Hi"))
        buf.feed("\u001B[?1049l")
        assertFalse(buf.isAltScreen)
        assertEquals("main", buf.renderLines()[0])
    }

    @Test
    fun resumableDownloader_resumesPartialFileUsingHttp206() {
        val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val dest = File(tempDir.newFolder("dl"), "sample.bin")
        File(dest.parentFile, "sample.bin.part").writeText("hello ", Charsets.UTF_8)

        val thread = Thread {
            server.accept().use { sock ->
                val reader = sock.getInputStream().bufferedReader()
                var rangeHeader = ""
                var line = reader.readLine()
                while (!line.isNullOrEmpty()) {
                    if (line.startsWith("Range:", ignoreCase = true)) rangeHeader = line
                    line = reader.readLine()
                }
                val out = sock.getOutputStream()
                if (rangeHeader.contains("bytes=6-")) {
                    val tail = "world!".toByteArray(Charsets.UTF_8)
                    val hdr = "HTTP/1.1 206 Partial Content\r\nContent-Length: ${tail.size}\r\nContent-Range: bytes 6-11/12\r\n\r\n"
                    out.write(hdr.toByteArray(Charsets.US_ASCII))
                    out.write(tail)
                } else {
                    val full = "hello world!".toByteArray(Charsets.UTF_8)
                    val hdr = "HTTP/1.1 200 OK\r\nContent-Length: ${full.size}\r\n\r\n"
                    out.write(hdr.toByteArray(Charsets.US_ASCII))
                    out.write(full)
                }
                out.flush()
            }
            server.close()
        }
        thread.start()

        val result = com.example.core.terminal.ResumableDownloader.download(
            httpClient = okhttp3.OkHttpClient(),
            url = "http://127.0.0.1:$port/sample.bin",
            destFile = dest,
            userAgent = "Jermux-Test"
        )
        thread.join(3000)

        assertEquals(206, result.httpCode)
        assertEquals(6L, result.resumedFrom)
        assertEquals("hello world!", dest.readText(Charsets.UTF_8))
        assertFalse(File(dest.parentFile, "sample.bin.part").exists())
    }
}
