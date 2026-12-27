package moe.ddlauncher

import java.io.File
import java.security.MessageDigest

/** Same checksum used to identify the exact assets that generated a verified image. */
internal object GeometryKey {
    fun geometry(width: Int, height: Int, limit: Int) = "${width}x${height}/$limit"
    fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

internal fun File.sha256Hex(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
