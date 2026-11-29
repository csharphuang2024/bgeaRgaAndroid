package io.github.csharphuang2024.bgeargaandroid.llm

import android.content.Context
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

/**
 * 带断点续传与 SHA-256 校验的模型下载器。
 * 下载中的文件保存在 `<target>.part`，完成后改名，避免半截文件被当成模型。
 */
class ModelDownloader(private val context: Context) {

    fun download(
        url: String,
        target: File,
        expectedSize: Long,
        expectedSha256: String?,
        onProgress: (Long, Long) -> Unit,
        isCancelled: () -> Boolean = { false },
    ): File {
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        var lastError: Throwable? = null

        for (attempt in 1..MAX_ATTEMPTS) {
            if (isCancelled()) throw IllegalStateException("下载已取消")
            try {
                downloadOnce(url, part, expectedSize, onProgress, isCancelled)
                val actual = part.length()
                if (expectedSize > 0 && actual != expectedSize) {
                    throw IllegalStateException("下载不完整：${actual} / ${expectedSize} 字节")
                }
                if (!expectedSha256.isNullOrBlank() && expectedSha256 != PLACEHOLDER_SHA) {
                    val digest = sha256(part)
                    if (!digest.equals(expectedSha256, ignoreCase = true)) {
                        part.delete()
                        throw IllegalStateException("模型校验失败（SHA-256 不匹配）")
                    }
                }
                target.delete()
                if (!part.renameTo(target)) throw IllegalStateException("无法重命名下载文件")
                Log.i(TAG, "下载完成：${target.name}，${target.length()} 字节")
                return target
            } catch (t: Throwable) {
                lastError = t
                Log.w(TAG, "第 $attempt 次下载失败：${t.message}")
                if (isCancelled()) break
                Thread.sleep(1500L * attempt)
            }
        }
        throw IllegalStateException("模型下载失败：${lastError?.message ?: "未知错误"}", lastError)
    }

    private fun downloadOnce(
        url: String,
        part: File,
        expectedSize: Long,
        onProgress: (Long, Long) -> Unit,
        isCancelled: () -> Boolean,
    ) {
        var offset = if (part.isFile) part.length() else 0L
        if (expectedSize > 0 && offset > expectedSize) {
            part.delete()
            offset = 0
        }
        if (expectedSize > 0 && offset == expectedSize) return

        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "bgeaRgaAndroid")
            if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
            val code = connection.responseCode
            if (code == 200 && offset > 0) {
                part.delete()
                offset = 0
            } else if (code != 200 && code != 206) {
                throw IllegalStateException("HTTP $code")
            }
            val total = if (expectedSize > 0) expectedSize else connection.contentLengthLong.coerceAtLeast(0)

            connection.inputStream.use { input ->
                RandomAccessFile(part, "rw").use { output ->
                    output.seek(offset)
                    val buffer = ByteArray(BUFFER_SIZE)
                    var read = offset
                    var lastReported = offset
                    while (true) {
                        if (isCancelled()) throw IllegalStateException("下载已取消")
                        val count = input.read(buffer)
                        if (count <= 0) break
                        output.write(buffer, 0, count)
                        read += count
                        if (read - lastReported >= 1024L * 1024L) {
                            lastReported = read
                            onProgress(read, total)
                        }
                    }
                    output.fd.sync()
                    onProgress(read, total)
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count <= 0) break
                digest.update(buffer, 0, count)
            }
        }
        val bytes = digest.digest()
        val builder = StringBuilder(bytes.size * 2)
        for (byte in bytes) builder.append(String.format(Locale.US, "%02x", byte.toInt() and 0xFF))
        return builder.toString()
    }

    private companion object {
        const val TAG = "ModelDownloader"
        const val BUFFER_SIZE = 256 * 1024
        const val MAX_ATTEMPTS = 3
        const val PLACEHOLDER_SHA = "__FILL_LATER__"
    }
}
