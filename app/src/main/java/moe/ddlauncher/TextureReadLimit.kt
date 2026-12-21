package moe.ddlauncher

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** 只支持未叠加宽屏等修改的这一版 NSO。所有偏移为文件偏移，不是虚拟地址。 */
internal object TextureReadLimit {
    const val MIB = 1024 * 1024
    const val STOCK = 6
    const val MAX = 20
    private const val SIZE = 18524796
    private const val ORIGINAL = "4f8e01a518ead95457aa153bf58977581e7066f1fa8df6eb80c2f427e71d0760"
    private val sites = buildMap {
        // 六个缓冲，分配和登记容量必须配套；最后两处是取缓冲和真正发起读取。
        repeat(6) { i ->
            put(0x8ad14c + 0x38 * i, 1)
            put(0x8ad164 + 0x38 * i, 2)
        }
        put(0x8b77bc, 9)
        put(0x8b77e4, 4)
    }

    fun required(bytes: Long) = if (bytes in 1L..MAX.toLong() * MIB) {
        maxOf(STOCK, ((bytes + MIB - 1) / MIB).toInt())
    } else STOCK // 一个超出硬上限的文件不应让其余文件白白多占 84 MiB。

    // MOVZ Wn, #(MiB * 16), LSL #16
    private fun instruction(mib: Int, reg: Int) = 0x52a00000 or (mib shl 9) or reg

    private fun patch(data: ByteBuffer, mib: Int) {
        sites.forEach { (offset, reg) -> data.putInt(offset, instruction(mib, reg)) }
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(data.array(), 0x108, 0xe67038 - 0x108)
        digest.digest().copyInto(data.array(), 0xa0)
    }

    /** 先核对当前指令和代码段哈希，还原后再做全文件校验。无需信任可被清空的偏好。 */
    fun apply(file: File, mib: Int): Boolean {
        require(mib in STOCK..MAX)
        check(file.length() == SIZE.toLong()) { "贴图测试不支持这份引擎，未写入" }
        val bytes = file.readBytes()
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val old = (data.getInt(0x8ad14c) ushr 9) and 0xff
        check(old in STOCK..MAX && sites.all { (offset, reg) ->
            data.getInt(offset) == instruction(old, reg)
        }) { "引擎读取指令不匹配，未写入" }
        val code = MessageDigest.getInstance("SHA-256")
        code.update(bytes, 0x108, 0xe67038 - 0x108)
        check(code.digest().contentEquals(bytes.copyOfRange(0xa0, 0xc0))) { "引擎代码校验失败，未写入" }
        if (old != STOCK) patch(data, STOCK)
        check(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } == ORIGINAL) {
            "贴图测试只支持原版引擎，不能与宽屏等补丁叠加。请重新导入原版数据包。"
        }
        if (old == mib) return false
        if (mib != STOCK) patch(data, mib)
        val dest = file.toPath()
        val tmp = Files.createTempFile(dest.parent, ".dd-texture-", ".tmp")
        try {
            Files.write(tmp, bytes)
            check(Files.readAllBytes(tmp).contentEquals(bytes)) { "引擎写入校验失败" }
            Files.move(tmp, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tmp)
        }
        return true
    }
}
