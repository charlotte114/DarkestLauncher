package moe.ddlauncher

import java.io.File
import java.security.MessageDigest

/** Same checksum used to identify the exact assets that generated a verified image. */
internal object GeometryKey {
    fun geometry(width: Int, height: Int, limit: Int) = "${width}x${height}/$limit"
    fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
