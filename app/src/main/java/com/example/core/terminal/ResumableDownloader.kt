package com.example.core.terminal

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

data class DownloadResult(
    val bytesTotal: Long,
    val resumedFrom: Long,
    val httpCode: Int
)

/**
 * Resumable HTTPS file downloader using HTTP `Range: bytes=<n>-` on a `.part` file.
 * Seamlessly restarts if the server replies 200 instead of 206, and cleans up on completion.
 */
object ResumableDownloader {

    fun download(
        httpClient: OkHttpClient,
        url: String,
        destFile: File,
        userAgent: String,
        expectedSizeHint: Long = -1L,
        onProgress: (Float?, String) -> Unit = { _, _ -> },
        labelPrefix: String = destFile.name
    ): DownloadResult {
        destFile.parentFile?.mkdirs()
        val partFile = File(destFile.parentFile, "${destFile.name}.part")
        val existingBytes = if (partFile.exists()) partFile.length() else 0L

        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        onProgress(0f, "$labelPrefix 0%")
        try {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code == 416 && existingBytes > 0L) {
                    // Already completely downloaded in .part
                    partFile.renameTo(destFile)
                    return DownloadResult(existingBytes, existingBytes, 416)
                }
                if (!resp.isSuccessful && resp.code != 206) {
                    error("HTTP ${resp.code}")
                }

                val isResumed = resp.code == 206 && existingBytes > 0L
                val startOffset = if (isResumed) existingBytes else 0L
                val body = resp.body ?: error("Empty response body")
                val respLen = body.contentLength()
                val totalLen = when {
                    respLen > 0 -> startOffset + respLen
                    expectedSizeHint > 0 -> expectedSizeHint
                    else -> -1L
                }

                var written = startOffset
                var lastTick = 0L
                FileOutputStream(partFile, isResumed).buffered().use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(16 * 1024)
                        var n = input.read(buf)
                        while (n >= 0) {
                            if (n > 0) {
                                out.write(buf, 0, n)
                                written += n
                                val now = System.currentTimeMillis()
                                if (totalLen > 0 && now - lastTick > 120) {
                                    lastTick = now
                                    val pct = (written.toFloat() / totalLen.toFloat()).coerceIn(0f, 1f)
                                    onProgress(pct, "$labelPrefix ${(pct * 100).toInt()}%")
                                }
                            }
                            n = input.read(buf)
                        }
                    }
                }

                if (destFile.exists()) destFile.delete()
                if (!partFile.renameTo(destFile)) {
                    partFile.copyTo(destFile, overwrite = true)
                    partFile.delete()
                }
                return DownloadResult(written, if (isResumed) existingBytes else 0L, resp.code)
            }
        } finally {
            onProgress(null, "")
        }
    }
}
