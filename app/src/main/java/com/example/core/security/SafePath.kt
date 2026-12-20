package com.example.core.security

import java.io.File
import java.security.MessageDigest

object SafePath {
    fun resolveInside(destDir: File, entryName: String): File {
        val clean = entryName.replace('\\', '/').trimStart('/')
        if (clean.isEmpty()) return destDir.canonicalFile
        val base = destDir.canonicalFile
        val target = File(base, clean).canonicalFile
        val prefix = base.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
        if (target != base && !target.path.startsWith(prefix)) {
            throw SecurityException("Blocked unsafe path traversal: $entryName")
        }
        return target
    }

    fun isInside(root: File, candidate: File): Boolean {
        val base = root.canonicalFile
        val target = candidate.canonicalFile
        val prefix = base.path.let { if (it.endsWith(File.separator)) it else it + File.separator }
        return target == base || target.path.startsWith(prefix)
    }

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        file.inputStream().buffered().use { input ->
            var n = input.read(buf)
            while (n >= 0) {
                if (n > 0) md.update(buf, 0, n)
                n = input.read(buf)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
