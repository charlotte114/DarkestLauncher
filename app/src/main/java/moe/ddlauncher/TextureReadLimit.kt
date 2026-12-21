package moe.ddlauncher

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** 读取容量与宽屏指令互不重叠，但共用 NSO 代码段哈希。文件和原版指纹统一交给 WidePatch。 */
internal object TextureReadLimit {
    const val MIB = 1024 * 1024
    const val STOCK = 6
    const val MAX = 20
    private const val SIZE = 18524796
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

    /** 只在完整指纹已确认的内存副本上操作。由调用方在全部指令写完后统一更新哈希。 */
    @JvmStatic fun patch(bytes: ByteArray, mib: Int) {
        require(mib in STOCK..MAX)
        check(bytes.size == SIZE) { "贴图增强不支持这份引擎，未写入" }
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val old = (data.getInt(0x8ad14c) ushr 9) and 0xff
        check(old in STOCK..MAX && sites.all { (offset, reg) ->
            data.getInt(offset) == instruction(old, reg)
        }) { "引擎读取指令不匹配，未写入" }
        if (old == mib) return
        val code = MessageDigest.getInstance("SHA-256")
        code.update(bytes, 0x108, 0xe67038 - 0x108)
        check(code.digest().contentEquals(bytes.copyOfRange(0xa0, 0xc0))) { "引擎代码校验失败，未写入" }
        sites.forEach { (offset, reg) -> data.putInt(offset, instruction(mib, reg)) }
    }
}
