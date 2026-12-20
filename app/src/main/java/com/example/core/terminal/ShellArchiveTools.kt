package com.example.core.terminal

import com.example.core.security.SafePath
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ArchiveStats(
    val files: Int,
    val dirs: Int,
    val bytes: Long,
    val skipped: Int
)

/**
 * Real ZIP, TAR, TAR.GZ, and Alpine multi-member `.apk` tools for shell commands
 * (`zip`, `unzip`, `tar`), `pkg install`, and Linux rootfs extraction.
 * Guards every entry against Zip/Tar Slip traversal.
 */
object ShellArchiveTools {

    fun createZip(outputZip: File, sources: List<File>): ArchiveStats {
        outputZip.parentFile?.mkdirs()
        var files = 0
        var dirs = 0
        var bytes = 0L
        val buf = ByteArray(16 * 1024)
        ZipOutputStream(outputZip.outputStream().buffered()).use { zos ->
            for (src in sources) {
                if (!src.exists()) continue
                val baseParent = src.parentFile ?: src
                src.walkTopDown().forEach { f ->
                    val rel = f.relativeTo(baseParent).path.replace(File.separatorChar, '/')
                    if (rel.isEmpty()) return@forEach
                    if (f.isDirectory) {
                        zos.putNextEntry(ZipEntry("$rel/"))
                        zos.closeEntry()
                        dirs++
                    } else {
                        zos.putNextEntry(ZipEntry(rel))
                        f.inputStream().buffered().use { input ->
                            var n = input.read(buf)
                            while (n >= 0) {
                                if (n > 0) {
                                    zos.write(buf, 0, n)
                                    bytes += n
                                }
                                n = input.read(buf)
                            }
                        }
                        zos.closeEntry()
                        files++
                    }
                }
            }
        }
        return ArchiveStats(files, dirs, bytes, 0)
    }

