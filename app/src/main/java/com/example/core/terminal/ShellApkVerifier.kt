package com.example.core.terminal

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.zip.Inflater

sealed class ApkVerifyResult {
    data class Verified(val keyName: String) : ApkVerifyResult()
    data class Unverified(val reason: String) : ApkVerifyResult()
    data class Invalid(val reason: String) : ApkVerifyResult()
}

/**
 * Verifies Alpine `.apk` RSA signatures (`.SIGN.RSA.<keyname>`) against real PEM public keys
 * stored in `usr/etc/apk/keys/`. Never fakes verification when no matching key is pinned.
 */
object ShellApkVerifier {

    fun verify(apkFile: File, keysDir: File): ApkVerifyResult {
        val keys = keysDir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".rsa.pub") || it.name.endsWith(".pub")) }
            .orEmpty()
            .associateBy { it.name }

        if (keys.isEmpty()) {
            return ApkVerifyResult.Unverified("no pinned RSA keys in usr/etc/apk/keys (use: jermux apk-keys add <https-url>)")
        }

        val data = apkFile.readBytes()
        val members = splitGzipMembers(data)
        if (members.size < 2) {
            return ApkVerifyResult.Unverified("archive has fewer than 2 gzip members")
        }

        val sigEntries = extractTarEntries(members[0].inflated)
        val sigEntry = sigEntries.entries.firstOrNull { it.key.substringAfterLast('/').startsWith(".SIGN.RSA.") }
            ?: return ApkVerifyResult.Unverified("no .SIGN.RSA.* signature entry in member 1")

        val keyName = sigEntry.key.substringAfterLast('/').removePrefix(".SIGN.RSA.")
        val pubFile = keys[keyName] ?: return ApkVerifyResult.Unverified("key '$keyName' not pinned in usr/etc/apk/keys")
        val publicKey = runCatching { loadPemPublicKey(pubFile.readText(Charsets.UTF_8)) }.getOrNull()
            ?: return ApkVerifyResult.Unverified("failed to parse public key '$keyName'")

        // In Alpine APKv2, the signature covers the compressed control tar.gz stream (member 2).
        val controlMember = members[1]
        val signedBytes = data.copyOfRange(controlMember.startOffset, controlMember.endOffset)
        val algo = if (keyName.contains("256") || sigEntry.value.size >= 512) "SHA256withRSA" else "SHA1withRSA"

        val valid = runCatching {
            val verifier = Signature.getInstance(algo)
            verifier.initVerify(publicKey)
            verifier.update(signedBytes)
            verifier.verify(sigEntry.value)
        }.getOrDefault(false) || runCatching {
            val fallbackAlgo = if (algo == "SHA1withRSA") "SHA256withRSA" else "SHA1withRSA"
            val verifier = Signature.getInstance(fallbackAlgo)
            verifier.initVerify(publicKey)
            verifier.update(signedBytes)
            verifier.verify(sigEntry.value)
        }.getOrDefault(false)

        return if (valid) {
            ApkVerifyResult.Verified(keyName)
        } else {
            ApkVerifyResult.Invalid("RSA signature verification failed for '$keyName'")
        }
    }

    private fun loadPemPublicKey(pem: String): PublicKey {
        val body = pem
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace(Regex("\\s+"), "")
        val der = Base64.decode(body, Base64.DEFAULT)
        return KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der))
    }

    private data class GzipMember(val startOffset: Int, val endOffset: Int, val inflated: ByteArray)

    private fun splitGzipMembers(data: ByteArray): List<GzipMember> {
        val list = mutableListOf<GzipMember>()
        var offset = 0
        while (offset + 18 <= data.size &&
            (data[offset].toInt() and 0xFF) == 0x1F &&
            (data[offset + 1].toInt() and 0xFF) == 0x8B &&
            (data[offset + 2].toInt() and 0xFF) == 0x08
        ) {
            val headerEnd = parseGzipHeaderEnd(data, offset) ?: break
            val inflater = Inflater(true)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            val deflatedLen: Int
            try {
                inflater.setInput(data, headerEnd, data.size - headerEnd)
                while (!inflater.finished()) {
                    val n = inflater.inflate(buf)
                    if (n > 0) out.write(buf, 0, n)
                    else if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                deflatedLen = (data.size - headerEnd) - inflater.remaining
            } finally {
                inflater.end()
            }
            if (deflatedLen <= 0) break
            val endOffset = (headerEnd + deflatedLen + 8).coerceAtMost(data.size)
            list.add(GzipMember(offset, endOffset, out.toByteArray()))
            offset = endOffset
        }
        return list
    }

    private fun parseGzipHeaderEnd(data: ByteArray, start: Int): Int? {
        if (start + 10 > data.size) return null
        val flg = data[start + 3].toInt() and 0xFF
        var pos = start + 10
        if ((flg and 0x04) != 0) {
            if (pos + 2 > data.size) return null
            val xlen = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)
            pos += 2 + xlen
        }
        if ((flg and 0x08) != 0) { while (pos < data.size && data[pos].toInt() != 0) pos++; pos++ }
        if ((flg and 0x10) != 0) { while (pos < data.size && data[pos].toInt() != 0) pos++; pos++ }
        if ((flg and 0x02) != 0) pos += 2
        return if (pos <= data.size) pos else null
    }

    private fun extractTarEntries(tarBytes: ByteArray): Map<String, ByteArray> {
        val out = linkedMapOf<String, ByteArray>()
        var pos = 0
        while (pos + 512 <= tarBytes.size) {
            val allZero = (0 until 512).all { tarBytes[pos + it].toInt() == 0 }
            if (allZero) break
            val nameEnd = (0 until 100).firstOrNull { tarBytes[pos + it].toInt() == 0 } ?: 100
            val name = String(tarBytes, pos, nameEnd, Charsets.UTF_8).trim()
            val sizeEnd = (0 until 12).firstOrNull { tarBytes[pos + 124 + it].toInt() == 0 } ?: 12
            val sizeStr = String(tarBytes, pos + 124, sizeEnd, Charsets.US_ASCII).trim().trimStart('0').ifEmpty { "0" }
            val size = sizeStr.toLongOrNull(8)?.toInt() ?: 0
            val dataStart = pos + 512
            if (name.isNotEmpty() && dataStart + size <= tarBytes.size) {
                out[name] = tarBytes.copyOfRange(dataStart, dataStart + size)
            }
            val padded = ((size + 511) / 512) * 512
            pos = dataStart + padded
        }
        return out
    }
}
