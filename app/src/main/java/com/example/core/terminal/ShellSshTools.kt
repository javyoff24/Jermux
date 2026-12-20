package com.example.core.terminal

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.ECGenParameterSpec

/**
 * Real SSH key generation (`ssh-keygen`) using JDK `java.security` RSA/ECDSA APIs
 * and honest `ssh` binary dispatch when OpenSSH is installed.
 */
class ShellSshTools(
    private val homeDir: File,
    private val prefixDir: File
) {
    private val sshDir: File
        get() = File(homeDir, ".ssh").apply { mkdirs() }

    fun runKeygen(args: List<String>, emit: (String, LineKind) -> Unit) {
        if (args.contains("-l") || args.firstOrNull() == "list") {
            listKeys(emit)
            return
        }
        if (args.firstOrNull() == "-d" || args.firstOrNull() == "delete") {
            val name = args.getOrNull(1) ?: run {
                emit("Usage: ssh-keygen -d <keyname>", LineKind.STDERR); return
            }
            val safeName = name.substringAfterLast('/')
            val priv = File(sshDir, safeName)
            val pub = File(sshDir, "$safeName.pub")
            var removed = false
            if (priv.exists()) { priv.delete(); removed = true }
            if (pub.exists()) { pub.delete(); removed = true }
            if (removed) emit("Removed SSH key '$safeName'.", LineKind.STDOUT)
            else emit("SSH key '$safeName' not found in ~/.ssh.", LineKind.STDERR)
            return
        }
        if (args.contains("-h") || args.contains("--help")) {
            emit("Usage: ssh-keygen [-t rsa|ecdsa] [-b 2048|4096] [-f name] [-C comment]", LineKind.STDOUT)
            emit("       ssh-keygen -l                  List generated keys & SHA-256 fingerprints", LineKind.STDOUT)
            emit("       ssh-keygen -d <name>           Delete keypair from ~/.ssh", LineKind.STDOUT)
            return
        }

        val typeIdx = args.indexOf("-t")
        val keyType = if (typeIdx >= 0 && typeIdx + 1 < args.size) args[typeIdx + 1].lowercase() else "ecdsa"
        val bitsIdx = args.indexOf("-b")
        val bits = if (bitsIdx >= 0 && bitsIdx + 1 < args.size) args[bitsIdx + 1].toIntOrNull() ?: 2048 else 2048
        val fileIdx = args.indexOf("-f")
        val commentIdx = args.indexOf("-C")
        val comment = if (commentIdx >= 0 && commentIdx + 1 < args.size) args[commentIdx + 1] else "jermux@android"

        val defaultName = if (keyType == "rsa") "id_rsa" else "id_ecdsa"
        val rawFile = if (fileIdx >= 0 && fileIdx + 1 < args.size) args[fileIdx + 1].substringAfterLast('/') else defaultName
        val privFile = File(sshDir, rawFile)
        val pubFile = File(sshDir, "$rawFile.pub")

        val (openSshPub, privPem, label) = when (keyType) {
            "rsa" -> {
                val validBits = if (bits >= 4096) 4096 else 2048
                emit("Generating RSA $validBits-bit keypair...", LineKind.SYSTEM)
                val gen = KeyPairGenerator.getInstance("RSA")
                gen.initialize(validBits)
                val kp = gen.generateKeyPair()
                val pub = encodeRsaOpenSsh(kp.public as RSAPublicKey, comment)
                val pem = wrapPem("PRIVATE KEY", kp.private.encoded)
                Triple(pub, pem, "RSA $validBits")
            }
            "ecdsa" -> {
                emit("Generating ECDSA P-256 keypair...", LineKind.SYSTEM)
                val gen = KeyPairGenerator.getInstance("EC")
                gen.initialize(ECGenParameterSpec("secp256r1"))
                val kp = gen.generateKeyPair()
                val pub = encodeEcdsaOpenSsh(kp.public as ECPublicKey, comment)
                val pem = wrapPem("PRIVATE KEY", kp.private.encoded)
                Triple(pub, pem, "ECDSA-256")
            }
            else -> {
                emit("Unsupported key type '$keyType'. Supported: rsa, ecdsa", LineKind.STDERR)
                return
            }
        }

        privFile.writeText(privPem, Charsets.UTF_8)
        privFile.setReadable(false, false)
        privFile.setWritable(false, false)
        privFile.setReadable(true, true)
        privFile.setWritable(true, true)
        pubFile.writeText("$openSshPub\n", Charsets.UTF_8)

        val blob = Base64.decode(openSshPub.split(' ')[1], Base64.DEFAULT)
        val fp = "SHA256:" + Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(blob),
            Base64.NO_WRAP or Base64.NO_PADDING
        )

        emit("\u001B[32mKey generated ($label):\u001B[0m", LineKind.STDOUT)
        emit("  Private: ~/.ssh/${privFile.name} (chmod 600)", LineKind.STDOUT)
        emit("  Public:  ~/.ssh/${pubFile.name}", LineKind.STDOUT)
        emit("  Fingerprint: $fp", LineKind.STDOUT)
    }

    fun resolveSshBinary(): File? = listOf(
        File(prefixDir, "bin/ssh"),
        File("/system/bin/ssh"),
        File("/system/xbin/ssh")
    ).firstOrNull { it.canExecute() }

    private fun listKeys(emit: (String, LineKind) -> Unit) {
        val pubs = sshDir.listFiles()?.filter { it.isFile && it.name.endsWith(".pub") }.orEmpty().sortedBy { it.name }
        if (pubs.isEmpty()) {
            emit("No SSH keys in ~/.ssh. Run: ssh-keygen", LineKind.SYSTEM)
            return
        }
        emit("\u001B[1;36mSSH Keys (~/.ssh)\u001B[0m", LineKind.STDOUT)
        pubs.forEach { pub ->
            val parts = pub.readText(Charsets.UTF_8).trim().split(' ')
            if (parts.size >= 2) {
                val blob = runCatching { Base64.decode(parts[1], Base64.DEFAULT) }.getOrNull()
                val fp = if (blob != null) {
                    "SHA256:" + Base64.encodeToString(
                        MessageDigest.getInstance("SHA-256").digest(blob),
                        Base64.NO_WRAP or Base64.NO_PADDING
                    )
                } else "invalid"
                emit("  ${pub.name.removeSuffix(".pub").padEnd(12)} ${parts[0]}  $fp", LineKind.STDOUT)
            }
        }
    }

    private fun wrapPem(type: String, der: ByteArray): String {
        val b64 = Base64.encodeToString(der, Base64.DEFAULT).trim()
        return "-----BEGIN $type-----\n$b64\n-----END $type-----\n"
    }

    private fun writeSshString(out: DataOutputStream, bytes: ByteArray) {
        out.writeInt(bytes.size)
        out.write(bytes)
    }

    private fun writeMpInt(out: DataOutputStream, value: BigInteger) {
        val raw = value.toByteArray()
        writeSshString(out, raw)
    }

    private fun encodeRsaOpenSsh(key: RSAPublicKey, comment: String): String {
        val bos = ByteArrayOutputStream()
        DataOutputStream(bos).use { out ->
            writeSshString(out, "ssh-rsa".toByteArray(Charsets.US_ASCII))
            writeMpInt(out, key.publicExponent)
            writeMpInt(out, key.modulus)
        }
        return "ssh-rsa ${Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)} $comment"
    }

    private fun encodeEcdsaOpenSsh(key: ECPublicKey, comment: String): String {
        fun toFixed32(v: BigInteger): ByteArray {
            val raw = v.toByteArray()
            return when {
                raw.size == 32 -> raw
                raw.size > 32 -> raw.copyOfRange(raw.size - 32, raw.size)
                else -> ByteArray(32 - raw.size) + raw
            }
        }
        val point = ByteArray(1 + 32 + 32)
        point[0] = 0x04 // uncompressed EC point
        toFixed32(key.w.affineX).copyInto(point, 1)
        toFixed32(key.w.affineY).copyInto(point, 33)

        val bos = ByteArrayOutputStream()
        DataOutputStream(bos).use { out ->
            writeSshString(out, "ecdsa-sha2-nistp256".toByteArray(Charsets.US_ASCII))
            writeSshString(out, "nistp256".toByteArray(Charsets.US_ASCII))
            writeSshString(out, point)
        }
        return "ecdsa-sha2-nistp256 ${Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)} $comment"
    }
}