    fun extractZip(zipFile: File, destDir: File): ArchiveStats {
        destDir.mkdirs()
        var files = 0
        var dirs = 0
        var bytes = 0L
        var skipped = 0
        val buf = ByteArray(16 * 1024)
        ZipInputStream(BufferedInputStream(zipFile.inputStream())).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val target = runCatching { SafePath.resolveInside(destDir, entry.name) }.getOrNull()
                if (target == null) {
                    skipped++
                } else if (entry.isDirectory) {
                    target.mkdirs()
                    dirs++
                } else {
                    target.parentFile?.mkdirs()
                    target.outputStream().buffered().use { out ->
                        var n = zis.read(buf)
                        while (n >= 0) {
                            if (n > 0) {
                                out.write(buf, 0, n)
                                bytes += n
                            }
                            n = zis.read(buf)
                        }
                    }
                    files++
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return ArchiveStats(files, dirs, bytes, skipped)
    }

    fun listTar(archiveFile: File, gzip: Boolean): List<String> {
        val names = mutableListOf<String>()
        openTarStream(archiveFile, gzip) { input ->
            val header = ByteArray(512)
            var longName: String? = null
            while (readFully(input, header) == 512 && header.any { it.toInt() != 0 }) {
                val name = longName ?: run {
                    val raw = ascii(header, 0, 100)
                    val prefix = ascii(header, 345, 155)
                    if (prefix.isNotEmpty()) "$prefix/$raw" else raw
                }
                longName = null
                val size = octal(header, 124, 12)
                val flag = header[156].toInt().toChar()
                if (flag == 'L') {
                    val nb = ByteArray(size.toInt().coerceAtMost(65536))
                    readFully(input, nb)
                    longName = String(nb, Charsets.UTF_8).trimEnd('\u0000')
                    skipPad(input, size)
                    continue
                }
                if (flag != 'x' && flag != 'g' && name.isNotBlank()) names.add(name)
                skipExact(input, size)
                skipPad(input, size)
            }
        }
        return names
    }

    fun extractTar(archiveFile: File, destDir: File, gzip: Boolean, onProgress: ((Long) -> Unit)? = null): ArchiveStats {
        var stats = ArchiveStats(0, 0, 0L, 0)
        openTarStream(archiveFile, gzip) { input ->
            stats = extractTarStream(input, destDir, skipSignatures = false, onProgress = onProgress)
        }
        return stats
    }

    /**
     * Extracts ALL concatenated RFC 1952 gzip members in an Alpine `.apk` package
     * (signature + control + data). Skips `.SIGN.*` signature files and enforces
     * Tar Slip + symlink boundary checks.
     */
    fun extractApk(apkFile: File, destDir: File, onProgress: ((Long) -> Unit)? = null): ArchiveStats {
        destDir.mkdirs()
        val data = apkFile.readBytes()
        var offset = 0
        var files = 0
        var dirs = 0
        var bytes = 0L
        var skipped = 0
        var members = 0

        while (offset + 18 <= data.size &&
            (data[offset].toInt() and 0xFF) == 0x1F &&
            (data[offset + 1].toInt() and 0xFF) == 0x8B &&
            (data[offset + 2].toInt() and 0xFF) == 0x08
        ) {
            val headerEnd = parseGzipHeaderEnd(data, offset) ?: break
            val inflater = Inflater(true)
            val out = ByteArrayOutputStream()
            val tmp = ByteArray(16 * 1024)
            var deflatedLen = 0
            try {
                inflater.setInput(data, headerEnd, data.size - headerEnd)
                while (!inflater.finished()) {
                    val n = inflater.inflate(tmp)
                    if (n > 0) {
                        out.write(tmp, 0, n)
                    } else if (inflater.needsInput() || inflater.needsDictionary()) {
                        break
                    }
                }
                deflatedLen = (data.size - headerEnd) - inflater.remaining
            } finally {
                inflater.end()
            }

            if (deflatedLen <= 0) break
            members++
            val memberBytes = out.toByteArray()
            if (memberBytes.isNotEmpty()) {
                val s = extractTarStream(
                    ByteArrayInputStream(memberBytes),
                    destDir,
                    skipSignatures = true,
                    onProgress = onProgress
                )
                files += s.files
                dirs += s.dirs
                bytes += s.bytes
                skipped += s.skipped
            }
            // Advance past compressed deflate stream + 8-byte CRC32/ISIZE trailer
            offset = headerEnd + deflatedLen + 8
        }

        if (members == 0) {
            error("Invalid Alpine .apk archive (no gzip members found)")
        }
        return ArchiveStats(files, dirs, bytes, skipped)
    }

    private fun parseGzipHeaderEnd(data: ByteArray, start: Int): Int? {
        if (start + 10 > data.size) return null
        val flg = data[start + 3].toInt() and 0xFF
        var pos = start + 10
        // FEXTRA
        if ((flg and 0x04) != 0) {
            if (pos + 2 > data.size) return null
            val xlen = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)
            pos += 2 + xlen
        }
        // FNAME
        if ((flg and 0x08) != 0) {
            while (pos < data.size && data[pos].toInt() != 0) pos++
            pos++
        }
        // FCOMMENT
        if ((flg and 0x10) != 0) {
            while (pos < data.size && data[pos].toInt() != 0) pos++
            pos++
        }
        // FHCRC
        if ((flg and 0x02) != 0) pos += 2
        return if (pos <= data.size) pos else null
    }

