package moe.ddlauncher

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** 读取容量与宽屏指令互不重叠，但共用 NSO 代码段哈希。文件和原版指纹统一交给 WidePatch。 */
internal object TextureReadLimit {
    const val MIB = 1024 * 1024
    const val STOCK = 6
    const val BUFFERS = 6
    const val AUTO_MAX = 20
    // MOVZ Wn, #imm16, LSL #16 中 imm16 = MiB * 16，编码理论上限 4095 MiB。
    // 手动容量限制在 1024 MiB（0x40000000，仍为正的有符号 32 位字节数），六缓冲最多 6 GiB。
    const val MAX = 1024
    private const val SIZE = 18524796
    private val sites = buildMap {
        // 六个缓冲，分配和登记容量必须配套；最后两处是取缓冲和真正发起读取。
        repeat(BUFFERS) { i ->
            put(0x8ad14c + 0x38 * i, 1)
            put(0x8ad164 + 0x38 * i, 2)
        }
        put(0x8b77bc, 9)
        put(0x8b77e4, 4)
    }

    fun required(bytes: Long, cap: Int = AUTO_MAX) = if (bytes in 1L..cap.toLong() * MIB) {
        maxOf(STOCK, ((bytes + MIB - 1) / MIB).toInt())
    } else STOCK // 一个超出上限的文件不应让其余文件白白多占内存。

    /**
     * 计算实际每缓冲容量（MiB）。manualFloor 不在有效区间（含 0）视为未填：
     * 维持 6..AUTO_MAX 纯按需扩容；填写后保证不低于 manualFloor，同时允许更大的文件继续向上撑到 MAX。
     */
    fun resolveLimit(files: Iterable<Long>, manualFloor: Int = 0): Int {
        val active = manualFloor in STOCK..MAX
        val cap = if (active) MAX else AUTO_MAX
        var limit = if (active) manualFloor else STOCK
        for (size in files) limit = maxOf(limit, required(size, cap))
        return limit
    }

    /** 解析手动输入文本：空白返回 0（关闭保底），合法整数返回对应 MiB，其余返回 null。 */
    fun parseManual(text: String): Int? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 0
        val value = trimmed.toIntOrNull() ?: return null
        return value.takeIf { it in STOCK..MAX }
    }

    fun totalMiB(perBuffer: Int): Long = perBuffer.toLong() * BUFFERS

    fun extraMiB(perBuffer: Int): Long = (perBuffer - STOCK).toLong().coerceAtLeast(0L) * BUFFERS

    // MOVZ Wn, #(MiB * 16), LSL #16
    private fun instruction(mib: Int, reg: Int) = 0x52a00000 or (mib shl 9) or reg

    /** 只在完整指纹已确认的内存副本上操作。由调用方在全部指令写完后统一更新哈希。 */
    @JvmStatic fun patch(bytes: ByteArray, mib: Int) {
        require(mib in STOCK..MAX)
        check(bytes.size == SIZE) { "贴图增强不支持这份引擎，未写入" }
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        // MiB 对应 MOVZ 字中的位 [20:9]（imm16 = MiB * 16）；按 8 位截取会在 >=256 MiB 时回读成 0。
        val old = (data.getInt(0x8ad14c) ushr 9) and 0xfff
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
