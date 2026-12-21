package moe.ddlauncher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** 原包的 DXT1 外壳：128 字节 DDS 头 + 带 16 字节头的 ASTC 6×6，剩下的空间补零。 */
internal data class AstcTexture(val width: Int, val height: Int) {
    val rgbaBytes = width * height * 4
    val blocks = ((width + 5) / 6) * ((height + 5) / 6) * 16
    val capacity = ((width + 3) / 4) * ((height + 3) / 4) * 8
    val size = 128 + capacity

    private fun header() = ByteBuffer.allocate(144).order(ByteOrder.LITTLE_ENDIAN).apply {
        putInt(0x20534444).putInt(124).putInt(0x81007)
        putInt(height).putInt(width).putInt(capacity).putInt(1).putInt(1)
        position(76)
        putInt(32).putInt(4).putInt(0x31545844)
        putInt(108, 0x1000)
        position(128)
        putInt(0x5ca1ab13).put(6).put(6).put(1)
        for (n in listOf(width, height, 1)) put(n.toByte()).put((n shr 8).toByte()).put(0)
    }.array()

    fun valid(file: File): Boolean = file.length() == size.toLong() && file.inputStream().use {
        val actual = ByteArray(144)
        java.io.DataInputStream(it).readFully(actual)
        actual.contentEquals(header())
    }

    fun write(file: File, astc: ByteArray) {
        val head = header()
        require(astc.size == blocks + 16 && astc.size <= capacity &&
            (0..15).all { astc[it] == head[128 + it] }) { "ASTC 格式或尺寸不符" }
        val dest = file.toPath()
        val temp = Files.createTempFile(dest.parent, "astc-", ".tmp")
        try {
            Files.newOutputStream(temp).buffered().use {
                it.write(head, 0, 128)
                it.write(astc)
                it.write(ByteArray(capacity - astc.size))
            }
            check(valid(temp.toFile())) { "DDS 写入不完整" }
            Files.move(temp, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    companion object {
        fun candidate(path: String, file: File): AstcTexture? {
            val name = path.lowercase()
            if (!(name.startsWith("heroes/") || name.startsWith("monsters/")) ||
                !("/anim/" in name || "/fx/" in name) || !name.endsWith(".png")) return null
            if (file.length() !in 24L..64L * TextureReadLimit.MIB) return null
            val input = java.io.DataInputStream(file.inputStream())
            input.use {
                if (it.readLong() != -0x76afb1b8f2f5e5f6L || it.readInt() != 13 || it.readInt() != 0x49484452) return null
                val w = it.readInt()
                val h = it.readInt()
                if (w !in 1..4096 || h !in 1..4096 || w * h < 1024 * 1024) return null
                return AstcTexture(w, h).takeIf { image -> image.blocks + 16 <= image.capacity }
            }
        }

        fun key(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

/** 在启动器 IO 线程串行编码。复用直接缓冲；绝不能走运行时会缩放到 65% 的 convert()。 */
internal class AstcEncoder {
    private val encode by lazy {
        val cls = Class.forName("ru.darkest.port.Textures")
        val ready = cls.getDeclaredMethod("ready").apply { isAccessible = true }
        check(ready.invoke(null) == true) { "ASTC 编码器不可用" }
        val int = Integer.TYPE
        cls.getDeclaredMethod("astcEncode", ByteBuffer::class.java, int, int, int, int, int)
            .apply { isAccessible = true }
    }
    private var pixels = ByteBuffer.allocateDirect(0)

    fun convert(source: File, format: AstcTexture, dest: File) {
        val (w, h) = format
        if (pixels.capacity() < format.rgbaBytes) {
            pixels = ByteBuffer.allocateDirect(format.rgbaBytes).order(ByteOrder.nativeOrder())
        }
        val bitmap = checkNotNull(BitmapFactory.decodeFile(source.path, BitmapFactory.Options().apply {
            inScaled = false
            inPremultiplied = false
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })) { "PNG 解码失败" }
        try {
            check(bitmap.width == w && bitmap.height == h && bitmap.rowBytes == w * 4 &&
                bitmap.config == Bitmap.Config.ARGB_8888) { "PNG 像素布局不匹配" }
            pixels.clear()
            bitmap.copyPixelsToBuffer(pixels)
            pixels.flip()
        } finally {
            bitmap.recycle()
        }
        val astc = encode.invoke(null, pixels, w, h, w, h, 3) as? ByteArray ?: error("ASTC 编码失败")
        format.write(dest, astc)
    }
}