    private fun extractTarStream(
        input: InputStream,
        destDir: File,
        skipSignatures: Boolean,
        onProgress: ((Long) -> Unit)? = null
    ): ArchiveStats {
        destDir.mkdirs()
        var files = 0
        var dirs = 0
        var bytes = 0L
        var skipped = 0
        val header = ByteArray(512)
        val buf = ByteArray(16 * 1024)
        var longName: String? = null
        var longLink: String? = null

        while (readFully(input, header) == 512 && header.any { it.toInt() != 0 }) {
            val name = longName ?: run {
                val raw = ascii(header, 0, 100)
                val prefix = ascii(header, 345, 155)
                if (prefix.isNotEmpty()) "$prefix/$raw" else raw
            }
            val linkName = longLink ?: ascii(header, 157, 100)
            longName = null
            longLink = null
            val mode = octal(header, 100, 8)
            val size = octal(header, 124, 12)
            val flag = header[156].toInt().toChar()

            if (flag == 'L') {
                val nb = ByteArray(size.toInt().coerceAtMost(65536))
                readFully(input, nb)
                longName = String(nb, Charsets.UTF_8).trimEnd('\u0000')
                skipPad(input, size)
                continue
            }
            if (flag == 'K') {
                val lb = ByteArray(size.toInt().coerceAtMost(65536))
                readFully(input, lb)
                longLink = String(lb, Charsets.UTF_8).trimEnd('\u0000')
                skipPad(input, size)
                continue
            }
            if (flag == 'x' || flag == 'g' || name.isBlank()) {
                skipExact(input, size)
                skipPad(input, size)
                continue
            }
            val baseName = name.substringAfterLast('/')
            if (skipSignatures && baseName.startsWith(".SIGN.")) {
                skipped++
                skipExact(input, size)
                skipPad(input, size)
                continue
            }
            val target = runCatching { SafePath.resolveInside(destDir, name) }.getOrNull()
            if (target == null) {
                skipped++
                skipExact(input, size)
                skipPad(input, size)
                continue
            }
            when (flag) {
                '5' -> {
                    target.mkdirs()
                    dirs++
                    skipExact(input, size)
                }
                '0', '\u0000', '7' -> {
                    target.parentFile?.mkdirs()
                    var rem = size
                    target.outputStream().buffered().use { out ->
                        while (rem > 0) {
                            val n = input.read(buf, 0, minOf(rem, buf.size.toLong()).toInt())
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            rem -= n
                            bytes += n
                        }
                    }
                    if ((mode and 0b001001001L) != 0L) target.setExecutable(true, false)
                    files++
                    if (files % 50 == 0) onProgress?.invoke(bytes)
                }
                '2' -> {
                    // Safe relative symlink inside destDir only
                    skipExact(input, size)
                    val parent = target.parentFile ?: destDir
                    val resolved = runCatching {
                        if (linkName.isEmpty() || linkName.startsWith("/")) null
                        else {
                            val cand = File(parent, linkName).canonicalFile
                            if (SafePath.isInside(destDir, cand)) cand else null
                        }
                    }.getOrNull()
                    if (resolved != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        val created = runCatching {
                            parent.mkdirs()
                            if (target.exists()) target.delete()
                            Files.createSymbolicLink(target.toPath(), File(linkName).toPath())
                            true
                        }.getOrDefault(false)
                        if (created) files++ else skipped++
                    } else {
                        skipped++
                    }
                }
                else -> {
                    skipped++
                    skipExact(input, size)
                }
            }
            skipPad(input, size)
        }
        onProgress?.invoke(bytes)
        return ArchiveStats(files, dirs, bytes, skipped)
    }

    private fun openTarStream(file: File, gzip: Boolean, block: (InputStream) -> Unit) {
        file.inputStream().buffered().use { raw ->
            if (gzip) GZIPInputStream(raw).use(block) else block(raw)
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun skipExact(input: InputStream, count: Long) {
        var rem = count
        val tmp = ByteArray(8192)
        while (rem > 0) {
            val n = input.read(tmp, 0, minOf(rem, tmp.size.toLong()).toInt())
            if (n <= 0) break
            rem -= n
        }
    }

    private fun skipPad(input: InputStream, size: Long) {
        val mod = size % 512L
        if (mod != 0L) skipExact(input, 512L - mod)
    }

    private fun ascii(buf: ByteArray, offset: Int, len: Int): String {
        var end = offset
        val limit = offset + len
        while (end < limit && buf[end].toInt() != 0) end++
        return String(buf, offset, end - offset, Charsets.UTF_8).trim()
    }

    private fun octal(buf: ByteArray, offset: Int, len: Int): Long {
        val raw = ascii(buf, offset, len).trimStart('0').ifEmpty { "0" }
        return raw.toLongOrNull(8) ?: 0L
    }
}
